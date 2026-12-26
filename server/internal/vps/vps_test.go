package vps_test

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"reflect"
	"strconv"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/chinmay28/cobalt/server/internal/api"
	"github.com/chinmay28/cobalt/server/internal/audit"
	"github.com/chinmay28/cobalt/server/internal/control"
	"github.com/chinmay28/cobalt/server/internal/fakeportal"
	"github.com/chinmay28/cobalt/server/internal/hub"
	"github.com/chinmay28/cobalt/server/internal/keep"
	"github.com/chinmay28/cobalt/server/internal/profiles"
	"github.com/chinmay28/cobalt/server/internal/relay"
	"github.com/chinmay28/cobalt/server/internal/route"
	"github.com/chinmay28/cobalt/server/internal/stalker"
	"github.com/chinmay28/cobalt/server/internal/tunnel"
	"github.com/chinmay28/cobalt/server/internal/vps"
	"github.com/chinmay28/cobalt/server/internal/vpsfake"
)

const (
	mac  = "00:1A:79:12:34:56"
	host = "portal.example.com"
)

// rig is a home with one portal, out on the internet, and a VPS.
type rig struct {
	t      *testing.T
	dir    string
	portal string // where the portal really is
	home   *profiles.Store
	kept   *keep.Store
	far    *profiles.Store // the portals the VPS's Cobalt has
	farAll *keep.Store
	router *route.Router
	vps    *vpsfake.VPS
	proxy  *vps.Proxy
	turned atomic.Int32
	// straight counts connections made from home.
	straight atomic.Int32
	dead     atomic.Bool // the portal answers nobody
	// clients is who goes by the VPS, as its Cobalt keeps them; old says that
	// Cobalt is from before it kept any.
	clients *control.Store
	old     bool
	// every is how often the VPS is asked how this client stands.
	every time.Duration
}

// fromHome is the internet as home sees it.
type fromHome struct{ r *rig }

func (d fromHome) DialContext(ctx context.Context, network, address string) (net.Conn, error) {
	d.r.straight.Add(1)
	if d.r.dead.Load() {
		return nil, errors.New("no route to host")
	}
	return (&net.Dialer{}).DialContext(ctx, network, d.r.portal)
}

func newRig(t *testing.T, edit func(*vpsfake.Options)) *rig {
	t.Helper()
	return newRigLike(t, &rig{}, edit)
}

func newRigLike(t *testing.T, r *rig, edit func(*vpsfake.Options)) *rig {
	t.Helper()
	// Asked by the tests, when they want it asked.
	r.t, r.dir, r.every = t, t.TempDir(), time.Hour
	// The portal's links name the host it was asked at, so its streams are at
	// portal.example.com too.
	portal := httptest.NewServer(fakeportal.New())
	t.Cleanup(portal.Close)
	u, _ := url.Parse(portal.URL)
	r.portal = u.Host

	farDir := t.TempDir()
	r.far, _ = profiles.Open(filepath.Join(farDir, "profiles.json"))
	r.farAll = &keep.Store{Dir: filepath.Join(farDir, "kept")}
	r.clients, _ = control.Open(filepath.Join(farDir, "control.json"))
	farServer := &api.Server{
		Store: r.far, Keep: r.farAll, Hub: &hub.Hub{Store: r.far, HTTP: stalker.NewTransport(nil)},
		Relay: &relay.Relay{}, Password: "far away",
	}
	if !r.old {
		farServer.Control, farServer.Audit = r.clients, &audit.Log{Dir: filepath.Join(farDir, "audit")}
	}
	far := httptest.NewServer(farServer.Handler())
	t.Cleanup(far.Close)
	u, _ = url.Parse(far.URL)
	port, _ := strconv.Atoi(u.Port())

	o := vpsfake.Options{Port: port, Password: "far away", Hosts: map[string]string{host + ":80": r.portal}}
	if edit != nil {
		edit(&o)
	}
	var err error
	if r.vps, err = vpsfake.Start(0, o); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(r.vps.Stop)

	r.home, _ = profiles.Open(filepath.Join(r.dir, "profiles.json"))
	r.kept = &keep.Store{Dir: filepath.Join(r.dir, "kept")}
	p, err := r.home.Create(profiles.Draft{
		Name: "Ours", PortalURL: "http://" + host + "/stalker_portal/c/", MAC: mac,
		Serial: "SN1", DeviceID: "D1", DeviceID2: "D2", Signature: "S",
	})
	if err != nil {
		t.Fatal(err)
	}
	if err := r.kept.Put(p.ID, "pins", json.RawMessage(`["news"]`)); err != nil {
		t.Fatal(err)
	}
	r.open()
	return r
}

