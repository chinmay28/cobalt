package vps

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"time"

	"github.com/chinmay28/cobalt/server/internal/audit"
	"github.com/chinmay28/cobalt/server/internal/control"
	"github.com/chinmay28/cobalt/server/internal/tunnel"
)

// This server as one client of the VPS among several: who it is there, how
// it stands (package control), and telling the VPS what was played (package
// audit). The Cobalt on the VPS keeps all of that; here is only what was last
// heard of it, so that a tunnel that is down does not lift a policy.

// clientHeader is api.ClientHeader, which cannot be had from here.
const clientHeader = "X-Cobalt-Client"

// identity is who this server is to the VPS's Cobalt.
type identity struct {
	ID    string `json:"id,omitempty"`
	Token string `json:"token,omitempty"`
}

// ruled is what was last heard from the VPS of how this client stands.
type ruled struct {
	// Standing is nil until the VPS has answered once.
	Standing *control.Standing `json:"standing,omitempty"`
	At       time.Time         `json:"at,omitzero"`
	// None says the Cobalt there is too old to keep any of this.
	None bool `json:"none,omitempty"`
}

// ControlState is how this client stands, as far as is known here.
type ControlState struct {
	// Standing is as the VPS last gave it; nil if it never has.
	Standing *control.Standing `json:"standing,omitempty"`
	At       time.Time         `json:"at,omitzero"`
	// Unsupported says the Cobalt on the VPS is too old for clients, policies
	// and auditing: setting it up again upgrades it.
	Unsupported bool `json:"unsupported,omitempty"`
	// MayLeave says the proxy may be switched off here.
	MayLeave bool `json:"mayLeave"`
	// Failure is why the VPS could not be asked last time; empty when it was.
	Failure string `json:"failure,omitempty"`
}

// ErrNotAllowed is switching the proxy off on a client that is neither the
// primary nor let go straight by it.
var ErrNotAllowed = errors.New("vps: only the primary client, or one it allows, may reach the portals without the proxy")

// ErrUnreachable is the VPS's Cobalt not to be had: the proxy is off, or the
// tunnel is down.
var ErrUnreachable = errors.New("vps: the Cobalt on the VPS cannot be reached just now")

// mayLeave reports whether c lets the proxy be switched off. A client the
// VPS has never told how it stands may: it was set up before there were
// primaries, or its VPS has no such thing.
func (c config) mayLeave() bool {
	return !c.On || c.Ruled.None || c.Ruled.Standing == nil || c.Ruled.Standing.Direct
}

// Control is how this client stands.
func (p *Proxy) Control() ControlState {
	p.mu.Lock()
	defer p.mu.Unlock()
	r := p.conf.Ruled
	return ControlState{Standing: r.Standing, At: r.At, Unsupported: r.None, MayLeave: p.conf.mayLeave(), Failure: p.controlFailure}
}

// Policy is the policy this client is under, as last heard; nil for none.
// It holds whether the proxy is on or off, and while the tunnel is down.
func (p *Proxy) Policy() *control.Policy {
	p.mu.Lock()
	defer p.mu.Unlock()
	if s := p.conf.Ruled.Standing; s != nil {
		return s.Policy
	}
	return nil
}

// InCharge reports whether this client had the primary's rights when last
// heard: it was the primary, or nobody was.
func (p *Proxy) InCharge() bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.conf.Ruled.Standing != nil && p.conf.Ruled.Standing.InCharge
}

// raw sends one request to the far Cobalt and gives back what it answered,
// whatever the status.
func (f *far) raw(ctx context.Context, method, path, client string, body []byte) (int, []byte, error) {
	var in io.Reader
	if body != nil {
		in = bytes.NewReader(body)
	}
	req, err := http.NewRequestWithContext(ctx, method, f.base+path, in)
	if err != nil {
		return 0, nil, err
	}
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	if client != "" {
		req.Header.Set(clientHeader, client)
	}
	res, err := f.http.Do(req)
	if err != nil {
		return 0, nil, err
	}
	defer res.Body.Close()
	answer, err := io.ReadAll(io.LimitReader(res.Body, 8<<20))
	return res.StatusCode, answer, err
}

func codeOf(answer []byte) string {
	var said struct{ Code string }
	json.Unmarshal(answer, &said)
	return said.Code
}

// Ask puts one request to the VPS's Cobalt as this client, path being what
// follows /api/control/, and returns its status and its JSON. A client the
// VPS does not know yet, or no longer knows, is made known first. It fails
// with ErrUnreachable when there is no tunnel to ask through.
func (p *Proxy) Ask(ctx context.Context, method, path string, body []byte) (int, []byte, error) {
	// One at a time, so that an answer about how this client stands is never
	// kept after a newer one.
	p.askMu.Lock()
	defer p.askMu.Unlock()
	p.mu.Lock()
	conf, t := p.conf, p.tun
	p.mu.Unlock()
	if t == nil || !t.State().Up || conf.Port == 0 {
		return 0, nil, ErrUnreachable
	}
	f, err := signIn(ctx, t, conf.Port, conf.Password)
	if err != nil {
		return 0, nil, err
	}
	who := conf.Client
	for try := 0; ; try++ {
		if who.ID == "" {
			status, answer, err := f.raw(ctx, http.MethodPost, "/api/control/clients", "", mustJSON(map[string]string{"name": keyName()}))
			if err != nil {
				return 0, nil, err
			}
			if status == http.StatusNotFound {
				p.heard(t, nil, true)
				return status, answer, nil
			}
			if status != http.StatusCreated || json.Unmarshal(answer, &who) != nil || who.ID == "" {
				return 0, nil, &farError{status, codeOf(answer)}
			}
			if err := p.remember(func(c *config) { c.Client = who }); err != nil {
				return 0, nil, err
			}
		}
		status, answer, err := f.raw(ctx, method, "/api/control/"+path, who.ID+" "+who.Token, body)
		if err != nil {
			return 0, nil, err
		}
		if status == http.StatusUnauthorized && codeOf(answer) == "NO_SUCH_CLIENT" && try == 0 {
			who = identity{} // The VPS was installed afresh, or the primary removed us.
			continue
		}
		if status == http.StatusNotFound && codeOf(answer) == "NOT_FOUND" && path == "standing" {
			p.heard(t, nil, true)
		}
		if status == http.StatusOK && (path == "standing" || path == "primary") {
			var s control.Standing
			if json.Unmarshal(answer, &s) == nil {
				p.heard(t, &s, false)
			}
		}
		return status, answer, nil
	}
}

