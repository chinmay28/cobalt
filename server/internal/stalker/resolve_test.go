package stalker

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
)

// Discovery over real HTTP: a server that answers the handshake on one path
// only, and counts what it is asked.
type onePathPortal struct {
	*httptest.Server
	requests atomic.Int32
}

func answerOn(t *testing.T, path string) *onePathPortal {
	t.Helper()
	handshake := fixture(t, "handshake.json")
	p := &onePathPortal{}
	p.Server = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		p.requests.Add(1)
		if r.URL.Path == path && r.URL.Query().Get("action") == "handshake" {
			w.Write(handshake)
			return
		}
		w.WriteHeader(http.StatusNotFound)
	}))
	t.Cleanup(p.Close)
	return p
}

func configFor(url string) Config { return Config{URL: url, Identity: testIdentity} }

func TestResolveFindsEachKindOfEndpoint(t *testing.T) {
	for _, path := range []string{"/portal.php", "/stalker_portal/server/load.php", "/server/load.php"} {
		t.Run(path, func(t *testing.T) {
			server := answerOn(t, path)
			resolved, err := Resolve(context.Background(), NewTransport(nil), configFor(server.URL+"/c/"))
			noError(t, err)
			equal(t, resolved.Endpoint, server.URL+path)
		})
	}
}

func TestResolveKeepsTheStalkerPortalSegmentInTheBase(t *testing.T) {
	server := answerOn(t, "/stalker_portal/server/load.php")
	resolved, err := Resolve(context.Background(), NewTransport(nil), configFor(server.URL+"/stalker_portal/c/"))
	noError(t, err)
	isTrue(t, strings.HasSuffix(resolved.Base, "/stalker_portal"), resolved.Base)
}

func TestResolveNothingAnsweringIsPortalNotFound(t *testing.T) {
	server := answerOn(t, "/nowhere")
	_, err := Resolve(context.Background(), NewTransport(nil), configFor(server.URL+"/"))
	wantKind(t, err, PortalNotFound)
	equal(t, server.requests.Load(), int32(3))
}

func TestResolveARememberedEndpointCostsNoRequest(t *testing.T) {
	fake := newFakePortal(t, nil)
	cfg := Config{URL: "http://h/c/", Identity: testIdentity, Endpoint: "http://h/portal.php"}
	resolved, err := Resolve(context.Background(), fake, cfg)
	noError(t, err)
	equal(t, resolved, Resolved{Base: "http://h", Endpoint: "http://h/portal.php"})
	equal(t, len(fake.seen()), 0)
}

func TestResolveNoNetworkAtAllIsANetworkError(t *testing.T) {
	unreachable := errors.New("unreachable")
	down := DoerFunc(func(context.Context, string, map[string]string) (int, []byte, error) {
		return 0, nil, unreachable
	})
	_, err := Resolve(context.Background(), down, configFor("http://h"))
	wantKind(t, err, Network)
	isTrue(t, errors.Is(err, unreachable), "the network's own error is kept")
}

func TestResolveAnUnusableURLIsPortalNotFound(t *testing.T) {
	_, err := Resolve(context.Background(), newFakePortal(t, nil), configFor("ftp://x"))
	wantKind(t, err, PortalNotFound)
}
