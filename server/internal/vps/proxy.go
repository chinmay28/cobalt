// Package vps sends everything the server fetches from the portals by way of
// a machine somewhere else, over SSH, and sets that machine up to be gone by.
//
// Setting up is a person's part and ours. Theirs is to say where the machine
// is and to add the key they are shown to its authorized_keys. Ours is the
// rest: see setup.go.
package vps

import (
	"context"
	"errors"
	"io"
	"path/filepath"
	"sync"
	"time"

	"golang.org/x/crypto/ssh"

	"github.com/chinmay28/cobalt/server/internal/audit"
	"github.com/chinmay28/cobalt/server/internal/route"
	"github.com/chinmay28/cobalt/server/internal/tunnel"
)

// Options are what a Proxy works with.
type Options struct {
	// Dir is where vps.json is kept.
	Dir string
	// Router is the way out that the Proxy turns.
	Router *route.Router
	// Snapshot is what the VPS's Cobalt is to have a copy of, as it is now.
	Snapshot func() Snapshot
	// Portals is what to try the VPS with.
	Portals func() []Named
	// Pack writes what is to be installed on the VPS, whose uname -m is arch:
	// a .tar.gz of a checkout, with the program at its top as "cobalt" if one
	// is to be had that runs there. Version is what it is.
	Pack    func(w io.Writer, arch string) error
	Version string
	// Timezone is the zone the boxes say they are in.
	Timezone string
	// Turned is called once the way out has changed, for logins made the old
	// way to be let go.
	Turned func()
	// Log takes what there is to say; nothing when nil.
	Log func(string)
}

// Setting changes how a Proxy goes about things; for tests.
type Setting func(*Proxy)

// MirrorEvery is how often to look for something to copy, in place of every
// fifteen seconds.
func MirrorEvery(d time.Duration) Setting { return func(p *Proxy) { p.mirrorEvery = d } }

// ControlEvery is how often to ask the VPS how this client stands, in place
// of every half minute.
func ControlEvery(d time.Duration) Setting { return func(p *Proxy) { p.controlEvery = d } }

// Proxy is the VPS: what is known of it, its setup and its tunnel.
//
// The contract:
//
//   - When it was on, it is on from before New returns: nothing fetched
//     through the Router can have gone straight out first.
//   - Only a person switches it off, with SetOn(false) or Forget, and only on
//     a client that may go straight: the primary, or one the primary allows
//     (ErrNotAllowed otherwise). A tunnel that is down stops what it carries.
//   - The policy this client is under holds as it was last heard, on or off,
//     tunnel or none: see control.go.
//   - What setup changes here is changed only once all of it has worked:
//     until then, and when it fails, everything goes the way it went before.
//   - While it is on, what Snapshot gives is copied to the VPS soon after it
//     changes.
//   - It is safe for use by many goroutines at once.
type Proxy struct {
	o           Options
	path        string
	mirrorEvery time.Duration
	ctx         context.Context
	cancel      context.CancelFunc
	wg          sync.WaitGroup

	mu     sync.Mutex
	conf   config
	tun    *tunnel.Tunnel // nil when off
	stop   context.CancelFunc
	setup  *setup // the last, or the one under way
	mirror string // why the last copy failed; empty when it did not

	controlEvery   time.Duration
	controlFailure string        // why the VPS could not be asked how we stand
	poke           chan struct{} // there is something to tell the VPS

	askMu     sync.Mutex // one question to the VPS's Cobalt at a time
	outMu     sync.Mutex
	outbox    []audit.Entry // what was played and is not yet told
	outLoaded bool
}

// What a request asked for at the wrong time fails with.
var (
	ErrBusy     = errors.New("vps: setup is under way")
	ErrOn       = errors.New("vps: the proxy is on, by another machine; switch it off first")
	ErrNotReady = errors.New("vps: setup has not been through yet")
)

// New reads what is known and, if the proxy was on, turns the Router before
// it returns. A file that cannot be read is an error: the server must not go
// straight out because it could not read that it should not.
func New(o Options, settings ...Setting) (*Proxy, error) {
	p := &Proxy{
		o: o, path: filepath.Join(o.Dir, "vps.json"), mirrorEvery: 15 * time.Second,
		controlEvery: 30 * time.Second, poke: make(chan struct{}, 1),
	}
	for _, set := range settings {
		set(p)
	}
	var err error
	if p.conf, err = load(p.path); err != nil {
		return nil, err
	}
	p.ctx, p.cancel = context.WithCancel(context.Background())
	if p.conf.On {
		p.mu.Lock()
		p.turnOn(p.conf)
		p.mu.Unlock()
	}
	p.wg.Add(1)
	go func() {
		defer p.wg.Done()
		p.mirrorLoop()
	}()
	p.wg.Add(1)
	go func() {
		defer p.wg.Done()
		p.controlLoop()
	}()
	return p, nil
}

