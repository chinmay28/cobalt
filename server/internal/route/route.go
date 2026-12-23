// Package route is the one way out: every connection the server makes on a
// portal's behalf (its API, its streams, its pictures) is opened by a Router,
// which sends it either straight from this machine or through another one, and
// remembers which.
//
// That it is the only way out is what makes the diagnostics worth believing:
// a connection that did not go through the Router was not made for a portal.
package route

import (
	"context"
	"errors"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Dialer opens connections: a net.Dialer, or an SSH connection to a machine
// that opens them there.
type Dialer interface {
	DialContext(ctx context.Context, network, address string) (net.Conn, error)
}

// Way is how a connection left.
type Way string

const (
	// Direct went from this machine to the internet.
	Direct Way = "direct"
	// ByVPS went through the other machine.
	ByVPS Way = "vps"
	// Home never left the house: this machine itself, or one on its network.
	Home Way = "home"
)

// ErrSwitched is what a connection fails with when the way out changed while
// it was being opened.
var ErrSwitched = errors.New("route: the way out changed; try again")

// Conn is a connection that was opened, or that could not be.
type Conn struct {
	At   time.Time `json:"at"`
	Host string    `json:"host"`
	Port int       `json:"port"`
	Way  Way       `json:"way"`
	// Failure is why it could not be opened; empty when it was.
	Failure string `json:"failure,omitempty"`
}

// Stats is what has gone which way since the way out last changed.
type Stats struct {
	Since  time.Time `json:"since"`
	ViaVPS bool      `json:"viaVps"`
	// Direct, ByVPS and Home count connections tried, whether or not anything
	// answered.
	Direct int `json:"direct"`
	ByVPS  int `json:"vps"`
	Home   int `json:"home"`
	// Recent is the last of them, oldest first.
	Recent []Conn `json:"recent"`
}

const keepRecent = 60

// Router opens connections the way it is told to. The zero Router goes
// straight out, and is ready.
//
// The contract:
//
//   - After Through(d) returns, no connection goes to the internet but by d.
//     Those that were open are closed, and one being opened fails with
//     ErrSwitched, so nothing carries on the old way.
//   - When d cannot open a connection the connection fails. It is never
//     tried straight from here instead.
//   - The name of a host is given to d as it is, never looked up here: a
//     lookup would tell this network what is being watched.
//   - An address that is plainly at home (loopback, a private address, a
//     name with no dot or under .local, .lan or .home.arpa) is always opened
//     from here, for no other machine could reach it.
//   - It is safe for use by many goroutines at once.
type Router struct {
	// Here opens connections from this machine; a net.Dialer when nil.
	Here Dialer
	// Now is the clock; time.Now when nil.
	Now func() time.Time

	mu    sync.Mutex
	via   Dialer
	turn  int
	open  map[*conn]struct{}
	stats Stats
}

func (r *Router) now() time.Time {
	if r.Now != nil {
		return r.Now()
	}
	return time.Now()
}

// Through sends everything by d from now on; straight out when d is nil.
func (r *Router) Through(d Dialer) {
	r.mu.Lock()
	r.via = d
	r.turn++
	was := r.open
	r.open = nil
	r.stats = Stats{Since: r.now(), ViaVPS: d != nil}
	r.mu.Unlock()
	for c := range was {
		c.Conn.Close()
	}
}

// Stats is what has gone which way since Through was last called.
func (r *Router) Stats() Stats {
	r.mu.Lock()
	defer r.mu.Unlock()
	s := r.stats
	s.Recent = append([]Conn{}, s.Recent...)
	return s
}

// DialContext opens a connection, by the way out as it is now.
func (r *Router) DialContext(ctx context.Context, network, address string) (net.Conn, error) {
	host, portText, err := net.SplitHostPort(address)
	if err != nil {
		return nil, err
	}
	port, _ := strconv.Atoi(portText)

	r.mu.Lock()
	turn, dialer, way := r.turn, r.via, ByVPS
	if AtHome(host) {
		dialer, way = nil, Home
	} else if dialer == nil {
		way = Direct
	}
	if dialer == nil {
		dialer = r.Here
	}
	r.mu.Unlock()
	if dialer == nil {
		dialer = &net.Dialer{Timeout: 10 * time.Second, KeepAlive: 30 * time.Second}
	}

	at := r.now()
	raw, err := dialer.DialContext(ctx, network, address)

	r.mu.Lock()
	defer r.mu.Unlock()
	if turn != r.turn {
		// Changed meanwhile. What is at home is no way out, and may stay.
		if way != Home {
			if raw != nil {
				raw.Close()
			}
			return nil, ErrSwitched
		}
	}
	note := Conn{At: at, Host: host, Port: port, Way: way}
	if err != nil {
		note.Failure = err.Error()
	}
	switch way {
	case Direct:
		r.stats.Direct++
	case ByVPS:
		r.stats.ByVPS++
	default:
		r.stats.Home++
	}
	r.stats.Recent = append(r.stats.Recent, note)
	if over := len(r.stats.Recent) - keepRecent; over > 0 {
		r.stats.Recent = append([]Conn{}, r.stats.Recent[over:]...)
	}
	if err != nil {
		return nil, err
	}
	if way == Home {
		return raw, nil
	}
	c := &conn{Conn: raw, router: r}
	if r.open == nil {
		r.open = map[*conn]struct{}{}
	}
	r.open[c] = struct{}{}
	return c, nil
}

// conn is a connection the Router can close when the way out changes.
type conn struct {
	net.Conn
	router *Router
}

func (c *conn) Close() error {
	c.router.mu.Lock()
	delete(c.router.open, c)
	c.router.mu.Unlock()
	return c.Conn.Close()
}

// Transport is an http.Transport whose connections are the Router's. The
// environment's HTTP_PROXY is honoured while the way out is straight, as Go
// programs do, and not otherwise: a proxy would be a second way out.
func (r *Router) Transport() *http.Transport {
	t := http.DefaultTransport.(*http.Transport).Clone()
	t.DialContext = r.DialContext
	t.Proxy = func(req *http.Request) (*url.URL, error) {
		r.mu.Lock()
		via := r.via != nil
		r.mu.Unlock()
		if via {
			return nil, nil
		}
		return http.ProxyFromEnvironment(req)
	}
	return t
}

// carrierNAT is the shared address space (100.64.0.0/10), which Tailscale
// gives its machines addresses from.
var carrierNAT = net.IPNet{IP: net.IPv4(100, 64, 0, 0).To4(), Mask: net.CIDRMask(10, 32)}

// AtHome reports whether host is plainly this machine or one on its own
// network, going by what it is called and without looking it up.
func AtHome(host string) bool {
	host = strings.ToLower(strings.TrimSuffix(host, "."))
	if at := strings.IndexByte(host, '%'); at >= 0 {
		host = host[:at]
	}
	if ip := net.ParseIP(host); ip != nil {
		return ip.IsLoopback() || ip.IsPrivate() || ip.IsLinkLocalUnicast() || ip.IsUnspecified() || carrierNAT.Contains(ip)
	}
	if !strings.Contains(host, ".") {
		return true
	}
	for _, end := range []string{".local", ".lan", ".home.arpa", ".localhost"} {
		if strings.HasSuffix(host, end) {
			return true
		}
	}
	return false
}
