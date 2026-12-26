// Command cobalt is Cobalt TV for a browser: a small server for a Raspberry
// Pi (or anything else) that logs in to a Stalker portal as a MAG box and
// serves the app as a web page, to the TV the Pi is plugged into and to every
// phone and laptop on the network.
package main

import (
	"context"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"syscall"
	"time"

	"github.com/chinmay28/cobalt/server"
	"github.com/chinmay28/cobalt/server/internal/api"
	"github.com/chinmay28/cobalt/server/internal/audit"
	"github.com/chinmay28/cobalt/server/internal/control"
	"github.com/chinmay28/cobalt/server/internal/davfake"
	"github.com/chinmay28/cobalt/server/internal/diag"
	"github.com/chinmay28/cobalt/server/internal/fakeportal"
	"github.com/chinmay28/cobalt/server/internal/hub"
	"github.com/chinmay28/cobalt/server/internal/keep"
	"github.com/chinmay28/cobalt/server/internal/profiles"
	"github.com/chinmay28/cobalt/server/internal/relay"
	"github.com/chinmay28/cobalt/server/internal/route"
	"github.com/chinmay28/cobalt/server/internal/stalker"
	"github.com/chinmay28/cobalt/server/internal/version"
	"github.com/chinmay28/cobalt/server/internal/vps"
	"github.com/chinmay28/cobalt/server/internal/webui"
	"github.com/chinmay28/cobalt/server/internal/zone"
)

const usage = `Cobalt TV for a browser.

  cobalt serve [flags]         serve the app on this machine's network
  cobalt probe <url> <mac>     log in to a portal from here and say what it has
  cobalt version               print the version

Flags of serve:
`

func main() {
	if len(os.Args) < 2 {
		fmt.Fprint(os.Stderr, usage)
		serveFlags(&options{}).PrintDefaults()
		os.Exit(2)
	}
	var err error
	switch os.Args[1] {
	case "serve":
		err = serve(os.Args[2:])
	case "probe":
		err = probe(os.Args[2:])
	case "version", "--version", "-v":
		fmt.Println(version.Version)
	case "help", "--help", "-h":
		fmt.Print(usage)
		fs := serveFlags(&options{})
		fs.SetOutput(os.Stdout)
		fs.PrintDefaults()
	default:
		fmt.Fprintf(os.Stderr, "cobalt: no such command %q\n\n%s", os.Args[1], usage)
		os.Exit(2)
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, "cobalt:", err)
		os.Exit(1)
	}
}

type options struct {
	port         int
	bind         string
	data         string
	timezone     string
	passwordFile string
	demo         bool
	demoPort     int
}

// DefaultPort is 8027: 80, as a web server, and 27, cobalt's atomic number.
const DefaultPort = 8027

// DefaultDemoPort is the next one along. It is fixed, not any free port, so
// that the demo's profile, once saved, still points at the demo portal the
// next time the server starts.
const DefaultDemoPort = DefaultPort + 1

func serveFlags(o *options) *flag.FlagSet {
	fs := flag.NewFlagSet("cobalt serve", flag.ContinueOnError)
	fs.IntVar(&o.port, "port", envInt("COBALT_PORT", DefaultPort), "the port to serve on (COBALT_PORT)")
	fs.StringVar(&o.bind, "bind", envOr("COBALT_BIND", "0.0.0.0"),
		"the address to serve on: 0.0.0.0 for the whole network, 127.0.0.1 for this machine alone (COBALT_BIND)")
	fs.StringVar(&o.data, "data", envOr("COBALT_DATA", defaultData()), "the directory the profiles are kept in (COBALT_DATA)")
	fs.StringVar(&o.timezone, "timezone", os.Getenv("COBALT_TIMEZONE"),
		"the time zone the box tells the portal it is in, e.g. Europe/London; this machine's when empty (COBALT_TIMEZONE)")
	fs.StringVar(&o.passwordFile, "password-file", os.Getenv("COBALT_PASSWORD_FILE"),
		"a file holding a password to ask for before anything is shown; none when empty (COBALT_PASSWORD_FILE, or the password itself in COBALT_PASSWORD)")
	fs.BoolVar(&o.demo, "demo", false, "also run a pretend portal on this machine, to try the app without a provider")
	fs.IntVar(&o.demoPort, "demo-port", envInt("COBALT_DEMO_PORT", DefaultDemoPort),
		"the port, on this machine only, the pretend portal listens on; 0 for any that is free (COBALT_DEMO_PORT)")
	return fs
}

