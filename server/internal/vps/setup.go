package vps

import (
	"context"
	"errors"
	"io"
	"net"
	"regexp"
	"strconv"
	"sync"
	"time"

	"golang.org/x/crypto/ssh"

	"github.com/chinmay28/cobalt/server/internal/route"
	"github.com/chinmay28/cobalt/server/internal/tunnel"
)

// The steps of setup, in order. Each may be run again: what is there already
// is left, or brought up to date.
const (
	stepConnect  = "connect"
	stepProvider = "provider"
	stepInstall  = "install"
	stepSettings = "settings"
	stepTunnel   = "tunnel"
	stepVerify   = "verify"
)

// plan is the steps, what each is called, and how much of the bar it is.
var plan = []struct {
	id, title string
	share     int
}{
	{stepConnect, "Sign in to the VPS", 5},
	{stepProvider, "Check that your portal answers the VPS", 15},
	{stepInstall, "Install Cobalt TV on the VPS", 50},
	{stepSettings, "Copy your settings to it", 10},
	{stepTunnel, "Start the tunnel", 10},
	{stepVerify, "Check that everything goes by the VPS", 10},
}

// Why setup failed, for the page to find its words by.
const (
	Unreachable     = "VPS_UNREACHABLE"
	KeyRefused      = "VPS_KEY_REFUSED"
	HostChanged     = "VPS_HOST_CHANGED"
	NotTrusted      = "VPS_NOT_TRUSTED"
	NoRoot          = "VPS_NO_ROOT"
	NoSystemd       = "VPS_NO_SYSTEMD"
	NoCurl          = "VPS_NO_CURL"
	NoForwarding    = "VPS_NO_FORWARDING"
	ProviderBlocked = "VPS_PROVIDER_BLOCKED"
	PortalFailed    = "VPS_PORTAL_FAILED"
	InstallFailed   = "VPS_INSTALL_FAILED"
	SettingsFailed  = "VPS_SETTINGS_FAILED"
	TunnelFailed    = "VPS_TUNNEL_FAILED"
	VerifyFailed    = "VPS_VERIFY_FAILED"
	Cancelled       = "VPS_CANCELLED"
)

// Failure is why setup stopped.
type Failure struct {
	Code string `json:"code"`
	// Detail is the machine's own words, where it had any.
	Detail string `json:"detail,omitempty"`
}

func (f *Failure) Error() string { return f.Code + ": " + f.Detail }

func because(code string, err error) *Failure { return &Failure{Code: code, Detail: err.Error()} }

// Phase is what setup is doing.
type Phase string

const (
	Running Phase = "running"
	// Asking is waiting for Trust: is this the machine you meant?
	Asking Phase = "asking"
	Failed Phase = "failed"
	Done   Phase = "done"
)

// StepState is one step, for a list with ticks.
type StepState struct {
	ID    string `json:"id"`
	Title string `json:"title"`
	// State is "waiting", "running", "done" or "failed".
	State string `json:"state"`
}

// Progress is how setup is getting on.
type Progress struct {
	Phase Phase `json:"phase"`
	// Percent never goes down, and is 100 only when done.
	Percent int         `json:"percent"`
	Steps   []StepState `json:"steps"`
	// Note is what is being done at this moment.
	Note string `json:"note,omitempty"`
	// Fingerprint is what to agree to, when Asking.
	Fingerprint string   `json:"fingerprint,omitempty"`
	Failure     *Failure `json:"failure,omitempty"`
	// Warning is something that did not work and was not worth stopping for:
	// "KEY_LEFT", the key can still sign in as the user it was added for.
	Warning string `json:"warning,omitempty"`
}

// setup is one run through the steps.
type setup struct {
	cancel context.CancelFunc
	trust  chan string

	mu     sync.Mutex
	phase  Phase
	at     int     // the step under way, in plan
	part   float64 // how much of it is done
	note   string
	print  string
	fail   *Failure
	warn   string
	bar    int
	booked bool // Cobalt was installed there in this run or the one before
}

func (s *setup) running() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.phase == Running || s.phase == Asking
}