// Close stops the tunnel and any setup, and waits for them. The Router is
// left turned: nothing goes straight out while the server is stopping.
func (p *Proxy) Close() {
	p.cancel()
	p.wg.Wait()
}

func (p *Proxy) log(m string) {
	if p.o.Log != nil {
		p.o.Log(m)
	}
}

// begin makes a tunnel by conf and has it run. Stop ends it.
func (p *Proxy) begin(conf config) (t *tunnel.Tunnel, stop context.CancelFunc) {
	t = &tunnel.Tunnel{Log: p.o.Log, Dial: func(ctx context.Context) (*ssh.Client, error) { return dialTunnel(ctx, conf) }}
	ctx, cancel := context.WithCancel(p.ctx)
	p.wg.Add(1)
	go func() {
		defer p.wg.Done()
		t.Run(ctx)
	}()
	return t, cancel
}

func dialTunnel(ctx context.Context, conf config) (*ssh.Client, error) {
	key, err := conf.signer()
	if err != nil {
		return nil, err
	}
	to := conf.Target
	to.User = conf.TunnelUser
	return tunnel.Dial(ctx, to, key, conf.hostKey())
}

// turnOn makes conf's tunnel the way out. Call with mu held.
func (p *Proxy) turnOn(conf config) {
	t, stop := p.begin(conf)
	p.o.Router.Through(t)
	if p.stop != nil {
		p.stop()
	}
	p.tun, p.stop = t, stop
}

// turnOff goes straight out again. Call with mu held.
func (p *Proxy) turnOff() {
	p.o.Router.Through(nil)
	if p.stop != nil {
		p.stop()
	}
	p.tun, p.stop = nil, nil
}

func (p *Proxy) turned() {
	if p.o.Turned != nil {
		p.o.Turned()
	}
}

// keep writes next to disk and, only if that worked, makes it what is known.
// Call with mu held.
func (p *Proxy) keep(next config) error {
	if err := save(p.path, next); err != nil {
		return err
	}
	p.conf = next
	return nil
}

func (p *Proxy) busy() bool { return p.setup != nil && p.setup.running() }