func envOr(name, fallback string) string {
	if v := os.Getenv(name); v != "" {
		return v
	}
	return fallback
}

func envInt(name string, fallback int) int {
	if n, err := strconv.Atoi(os.Getenv(name)); err == nil {
		return n
	}
	return fallback
}

// demoShareHolds is the most the demo's pretend share keeps, in memory.
const demoShareHolds = 256 << 20

func defaultData() string {
	if dir, err := os.UserConfigDir(); err == nil {
		return filepath.Join(dir, "cobalt")
	}
	return "cobalt-data"
}

func serve(args []string) error {
	var o options
	fs := serveFlags(&o)
	if err := fs.Parse(args); err != nil {
		if errors.Is(err, flag.ErrHelp) {
			return nil
		}
		os.Exit(2)
	}
	if fs.NArg() > 0 {
		return fmt.Errorf("serve takes flags only; what is %q?", fs.Arg(0))
	}
	logger := log.New(os.Stderr, "", log.LstdFlags)
	say := func(m string) { logger.Print(m) }

	password := os.Getenv("COBALT_PASSWORD")
	if o.passwordFile != "" {
		data, err := os.ReadFile(o.passwordFile)
		if err != nil {
			return fmt.Errorf("the password file cannot be read: %w", err)
		}
		if password = strings.TrimSpace(string(data)); password == "" {
			return fmt.Errorf("the password file %s is empty", o.passwordFile)
		}
	}
	timezone := o.timezone
	if timezone == "" {
		timezone = zone.Local()
	} else if !zone.Valid(timezone) {
		return fmt.Errorf("%q is not a time zone this machine knows; try one like Europe/London", timezone)
	}

	store, err := profiles.Open(filepath.Join(o.data, "profiles.json"))
	if err != nil {
		return err
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	// What is said to the portals is kept for the diagnostics screen, along
	// with what the server logs.
	said := &diag.Log{}
	say = func(m string) {
		logger.Print(m)
		said.Note(m)
	}
	// Everything fetched from the portals leaves by the router. The VPS, if
	// that was on, is put in its way before anything can be fetched.
	router := &route.Router{}
	kept := &keep.Store{Dir: filepath.Join(o.data, "kept")}
	portals := &hub.Hub{
		Store: store, HTTP: diag.Recorder{Next: stalker.NewTransport(router.Transport()), Log: said},
		Timezone: timezone, Log: say,
	}
	proxy, err := vps.New(vps.Options{
		Dir: o.data, Router: router, Timezone: timezone, Turned: portals.ForgetAll, Log: say,
		Version: version.Version, Pack: pack,
		Portals: func() []vps.Named { return vpsPortals(store, timezone) },
		Snapshot: func() vps.Snapshot {
			s := vps.Snapshot{Profiles: store.List(), Kept: map[string]map[string]json.RawMessage{}}
			for _, p := range s.Profiles {
				if all, err := kept.All(p.ID); err == nil {
					s.Kept[p.ID] = all
				}
			}
			return s
		},
	})
	if err != nil {
		return err
	}
	defer proxy.Close()
	go portals.Run(ctx)
	saving := api.NewSaving(o.data, portals, relay.NewClient(router.Transport()), say)
	defer saving.Close()

	// For when this machine is somebody's VPS: the clients that go by it,
	// their policies, and what they watched.
	clients, err := control.Open(filepath.Join(o.data, "control.json"))
	if err != nil {
		return err
	}
	srv := &api.Server{
		Control: clients, Audit: &audit.Log{Dir: filepath.Join(o.data, "audit")},
		Store: store, Hub: portals, Relay: &relay.Relay{Prefix: "/stream", Client: relay.NewClient(router.Transport())},
		Images: &http.Client{Transport: router.Transport(), Timeout: 20 * time.Second}, Router: router, VPS: proxy,
		UI: webui.Files(), Version: version.Version, Password: password, Log: say,
		Keep: kept, Diag: said, Saving: saving,
	}
	if o.demo {
		// The pretend portal is a server of its own, on this machine only, as
		// a real one is a server of its own: the app reaches it the same way.
		ln, err := net.Listen("tcp", net.JoinHostPort("127.0.0.1", strconv.Itoa(o.demoPort)))
		if err != nil {
			return fmt.Errorf("the demo portal could not start: %w", err)
		}
		// Beside it, a pretend share to save to: it holds what it is sent in
		// memory, up to demoShareHolds, and forgets it when the server stops.
		share := davfake.New(davfake.Options{Capacity: demoShareHolds})
		demo := http.NewServeMux()
		demo.Handle(davfake.Prefix, share)
		demo.Handle("/", fakeportal.New())
		go http.Serve(ln, demo)
		at := "http://" + ln.Addr().String()
		srv.Demo = at + "/stalker_portal/c/"
		srv.DemoShare = &api.DemoShare{URL: davfake.URL(at, ""), User: "cobalt", Password: share.Password()}
		logger.Printf("demo portal at %s (any MAC but %s)", srv.Demo, fakeportal.BlockedMAC)
		logger.Printf("demo share at %s (password %q)", srv.DemoShare.URL, srv.DemoShare.Password)
	}

	addr := net.JoinHostPort(o.bind, strconv.Itoa(o.port))
	ln, err := net.Listen("tcp", addr)
	if err != nil {
		return err
	}
	web := &http.Server{Handler: srv.Handler(), ReadHeaderTimeout: 15 * time.Second}
	logger.Printf("Cobalt TV %s on http://%s (profiles in %s, time zone %s)", version.Version, addr, o.data, timezone)
	if ip := net.ParseIP(o.bind); ip == nil || !ip.IsLoopback() {
		if password == "" {
			logger.Printf("anyone on this network can open it and watch: give it a password (--password-file), or keep it to this machine (--bind 127.0.0.1)")
		}
	}
	done := make(chan error, 1)
	go func() { done <- web.Serve(ln) }()
	select {
	case err := <-done:
		return err
	case <-ctx.Done():
	}
	logger.Print("stopping")
	// Streams go on for hours: they are hung up on, not waited for.
	quit, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	if err := web.Shutdown(quit); err != nil {
		web.Close()
	}
	return nil
}

// machines is what a machine calls itself, by what Go does.
var machines = map[string]string{"amd64": "x86_64", "arm64": "aarch64"}

// pack writes what goes on a VPS: the source, and this very program too when
// the VPS is the same kind of machine, which saves building it there.
func pack(w io.Writer, arch string) error {
	var program []byte
	if runtime.GOOS == "linux" && machines[runtime.GOARCH] == arch {
		if self, err := os.Executable(); err == nil {
			program, _ = os.ReadFile(self) // Without it, it is built there.
		}
	}
	return server.WriteSource(w, program)
}

// vpsPortals is the portals kept, for a VPS to be tried with.
func vpsPortals(store *profiles.Store, timezone string) []vps.Named {
	var out []vps.Named
	for _, p := range store.List() {
		if cfg, err := p.Config(timezone); err == nil {
			out = append(out, vps.Named{Name: p.Name, Config: cfg})
		}
	}
	return out
}

// probe logs in to a real portal from a terminal and prints genres, channels
// and a stream link: the protocol end to end with no browser in the way.
func probe(args []string) error {
	if len(args) != 2 {
		return errors.New("usage: cobalt probe <portal url> <mac>")
	}
	mac, ok := stalker.ParseMAC(args[1])
	if !ok {
		return fmt.Errorf("%q is not a MAC address: twelve hex digits, like 00:1A:79:12:34:56", args[1])
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt)
	defer stop()
	portal := stalker.New(
		stalker.Config{URL: args[0], Identity: stalker.Identity{MAC: mac, Timezone: zone.Local()}},
		stalker.NewTransport(nil),
		stalker.WithLog(func(m string) { fmt.Fprintln(os.Stderr, "  ("+m+")") }),
	)
	account, err := portal.Open(ctx)
	if err != nil {
		return err
	}
	fmt.Printf("logged in at %s (watchdog every %d s)\n", account.Endpoint, account.WatchdogSeconds)
	genres, err := portal.Genres(ctx)
	if err != nil {
		return err
	}
	fmt.Printf("%d genres\n", len(genres))
	channels, err := portal.Channels(ctx)
	if err != nil {
		return err
	}
	fmt.Printf("%d channels\n", len(channels))
	for i, c := range channels {
		if i == 10 {
			fmt.Println("  …")
			break
		}
		fmt.Printf("  %4d  %s\n", c.Number, c.Name)
	}
	if len(channels) == 0 {
		return nil
	}
	link, err := portal.StreamURL(ctx, channels[0])
	if err != nil {
		return fmt.Errorf("no link for %s: %w", channels[0].Name, err)
	}
	fmt.Printf("%s plays from %s\n", channels[0].Name, stalker.RedactURL(link.URL))
	return nil
}