func mustJSON(v any) []byte {
	data, err := json.Marshal(v)
	if err != nil {
		panic(err)
	}
	return data
}

// heard keeps what the VPS said of how this client stands, if t is still the
// tunnel in use.
func (p *Proxy) heard(t *tunnel.Tunnel, s *control.Standing, none bool) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.tun != t {
		return
	}
	next := p.conf
	was, _ := json.Marshal(next.Ruled.Standing)
	now, _ := json.Marshal(s)
	changed := !bytes.Equal(was, now) || next.Ruled.None != none
	next.Ruled = ruled{Standing: s, At: time.Now(), None: none}
	if !changed {
		p.conf.Ruled.At = next.Ruled.At // Not worth a write.
		return
	}
	if err := p.keep(next); err != nil {
		p.log("how this client stands could not be kept: " + err.Error())
	}
}

// Refresh asks the VPS how this client stands, now.
func (p *Proxy) Refresh(ctx context.Context) error {
	status, answer, err := p.Ask(ctx, http.MethodGet, "standing", nil)
	if err == nil && status != http.StatusOK && status != http.StatusNotFound {
		err = &farError{status, codeOf(answer)}
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	p.controlFailure = ""
	if err != nil && !errors.Is(err, ErrUnreachable) {
		p.controlFailure = err.Error()
	}
	return err
}

// --- telling the VPS what was played ---

// outboxHolds is the most entries kept for a VPS that cannot be reached; the
// oldest go first.
const outboxHolds = 2000

func (p *Proxy) outboxPath() string { return filepath.Join(p.o.Dir, "vps-played.json") }

// Report notes that this client played something, to be told to the VPS now
// or when it can next be reached. It does nothing while the proxy is off:
// what is watched then goes nowhere near the VPS.
func (p *Proxy) Report(e audit.Entry) {
	p.mu.Lock()
	on := p.conf.On && p.conf.ready() && !p.conf.Ruled.None
	p.mu.Unlock()
	if !on {
		return
	}
	if e.At.IsZero() {
		e.At = time.Now()
	}
	p.outMu.Lock()
	p.loadOutbox()
	p.outbox = append(p.outbox, e)
	if over := len(p.outbox) - outboxHolds; over > 0 {
		p.outbox = append([]audit.Entry{}, p.outbox[over:]...)
	}
	p.saveOutbox()
	p.outMu.Unlock()
	select {
	case p.poke <- struct{}{}:
	default:
	}
}

// Call with outMu held.
func (p *Proxy) loadOutbox() {
	if p.outLoaded {
		return
	}
	p.outLoaded = true
	if data, err := os.ReadFile(p.outboxPath()); err == nil {
		json.Unmarshal(data, &p.outbox)
	}
}

// Call with outMu held.
func (p *Proxy) saveOutbox() {
	path := p.outboxPath()
	if len(p.outbox) == 0 {
		os.Remove(path)
		return
	}
	data, _ := json.Marshal(p.outbox)
	tmp := path + ".new"
	if err := os.WriteFile(tmp, data, 0o600); err == nil {
		os.Rename(tmp, path)
	}
}

// flush tells the VPS what is waiting to be told.
func (p *Proxy) flush(ctx context.Context) error {
	for {
		p.outMu.Lock()
		p.loadOutbox()
		n := min(len(p.outbox), 100)
		batch := append([]audit.Entry{}, p.outbox[:n]...)
		p.outMu.Unlock()
		if n == 0 {
			return nil
		}
		status, answer, err := p.Ask(ctx, http.MethodPost, "audit", mustJSON(map[string]any{"entries": batch}))
		if err != nil {
			return err
		}
		if status == http.StatusNotFound {
			return nil // A VPS that keeps none: Report has stopped taking them.
		}
		if status >= 300 {
			return &farError{status, codeOf(answer)}
		}
		p.outMu.Lock()
		p.outbox = append([]audit.Entry{}, p.outbox[n:]...)
		p.saveOutbox()
		p.outMu.Unlock()
	}
}

// controlLoop keeps how this client stands up to date, and tells the VPS
// what was played, while the proxy is on.
func (p *Proxy) controlLoop() {
	wait := p.controlEvery / 30 // Soon after starting, and then every so often.
	for {
		timer := time.NewTimer(wait)
		select {
		case <-p.ctx.Done():
			timer.Stop()
			return
		case <-timer.C:
		case <-p.poke:
			timer.Stop()
		}
		wait = p.controlEvery
		p.mu.Lock()
		busy := p.busy()
		p.mu.Unlock()
		if busy {
			continue
		}
		ctx, cancel := context.WithTimeout(p.ctx, time.Minute)
		err := p.Refresh(ctx)
		if err == nil {
			err = p.flush(ctx)
		}
		cancel()
		if err != nil && !errors.Is(err, ErrUnreachable) && !strings.Contains(err.Error(), "context canceled") {
			wait = 2 * p.controlEvery
		}
	}
}
