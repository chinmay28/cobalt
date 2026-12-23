package route

import (
	"context"
	"errors"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"testing"
	"time"
)

// to is a Dialer that opens everything at one address, whatever was asked
// for, and keeps what was.
type to struct {
	address string
	asked   chan string
	err     error
	before  func()
}

func (d *to) DialContext(ctx context.Context, network, address string) (net.Conn, error) {
	if d.asked != nil {
		d.asked <- address
	}
	if d.before != nil {
		d.before()
	}
	if d.err != nil {
		return nil, d.err
	}
	return (&net.Dialer{}).DialContext(ctx, network, d.address)
}

func server(t *testing.T) string {
	t.Helper()
	s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { io.WriteString(w, r.Host) }))
	t.Cleanup(s.Close)
	u, _ := url.Parse(s.URL)
	return u.Host
}

func get(c *http.Client, address string) error {
	res, err := c.Get(address)
	if err != nil {
		return err
	}
	defer res.Body.Close()
	_, err = io.Copy(io.Discard, res.Body)
	return err
}

func TestTheWayOutIsStraightUntilToldOtherwise(t *testing.T) {
	at := server(t)
	here := &to{address: at, asked: make(chan string, 9)}
	there := &to{address: at, asked: make(chan string, 9)}
	r := &Router{Here: here}
	c := &http.Client{Transport: r.Transport()}

	if err := get(c, "http://portal.example.com/a"); err != nil {
		t.Fatal(err)
	}
	if s := r.Stats(); s.Direct != 1 || s.ByVPS != 0 || s.ViaVPS {
		t.Fatalf("before: %+v", s)
	}
	r.Through(there)
	for i := 0; i < 2; i++ {
		if err := get(c, "http://portal.example.com/a"); err != nil {
			t.Fatal(err)
		}
	}
	// Counted afresh, and the connection kept open from before was not used.
	s := r.Stats()
	if s.Direct != 0 || s.ByVPS != 1 || !s.ViaVPS {
		t.Fatalf("after: %+v", s)
	}
	// The name went as it was: nothing here looked it up.
	if got := <-there.asked; got != "portal.example.com:80" {
		t.Fatalf("asked for %q", got)
	}
	if s.Recent[0].Host != "portal.example.com" || s.Recent[0].Port != 80 || s.Recent[0].Way != ByVPS {
		t.Fatalf("recent: %+v", s.Recent)
	}
}

func TestNothingGoesStraightWhenTheOtherWayFails(t *testing.T) {
	here := &to{address: server(t), asked: make(chan string, 9)}
	r := &Router{Here: here}
	r.Through(&to{err: errors.New("the tunnel is down")})
	if err := get(&http.Client{Transport: r.Transport()}, "http://portal.example.com/a"); err == nil {
		t.Fatal("it got through")
	}
	if len(here.asked) != 0 {
		t.Fatalf("it was tried from here: %s", <-here.asked)
	}
	if s := r.Stats(); s.Direct != 0 || s.ByVPS != 1 || s.Recent[0].Failure == "" {
		t.Fatalf("%+v", s)
	}
}

func TestConnectionsOpenWhenItChangesAreClosed(t *testing.T) {
	r := &Router{Here: &to{address: server(t)}}
	c, err := r.DialContext(context.Background(), "tcp", "portal.example.com:80")
	if err != nil {
		t.Fatal(err)
	}
	r.Through(&to{err: errors.New("down")})
	c.SetReadDeadline(time.Now().Add(5 * time.Second))
	if _, err := c.Read(make([]byte, 1)); !errors.Is(err, net.ErrClosed) {
		t.Fatalf("still open: %v", err)
	}
}

func TestAConnectionBeingOpenedWhenItChangesFails(t *testing.T) {
	r := &Router{}
	r.Here = &to{address: server(t), before: func() { r.Through(&to{err: errors.New("down")}) }}
	if _, err := r.DialContext(context.Background(), "tcp", "portal.example.com:80"); !errors.Is(err, ErrSwitched) {
		t.Fatalf("got %v", err)
	}
	if s := r.Stats(); s.Direct != 0 {
		t.Fatalf("%+v", s)
	}
}

func TestWhatIsAtHomeIsOpenedFromHere(t *testing.T) {
	r := &Router{}
	r.Through(&to{err: errors.New("down")})
	if err := get(&http.Client{Transport: r.Transport()}, "http://"+server(t)); err != nil {
		t.Fatal(err)
	}
	if s := r.Stats(); s.Home != 1 || s.Direct != 0 || s.ByVPS != 0 {
		t.Fatalf("%+v", s)
	}
}

func TestTheEnvironmentsProxyIsNoSecondWayOut(t *testing.T) {
	r := &Router{}
	req := httptest.NewRequest("GET", "http://portal.example.com/", nil)
	r.Through(&to{})
	if u, err := r.Transport().Proxy(req); u != nil || err != nil {
		t.Fatalf("%v %v", u, err)
	}
}

func TestAtHome(t *testing.T) {
	for host, want := range map[string]bool{
		"127.0.0.1": true, "::1": true, "192.168.1.9": true, "10.0.0.1": true, "172.20.0.1": true, "100.100.1.2": true,
		"fe80::1%eth0": true, "fd00::1": true, "localhost": true, "sand": true, "sand.local": true, "Pi.LAN.": true, "0.0.0.0": true,
		"185.246.209.231": false, "8.8.8.8": false, "172.32.0.1": false, "2606:4700::1": false,
		"portal.example.com": false, "local.example.com": false, "notlocal": true, "x.notlocal": false,
	} {
		if got := AtHome(host); got != want {
			t.Errorf("AtHome(%q) = %v", host, got)
		}
	}
}