// open starts the home's proxy, as the server does.
func (r *rig) open() {
	r.t.Helper()
	r.router = &route.Router{Here: fromHome{r}}
	var err error
	r.proxy, err = vps.New(vps.Options{
		Dir: r.dir, Router: r.router, Timezone: "Europe/London", Turned: func() { r.turned.Add(1) },
		Log:     func(m string) { r.t.Log(m) },
		Version: "v1", Pack: func(w io.Writer, arch string) error {
			_, err := io.WriteString(w, "packed for "+arch)
			return err
		},
		Portals: func() []vps.Named {
			var out []vps.Named
			for _, p := range r.home.List() {
				c, _ := p.Config("Europe/London")
				out = append(out, vps.Named{Name: p.Name, Config: c})
			}
			return out
		},
		Snapshot: func() vps.Snapshot {
			s := vps.Snapshot{Profiles: r.home.List(), Kept: map[string]map[string]json.RawMessage{}}
			for _, p := range s.Profiles {
				s.Kept[p.ID], _ = r.kept.All(p.ID)
			}
			return s
		},
	}, vps.MirrorEvery(20*time.Millisecond), vps.ControlEvery(r.every))
	if err != nil {
		r.t.Fatal(err)
	}
	r.t.Cleanup(r.proxy.Close)
}

func (r *rig) aim() {
	r.t.Helper()
	if err := r.proxy.Aim(tunnel.Target{Host: "127.0.0.1", Port: r.vps.Addr.Port, User: "root"}); err != nil {
		r.t.Fatal(err)
	}
	if err := r.vps.Authorize("root", r.proxy.PublicKey()); err != nil {
		r.t.Fatal(err)
	}
}

// setUp goes through setup, agreeing to the machine, and returns how it ended.
func (r *rig) setUp() vps.Progress {
	r.t.Helper()
	if err := r.proxy.Setup(); err != nil {
		r.t.Fatal(err)
	}
	least := 0
	for end := time.Now().Add(20 * time.Second); time.Now().Before(end); time.Sleep(5 * time.Millisecond) {
		p := *r.proxy.Status().Setup
		if p.Percent < least {
			r.t.Fatalf("the bar went back from %d to %d", least, p.Percent)
		}
		least = p.Percent
		switch p.Phase {
		case vps.Asking:
			r.proxy.Trust(p.Fingerprint)
		case vps.Done, vps.Failed:
			return p
		}
	}
	r.t.Fatal("setup did not end")
	return vps.Progress{}
}

func (r *rig) fetch() error {
	res, err := (&http.Client{Transport: r.router.Transport(), Timeout: 5 * time.Second}).Get("http://" + host + "/")
	if err != nil {
		return err
	}
	io.Copy(io.Discard, res.Body)
	return res.Body.Close()
}

func (r *rig) eventually(what string, yes func() bool) {
	r.t.Helper()
	for end := time.Now().Add(5 * time.Second); time.Now().Before(end); time.Sleep(10 * time.Millisecond) {
		if yes() {
			return
		}
	}
	r.t.Fatal("never: " + what)
}

