package stalker

import (
	"context"
	"io"
	"net"
	"net/http"
	"time"
)

// Doer is the network, as the protocol needs it: one GET. Tests substitute
// their own.
//
// An implementation returns an error when no response arrives at all, and any
// response that does — whatever its status.
type Doer interface {
	Get(ctx context.Context, url string, headers map[string]string) (status int, body []byte, err error)
}

// DoerFunc makes a function a Doer.
type DoerFunc func(ctx context.Context, url string, headers map[string]string) (int, []byte, error)

func (f DoerFunc) Get(ctx context.Context, url string, headers map[string]string) (int, []byte, error) {
	return f(ctx, url, headers)
}

// maxAnswer bounds one API answer. A whole channel list of a large portal is a
// few megabytes; nothing a portal says is larger than this.
const maxAnswer = 64 << 20

// Transport is a Doer on net/http.
type Transport struct{ Client *http.Client }

// NewTransport is a Transport that gives a portal ten seconds to connect,
// thirty to begin its answer, and three minutes to finish it: a large portal's
// whole channel list is a few megabytes, from a server in no hurry.
//
// over is the way out: a route.Router's transport, which bounds how long
// connecting may take. Nil goes straight.
func NewTransport(over *http.Transport) *Transport {
	var t *http.Transport
	if over != nil {
		t = over.Clone()
	} else {
		t = http.DefaultTransport.(*http.Transport).Clone()
		t.DialContext = (&net.Dialer{Timeout: 10 * time.Second, KeepAlive: 30 * time.Second}).DialContext
	}
	t.ResponseHeaderTimeout = 30 * time.Second
	return &Transport{Client: &http.Client{Transport: t, Timeout: 3 * time.Minute}}
}

func (t *Transport) Get(ctx context.Context, url string, headers map[string]string) (int, []byte, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, url, nil)
	if err != nil {
		return 0, nil, err
	}
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	res, err := t.Client.Do(req)
	if err != nil {
		return 0, nil, err
	}
	defer res.Body.Close()
	body, err := io.ReadAll(io.LimitReader(res.Body, maxAnswer))
	if err != nil {
		return 0, nil, err
	}
	return res.StatusCode, body, nil
}