// Aim says which machine to set up, and makes the key for it if there is
// none yet. It fails with *Invalid for one that makes no sense, and with
// ErrOn for another machine than the one everything is going by now.
func (p *Proxy) Aim(to tunnel.Target) error {
	to, err := clean(to)
	if err != nil {
		return err
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.busy() {
		return ErrBusy
	}
	next := p.conf
	if elsewhere := to.Host != next.Target.Host || to.Port != next.Target.Port; elsewhere {
		if next.On {
			return ErrOn
		}
		// Another machine: what was known of the last is not of this one. The
		// key goes with it, so that no two machines are told of the same.
		next = config{}
	}
	next.Target = to
	if next.PrivateKey == "" {
		if err := next.newKey(keyName()); err != nil {
			return err
		}
	}
	p.setup = nil
	return p.keep(next)
}

// SetOn switches the proxy on, with the tunnel setup made, or off, when
// everything goes straight from here again.
func (p *Proxy) SetOn(on bool) error {
	p.mu.Lock()
	switch {
	case p.busy():
		p.mu.Unlock()
		return ErrBusy
	case on == p.conf.On:
		p.mu.Unlock()
		return nil
	case on && !p.conf.ready():
		p.mu.Unlock()
		return ErrNotReady
	case !on && !p.conf.mayLeave():
		p.mu.Unlock()
		return ErrNotAllowed
	}
	next := p.conf
	next.On = on
	if err := p.keep(next); err != nil {
		p.mu.Unlock()
		return err
	}
	if on {
		p.turnOn(next)
		p.log("everything for the portals now goes by the VPS")
	} else {
		p.turnOff()
		p.log("the VPS proxy was switched off: the portals are reached straight from here")
	}
	p.mu.Unlock()
	p.turned()
	return nil
}

// Forget switches the proxy off and forgets the machine, the key with it.
// What was installed there stays there.
func (p *Proxy) Forget() error {
	p.mu.Lock()
	if p.busy() {
		p.mu.Unlock()
		return ErrBusy
	}
	if !p.conf.mayLeave() {
		p.mu.Unlock()
		return ErrNotAllowed
	}
	was := p.conf.On
	if err := p.keep(config{}); err != nil {
		p.mu.Unlock()
		return err
	}
	p.setup, p.mirror = nil, ""
	if was {
		p.turnOff()
		p.log("the VPS was forgotten: the portals are reached straight from here")
	}
	p.mu.Unlock()
	if was {
		p.turned()
	}
	return nil
}

// Status is everything there is to show.
type Status struct {
	// Target is zero, and PublicKey empty, before Aim.
	Target    tunnel.Target `json:"target"`
	PublicKey string        `json:"publicKey"`
	// Fingerprint is the VPS's, once agreed to.
	Fingerprint string `json:"fingerprint,omitempty"`
	// Ready says setup has been through; On that everything goes by the VPS.
	Ready bool `json:"ready"`
	On    bool `json:"on"`
	// Version and Password are the VPS's own Cobalt's; Port where it answers,
	// there and nowhere else.
	Version  string `json:"version,omitempty"`
	Password string `json:"password,omitempty"`
	Port     int    `json:"port,omitempty"`
	// SeenAs is the address the portals see: the VPS's.
	SeenAs string        `json:"seenAs,omitempty"`
	Tunnel *tunnel.State `json:"tunnel,omitempty"`
	Mirror MirrorState   `json:"mirror"`
	// Setup is the last setup, or the one under way; nil before the first.
	Setup *Progress `json:"setup,omitempty"`
	// Control is how this client stands among those that go by the VPS.
	Control ControlState `json:"control"`
}

// MirrorState is how the copy of the settings stands.
type MirrorState struct {
	At      time.Time `json:"at,omitzero"`
	Failure string    `json:"failure,omitempty"`
}

// Status is how things stand now.
func (p *Proxy) Status() Status {
	p.mu.Lock()
	defer p.mu.Unlock()
	c := p.conf
	s := Status{
		Target: c.Target, PublicKey: c.PublicKey, Ready: c.ready(), On: c.On,
		Version: c.Version, Password: c.Password, Port: c.Port,
		Mirror: MirrorState{At: c.Mirror.At, Failure: p.mirror},
	}
	if key := c.hostKey(); key != nil {
		s.Fingerprint = ssh.FingerprintSHA256(key)
	}
	if p.tun != nil {
		state := p.tun.State()
		s.Tunnel = &state
		s.SeenAs = c.Target.Host
	}
	if p.setup != nil {
		progress := p.setup.progress()
		s.Setup = &progress
	}
	s.Control = ControlState{Standing: c.Ruled.Standing, At: c.Ruled.At, Unsupported: c.Ruled.None, MayLeave: c.mayLeave(), Failure: p.controlFailure}
	return s
}

// PublicKey is the line for authorized_keys; empty before Aim.
func (p *Proxy) PublicKey() string {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.conf.PublicKey
}

// mirrorLoop copies what has changed to the VPS while the proxy is on.
func (p *Proxy) mirrorLoop() {
	wait := p.mirrorEvery
	for {
		timer := time.NewTimer(wait)
		select {
		case <-p.ctx.Done():
			timer.Stop()
			return
		case <-timer.C:
		}
		wait = p.mirrorEvery
		if err := p.mirrorOnce(); err != nil {
			wait = 4 * p.mirrorEvery
		}
	}
}

func (p *Proxy) mirrorOnce() error {
	p.mu.Lock()
	conf, t, busy := p.conf, p.tun, p.busy()
	p.mu.Unlock()
	if t == nil || busy || !t.State().Up {
		return nil
	}
	snapshot := p.o.Snapshot()
	if snapshot.hash() == conf.Mirror.Hash {
		return nil
	}
	ctx, cancel := context.WithTimeout(p.ctx, 2*time.Minute)
	defer cancel()
	now := conf.Mirror
	f, err := signIn(ctx, t, conf.Port, conf.Password)
	if err == nil {
		now, err = f.copyTo(ctx, snapshot, conf.Mirror)
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.tun != t || p.busy() {
		return nil // Switched off or set up again meanwhile: that is what counts.
	}
	next := p.conf
	next.Mirror = now
	if keeping := p.keep(next); err == nil {
		err = keeping
	}
	was := p.mirror
	if p.mirror = ""; err != nil {
		p.mirror = err.Error()
		if was != p.mirror {
			p.log("the settings could not be copied to the VPS: " + p.mirror)
		}
	}
	return err
}