func TestSettingUp(t *testing.T) {
	r := newRig(t, nil)
	r.aim()
	if key := r.proxy.PublicKey(); !strings.HasPrefix(key, "ssh-ed25519 AAAA") || strings.Contains(key, "\n") {
		t.Fatalf("the key: %q", key)
	}
	p := r.setUp()
	if p.Phase != vps.Done || p.Percent != 100 || p.Warning != "" {
		t.Fatalf("%+v %+v", p, p.Failure)
	}
	if got := r.vps.Ran(); !reflect.DeepEqual(got, []string{"check", "receive", "install", "tunnel", "seal"}) {
		t.Fatalf("ran %v", got)
	}

	if got := r.vps.Received(); got != "packed for x86_64" {
		t.Fatalf("it was sent %q", got)
	}

	// The VPS has the portal as it is here, and what is remembered for it.
	far := r.far.List()
	if len(far) != 1 || far[0].MAC != mac || far[0].Serial != "SN1" || far[0].DeviceID != "D1" || far[0].DeviceID2 != "D2" || far[0].Signature != "S" {
		t.Fatalf("the VPS has %+v", far)
	}
	if all, _ := r.farAll.All(far[0].ID); string(all["pins"]) != `["news"]` {
		t.Fatalf("and remembers %s", all)
	}

	// Everything goes by it, and nothing has gone straight out since.
	before := r.straight.Load()
	if err := r.fetch(); err != nil {
		t.Fatal(err)
	}
	stats := r.router.Stats()
	if !stats.ViaVPS || stats.Direct != 0 || stats.ByVPS == 0 || r.straight.Load() != before {
		t.Fatalf("%+v", stats)
	}
	if r.turned.Load() == 0 {
		t.Fatal("the old logins were not let go")
	}

	// The key can carry connections now, and no longer change the machine.
	if r.vps.Authorized("root") || !r.vps.Authorized("cobalt-tunnel") {
		t.Fatal("the key can still sign in as root, or not for the tunnel")
	}
	if s := r.proxy.Status(); !s.On || !s.Ready || !s.Tunnel.Up || s.Fingerprint == "" {
		t.Fatalf("%+v", s)
	}
	if info, err := os.Stat(filepath.Join(r.dir, "vps.json")); err != nil || info.Mode().Perm() != 0o600 {
		t.Fatalf("%v %v", info, err)
	}
}

func TestItIsOnFromTheStart(t *testing.T) {
	r := newRig(t, nil)
	r.aim()
	r.setUp()
	r.proxy.Close()
	before := r.straight.Load()
	r.open()
	if err := r.fetch(); err != nil {
		t.Fatal(err)
	}
	if r.straight.Load() != before {
		t.Fatal("it went straight out after a restart")
	}
}

func TestADamagedFileStopsTheServerRatherThanGoStraight(t *testing.T) {
	for _, text := range []string{`{"on": tr`, `{"on": true}`} {
		dir := t.TempDir()
		os.WriteFile(filepath.Join(dir, "vps.json"), []byte(text), 0o600)
		if _, err := vps.New(vps.Options{Dir: dir, Router: &route.Router{}}); err == nil {
			t.Errorf("%s was taken", text)
		}
	}
}

func TestWhenTheTunnelDropsNothingGoesStraight(t *testing.T) {
	r := newRig(t, nil)
	r.aim()
	r.setUp()
	before := r.straight.Load()
	r.vps.Stop()
	r.eventually("the tunnel is seen to be down", func() bool { return !r.proxy.Status().Tunnel.Up })
	if err := r.fetch(); err == nil {
		t.Fatal("it got through")
	}
	if err := r.vps.Again(); err != nil {
		t.Fatal(err)
	}
	r.eventually("it comes back by itself", func() bool { return r.fetch() == nil })
	if r.straight.Load() != before {
		t.Fatal("something went straight out")
	}
}

func TestSwitchingItOffAndOn(t *testing.T) {
	r := newRig(t, nil)
	if err := r.proxy.SetOn(true); err != vps.ErrNotReady {
		t.Fatalf("on before setup: %v", err)
	}
	r.aim()
	r.setUp()
	// Going straight is the primary's to choose.
	if status, _, err := r.proxy.Ask(context.Background(), "POST", "primary", nil); err != nil || status != http.StatusOK {
		t.Fatalf("claiming: %d %v", status, err)
	}
	if err := r.proxy.SetOn(false); err != nil {
		t.Fatal(err)
	}
	if err := r.fetch(); err != nil || r.router.Stats().Direct != 1 {
		t.Fatalf("%v %+v", err, r.router.Stats())
	}
	if err := r.proxy.SetOn(true); err != nil {
		t.Fatal(err)
	}
	if err := r.fetch(); err != nil || r.router.Stats().Direct != 0 {
		t.Fatalf("%v %+v", err, r.router.Stats())
	}
	// Another machine is not to be aimed at while this one carries it all.
	if err := r.proxy.Aim(tunnel.Target{Host: "vps.example.com"}); err != vps.ErrOn {
		t.Fatalf("aimed elsewhere: %v", err)
	}
	if err := r.proxy.Forget(); err != nil {
		t.Fatal(err)
	}
	if s := r.proxy.Status(); s.On || s.PublicKey != "" || s.Target.Host != "" {
		t.Fatalf("%+v", s)
	}
}

