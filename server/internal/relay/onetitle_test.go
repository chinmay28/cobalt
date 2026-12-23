package relay

import (
	"bufio"
	"context"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"testing"
)

// sticky is a stream server that answers everything on a connection with what
// was asked on it first.
func sticky(t *testing.T) string {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { ln.Close() })
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go func() {
				defer c.Close()
				in, film := bufio.NewReader(c), ""
				for {
					req, err := http.ReadRequest(in)
					if err != nil {
						return
					}
					if film == "" {
						film = req.URL.Path
					}
					fmt.Fprintf(c, "HTTP/1.1 200 OK\r\nContent-Length: %d\r\n\r\n%s", len(film), film)
				}
			}()
		}
	}()
	return "http://" + ln.Addr().String()
}

func TestEachTitleIsWhatWasAskedFor(t *testing.T) {
	at := sticky(t)
	shared := NewClient(nil)
	get := func(c *http.Client, film string) string {
		res, err := c.Get(at + film)
		if err != nil {
			t.Fatal(err)
		}
		defer res.Body.Close()
		body, _ := io.ReadAll(res.Body)
		return string(body)
	}
	// What this is against: one client for both plays the first twice.
	if a, b := get(shared, "/a"), get(shared, "/b"); a != "/a" || b != "/a" {
		t.Fatalf("the server is not sticky: %s %s", a, b)
	}
	r := &Relay{Client: shared}
	for _, film := range []string{"/a", "/b", "/c"} {
		ticket, err := r.Open(context.Background(), Source{URL: at + film})
		if err != nil {
			t.Fatal(err)
		}
		w := httptest.NewRecorder()
		r.ServeHTTP(w, httptest.NewRequest("GET", ticket.URL, nil))
		if got := w.Body.String(); got != film {
			t.Errorf("asked for %s and got %s", film, got)
		}
	}
}