func (s *setup) progress() Progress {
	s.mu.Lock()
	defer s.mu.Unlock()
	p := Progress{Phase: s.phase, Note: s.note, Fingerprint: s.print, Failure: s.fail, Warning: s.warn}
	for i, step := range plan {
		state := "waiting"
		switch {
		case s.phase == Done || i < s.at:
			state = "done"
		case i == s.at && s.phase == Failed:
			state = "failed"
		case i == s.at:
			state = "running"
		}
		p.Steps = append(p.Steps, StepState{step.id, step.title, state})
	}
	p.Percent = s.percent()
	return p
}

// percent is how far along the bar is. Call with mu held.
func (s *setup) percent() int {
	if s.phase == Done {
		return 100
	}
	got := s.part * float64(plan[s.at].share)
	for i := 0; i < s.at; i++ {
		got += float64(plan[i].share)
	}
	s.bar = min(99, max(s.bar, int(got)))
	return s.bar
}

func (s *setup) begin(id string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	for i := range plan {
		if plan[i].id == id {
			s.at, s.part, s.note = i, 0, ""
		}
	}
}

func (s *setup) say(note string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.note = note
}

func (s *setup) reach(part float64, note string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if part > s.part {
		s.part = part
	}
	s.note = note
}

func (s *setup) end(err error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.note, s.print = "", ""
	if err == nil {
		s.phase = Done
		return
	}
	s.phase = Failed
	if !errors.As(err, &s.fail) {
		s.fail = &Failure{Code: plan[s.at].id, Detail: err.Error()}
	}
}

// Setup begins to set the machine up, which goes on behind it: Status says
// how it is getting on. It fails with ErrBusy when one is under way, and with
// ErrNotReady before Aim.
func (p *Proxy) Setup() error {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.busy() {
		return ErrBusy
	}
	if p.conf.PrivateKey == "" {
		return ErrNotReady
	}
	ctx, cancel := context.WithTimeout(p.ctx, 45*time.Minute)
	s := &setup{cancel: cancel, trust: make(chan string, 1), phase: Running}
	// Tried again after a step past the installing failed: it is there.
	s.booked = p.setup != nil && p.setup.booked && p.setup.phase == Failed
	p.setup = s
	p.wg.Add(1)
	go func() {
		defer p.wg.Done()
		defer cancel()
		err := p.runSetup(ctx, s)
		if err != nil && ctx.Err() != nil {
			err = &Failure{Code: Cancelled}
		}
		s.end(err)
		if err != nil {
			p.log("setting up the VPS stopped: " + err.Error())
		} else {
			p.log("the VPS is set up, and everything for the portals goes by it")
			select {
			case p.poke <- struct{}{}: // Ask at once how this client stands there.
			default:
			}
		}
	}()
	return nil
}

// Trust answers Asking: yes, the machine with this fingerprint is mine.
func (p *Proxy) Trust(fingerprint string) {
	p.mu.Lock()
	s := p.setup
	p.mu.Unlock()
	if s == nil {
		return
	}
	select {
	case s.trust <- fingerprint:
	default:
	}
}

// Cancel stops a setup that is under way. What it has done on the VPS so far
// stays there.
func (p *Proxy) Cancel() {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.setup != nil {
		p.setup.cancel()
	}
}