func TestWhatIsChangedAtHomeIsChangedThere(t *testing.T) {
	r := newRig(t, nil)
	// A portal someone put there by hand is theirs.
	r.far.Create(profiles.Draft{Name: "Theirs", PortalURL: "http://other.example.com/c/", MAC: mac})
	r.aim()
	r.setUp()
	ours := r.home.List()[0]
	second, _ := r.home.Create(profiles.Draft{Name: "Second", PortalURL: "http://two.example.com/c/", MAC: mac})
	r.home.Update(ours.ID, profiles.Draft{Name: "Renamed", PortalURL: ours.PortalURL, MAC: ours.MAC, Serial: "SN2"})
	r.kept.Remove(ours.ID, "pins")
	r.kept.Put(ours.ID, "recent", json.RawMessage(`[1]`))
	names := func() string {
		var out []string
		for _, p := range r.far.List() {
			out = append(out, p.Name+p.Serial)
		}
		return strings.Join(out, ",")
	}
	r.eventually("the changes are there", func() bool { return names() == "Theirs,RenamedSN2,Second" })
	r.eventually("and what is remembered", func() bool {
		all, _ := r.farAll.All(r.far.List()[1].ID)
		return all["pins"] == nil && string(all["recent"]) == `[1]`
	})
	r.home.Delete(second.ID)
	r.eventually("a portal removed here is removed there", func() bool { return names() == "Theirs,RenamedSN2" })
	if at := r.proxy.Status().Mirror; at.At.IsZero() || at.Failure != "" {
		t.Fatalf("%+v", at)
	}
}

func TestWhySetupStops(t *testing.T) {
	for name, c := range map[string]struct {
		vps  func(*vpsfake.Options)
		home func(*rig)
		code string
		ran  []string
	}{
		"the key is not there":          {home: func(r *rig) { r.vps.Stop(); r.again() }, code: vps.KeyRefused},
		"no way to be root":             {vps: func(o *vpsfake.Options) { o.NoRoot = true; o.AnyKey = true }, home: asUser, code: vps.NoRoot},
		"no systemd":                    {vps: func(o *vpsfake.Options) { o.NoSystemd = true }, code: vps.NoSystemd, ran: []string{"check"}},
		"no connections for anyone":     {vps: func(o *vpsfake.Options) { o.NoForwarding = true }, code: vps.NoForwarding, ran: []string{"check"}},
		"the provider blocks the VPS":   {vps: func(o *vpsfake.Options) { o.Hosts = nil }, code: vps.ProviderBlocked, ran: []string{"check"}},
		"the portal works from nowhere": {vps: func(o *vpsfake.Options) { o.Hosts = nil }, home: func(r *rig) { r.dead.Store(true) }, code: vps.PortalFailed, ran: []string{"check"}},
		"the installer fails":           {vps: func(o *vpsfake.Options) { o.Fail = "install" }, code: vps.InstallFailed, ran: []string{"check", "receive", "install"}},
		"another Cobalt's password":     {vps: func(o *vpsfake.Options) { o.Password = "wrong" }, code: vps.SettingsFailed, ran: []string{"check", "receive", "install"}},
		"the tunnel's user fails":       {vps: func(o *vpsfake.Options) { o.Fail = "tunnel" }, code: vps.TunnelFailed, ran: []string{"check", "receive", "install", "tunnel"}},
	} {
		t.Run(name, func(t *testing.T) {
			r := newRig(t, c.vps)
			r.aim()
			if c.home != nil {
				c.home(r)
			}
			p := r.setUp()
			if p.Phase != vps.Failed || p.Failure.Code != c.code {
				t.Fatalf("%+v %+v", p, p.Failure)
			}
			if got := r.vps.Ran(); len(got) != len(c.ran) || (len(got) > 0 && !reflect.DeepEqual(got, c.ran)) {
				t.Fatalf("ran %v", got)
			}
			// Everything still goes the way it went.
			if s := r.router.Stats(); s.ViaVPS || r.proxy.Status().On {
				t.Fatalf("%+v", s)
			}
			if err := r.fetch(); err != nil && !r.dead.Load() {
				t.Fatal(err)
			}
		})
	}
}