func (p *Proxy) runSetup(ctx context.Context, s *setup) error {
	p.mu.Lock()
	conf := p.conf
	p.mu.Unlock()

	s.begin(stepConnect)
	admin, err := p.connect(ctx, s, &conf)
	if err != nil {
		return err
	}
	defer admin.Close()
	defer context.AfterFunc(ctx, func() { admin.Close() })()
	s.reach(0.6, "Looking at what is there")
	sudo, arch, err := look(ctx, admin)
	if err != nil {
		return err
	}

	s.begin(stepProvider)
	through := tunnel.Over(admin)
	portals := p.o.Portals()
	var home route.Dialer
	if !conf.On {
		home = p.o.Router
	}
	if err := tryAll(ctx, through, home, portals, s.say); err != nil {
		if forbids(ctx, through) {
			return because(NoForwarding, err)
		}
		if errors.As(err, new(errPortal)) {
			return because(PortalFailed, err)
		}
		return because(ProviderBlocked, err)
	}
	if len(portals) == 0 && forbids(ctx, through) {
		return &Failure{Code: NoForwarding}
	}

	s.begin(stepInstall)
	if !s.booked || conf.Port == 0 {
		if err := p.install(ctx, s, admin, sudo, arch, &conf); err != nil {
			return because(InstallFailed, err)
		}
		if err := p.remember(func(c *config) { c.Port, c.Password, c.Version = conf.Port, conf.Password, conf.Version }); err != nil {
			return because(InstallFailed, err)
		}
		s.mu.Lock()
		s.booked = true
		s.mu.Unlock()
	}

	s.begin(stepSettings)
	f, err := signIn(ctx, through, conf.Port, conf.Password)
	if err == nil {
		conf.Mirror, err = f.copyTo(ctx, p.o.Snapshot(), conf.Mirror)
		if keeping := p.remember(func(c *config) { c.Mirror = conf.Mirror }); err == nil {
			err = keeping
		}
	}
	if err != nil {
		return because(SettingsFailed, err)
	}

	s.begin(stepTunnel)
	s.say("Making a user there that can carry connections and do nothing else")
	said, err := run(ctx, admin, "tunnel", sudo, map[string]string{"PUBLIC_KEY": conf.PublicKey}, nil)
	if err != nil {
		return because(TunnelFailed, err)
	}
	conf.TunnelUser = said["user"]
	s.reach(0.5, "Signing in as it")
	test, err := dialTunnel(ctx, conf)
	if err != nil {
		return because(TunnelFailed, err)
	}
	c, err := tunnel.Over(test).DialContext(ctx, "tcp", net.JoinHostPort("127.0.0.1", strconv.Itoa(conf.Port)))
	if err == nil {
		c.Close()
	}
	test.Close()
	if err != nil {
		return because(TunnelFailed, err)
	}
	s.reach(1, "")

	s.begin(stepVerify)
	return p.switchOver(ctx, s, conf, admin, portals)
}

// connect signs in with the key, asking the person whether it is the right
// machine if it is a new one.
func (p *Proxy) connect(ctx context.Context, s *setup, conf *config) (*ssh.Client, error) {
	key, err := conf.signer()
	if err != nil {
		return nil, err
	}
	s.say("Connecting to " + conf.Target.Address())
	for {
		c, err := tunnel.Dial(ctx, conf.Target, key, conf.hostKey())
		var stranger *tunnel.UnknownHost
		switch {
		case err == nil:
			return c, nil
		case errors.As(err, &stranger) && stranger.Expected != nil:
			return nil, because(HostChanged, err)
		case errors.As(err, &stranger):
			print := ssh.FingerprintSHA256(stranger.Key)
			s.mu.Lock()
			s.phase, s.print, s.note = Asking, print, ""
			s.mu.Unlock()
			select {
			case answer := <-s.trust:
				if answer != print {
					return nil, &Failure{Code: NotTrusted}
				}
			case <-ctx.Done():
				return nil, ctx.Err()
			}
			s.mu.Lock()
			s.phase, s.print, s.note = Running, "", "Signing in"
			s.mu.Unlock()
			conf.HostKey = string(ssh.MarshalAuthorizedKey(stranger.Key))
			if err := p.remember(func(c *config) { c.HostKey = conf.HostKey }); err != nil {
				return nil, err
			}
		case errors.Is(err, tunnel.ErrRefused):
			return nil, because(KeyRefused, err)
		default:
			return nil, because(Unreachable, err)
		}
	}
}

// remember changes what is kept. Setup is the only one to change it while it
// is under way.
func (p *Proxy) remember(edit func(*config)) error {
	p.mu.Lock()
	defer p.mu.Unlock()
	next := p.conf
	edit(&next)
	return p.keep(next)
}

func look(ctx context.Context, admin *ssh.Client) (sudo bool, arch string, err error) {
	root, sudo, err := isRoot(admin)
	if err != nil {
		return false, "", because(Unreachable, err)
	}
	if !root && !sudo {
		return false, "", &Failure{Code: NoRoot}
	}
	said, err := run(ctx, admin, "check", sudo, nil, nil)
	if err != nil {
		return false, "", because(Unreachable, err)
	}
	switch {
	case said["problem"] == "no-systemd":
		return false, "", &Failure{Code: NoSystemd}
	case said["problem"] == "no-curl":
		return false, "", &Failure{Code: NoCurl}
	case said["ready"] != "yes":
		return false, "", &Failure{Code: Unreachable, Detail: "the VPS did not say whether it is ready"}
	}
	return sudo, said["arch"], nil
}