func asUser(r *rig) {
	if err := r.proxy.Aim(tunnel.Target{Host: "127.0.0.1", Port: r.vps.Addr.Port, User: "pi"}); err != nil {
		r.t.Fatal(err)
	}
}

// again puts a VPS that knows no keys where the other was.
func (r *rig) again() {
	v, err := vpsfake.Start(r.vps.Addr.Port, vpsfake.Options{})
	if err != nil {
		r.t.Fatal(err)
	}
	r.vps = v
	r.t.Cleanup(v.Stop)
}

func TestAnotherMachineAtTheSameAddressIsNotTrusted(t *testing.T) {
	r := newRig(t, func(o *vpsfake.Options) { o.Fail = "install" })
	r.aim()
	r.setUp() // Agreed to, and stopped later on.
	r.vps.Stop()
	r.again()
	if p := r.setUp(); p.Phase != vps.Failed || p.Failure.Code != vps.HostChanged {
		t.Fatalf("%+v %+v", p, p.Failure)
	}
}

func TestTriedAgainItDoesNotInstallTwice(t *testing.T) {
	r := newRig(t, func(o *vpsfake.Options) { o.Fail = "tunnel" })
	r.aim()
	r.setUp()
	r.vps.Change(func(o *vpsfake.Options) { o.Fail = "" })
	if p := r.setUp(); p.Phase != vps.Done {
		t.Fatalf("%+v", p.Failure)
	}
	if got := strings.Join(r.vps.Ran(), " "); got != "check receive install tunnel check tunnel seal" {
		t.Fatalf("ran %s", got)
	}
}

func TestAKeyThatCannotBeTakenBackIsSaid(t *testing.T) {
	r := newRig(t, func(o *vpsfake.Options) { o.Fail = "seal" })
	r.aim()
	if p := r.setUp(); p.Phase != vps.Done || p.Warning != "KEY_LEFT" {
		t.Fatalf("%+v", p)
	}
}

func TestSetupCanBeStopped(t *testing.T) {
	r := newRig(t, nil)
	r.aim()
	r.proxy.Setup()
	r.eventually("it asks", func() bool { return r.proxy.Status().Setup.Phase == vps.Asking })
	if err := r.proxy.Setup(); err != vps.ErrBusy {
		t.Fatalf("a second one: %v", err)
	}
	r.proxy.Cancel()
	r.eventually("it stops", func() bool { return r.proxy.Status().Setup.Phase == vps.Failed })
	if f := r.proxy.Status().Setup.Failure; f.Code != vps.Cancelled {
		t.Fatalf("%+v", f)
	}
}

func TestAMachineThatMakesNoSense(t *testing.T) {
	r := newRig(t, nil)
	for _, to := range []tunnel.Target{{}, {Host: "a b"}, {Host: "http://x"}, {Host: "x", Port: 70000}, {Host: "x", User: "a;b"}, {Host: "-oProxyCommand=x"}} {
		if _, ok := r.proxy.Aim(to).(*vps.Invalid); !ok {
			t.Errorf("%+v was taken", to)
		}
	}
	r.proxy.Aim(tunnel.Target{Host: " 2001:db8::1 "})
	if got := r.proxy.Status().Target; got != (tunnel.Target{Host: "2001:db8::1", Port: 22, User: "root"}) {
		t.Fatalf("%+v", got)
	}
}