// forbids reports whether the machine opens no connections for anyone. Port 9
// of its own is the emptiest there is: it is refused, or forbidden.
func forbids(ctx context.Context, d route.Dialer) bool {
	c, err := d.DialContext(ctx, "tcp", "127.0.0.1:9")
	if err == nil {
		c.Close()
	}
	return tunnel.Forbidden(err)
}

var ofSeven = regexp.MustCompile(`^\[(\d)/7\] (.*)`)

func (p *Proxy) install(ctx context.Context, s *setup, admin *ssh.Client, sudo bool, arch string, conf *config) error {
	s.reach(0.02, "Sending Cobalt TV there")
	dir, err := send(ctx, admin, sudo, func(w io.Writer) error { return p.o.Pack(w, arch) })
	if err != nil {
		return err
	}
	password := conf.Password
	if password == "" {
		password = newPassword()
	}
	said, err := run(ctx, admin, "install", sudo, map[string]string{
		"DIR": dir, "VERSION": p.o.Version, "NEW_PASSWORD": password, "ZONE": p.o.Timezone,
	}, func(line string) {
		if m := ofSeven.FindStringSubmatch(line); m != nil {
			n, _ := strconv.Atoi(m[1])
			s.reach(0.1+float64(n)/8, m[2])
		} else if len(line) > 4 && line[:4] == "==> " {
			s.say(line[4:])
		}
	})
	if err != nil {
		return err
	}
	conf.Port, _ = strconv.Atoi(said["port"])
	conf.Password, conf.Version = said["password"], said["installed"]
	if conf.Port == 0 || conf.Password == "" {
		return errors.New("the installer did not say where Cobalt TV answers")
	}
	return nil
}

// switchOver sends everything by the VPS, and goes back to how it was unless
// it can be seen to work.
func (p *Proxy) switchOver(ctx context.Context, s *setup, conf config, admin *ssh.Client, portals []Named) error {
	p.mu.Lock()
	was := p.conf
	p.turnOn(conf)
	t := p.tun
	p.mu.Unlock()
	p.turned()

	back := func(code string, err error) error {
		p.mu.Lock()
		if was.On {
			p.turnOn(was)
		} else {
			p.turnOff()
		}
		p.mu.Unlock()
		p.turned()
		return because(code, err)
	}
	s.say("Waiting for the tunnel")
	up, cancel := context.WithTimeout(ctx, 30*time.Second)
	err := t.Ready(up)
	cancel()
	if err != nil {
		return back(TunnelFailed, errors.New("it did not come up: "+t.State().Failure))
	}
	// One portal, through the very Router everything else goes by.
	worked := len(portals) == 0
	for _, portal := range portals {
		s.reach(0.3, "Opening "+portal.Name+" by the VPS")
		if err = try(ctx, p.o.Router, portal, false); err == nil {
			worked = true
			break
		}
	}
	if !worked {
		return back(VerifyFailed, err)
	}
	if stats := p.o.Router.Stats(); stats.Direct > 0 || !stats.ViaVPS {
		return back(VerifyFailed, errors.New("something still went straight from home"))
	}
	if ctx.Err() != nil {
		return back(Cancelled, ctx.Err())
	}
	s.reach(0.7, "Taking back the key's right to change the VPS")
	conf.On, conf.SetUpAt = true, time.Now()
	if err := p.remember(func(c *config) { *c = conf }); err != nil {
		return back(VerifyFailed, err)
	}
	if _, err := run(ctx, admin, "seal", false, map[string]string{"PUBLIC_KEY": conf.PublicKey}, nil); err != nil {
		p.log("the key could not be taken out of the VPS's authorized_keys: " + err.Error())
		s.mu.Lock()
		s.warn = "KEY_LEFT"
		s.mu.Unlock()
	}
	return nil
}
