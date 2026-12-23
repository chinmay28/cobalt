// Package vpsfake is a pretend VPS: a real SSH server, on this machine, that
// takes the scripts Cobalt TV runs on a VPS and answers as one would, and
// opens the connections it is asked for. For tests.
package vpsfake

import (
	"crypto/ed25519"
	"crypto/rand"
	"fmt"
	"io"
	"net"
	"os/exec"
	"strconv"
	"strings"
	"sync"
	"time"

	"golang.org/x/crypto/ssh"
)

// Options are what the pretend VPS is like.
type Options struct {
	// Port is where, on this machine, the Cobalt that it "installs" answers,
	// and Password what opens it. Install, if set, starts it.
	Port     int
	Password string
	Install  func(password string) error
	// Hosts is where a host:port asked for really is. One that is not listed
	// and is not on this machine cannot be reached.
	Hosts map[string]string
	// AnyKey signs in whoever comes; otherwise only keys given to Authorize.
	AnyKey bool
	// NoForwarding opens no connections for anyone; NoRoot is a user with no
	// way to be root; NoSystemd a machine with no systemd.
	NoForwarding, NoRoot, NoSystemd bool
	// Pause is how long each line of the installing takes.
	Pause time.Duration
	// Fail names a script ("install", "tunnel", "seal") that does not work.
	Fail string
}

// VPS is one that is running.
type VPS struct {
	Addr    *net.TCPAddr
	HostKey ssh.PublicKey

	mu       sync.Mutex
	o        Options
	ln       net.Listener
	signer   ssh.Signer
	keys     map[string]map[string]bool // user → key
	ran      []string
	asked    []string
	received string
	conns    map[net.Conn]struct{}
	stopped  bool
}

// Start starts one on a free port, or on port when it is not 0.
func Start(port int, o Options) (*VPS, error) {
	_, private, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		return nil, err
	}
	signer, err := ssh.NewSignerFromKey(private)
	if err != nil {
		return nil, err
	}
	v := &VPS{o: o, signer: signer, HostKey: signer.PublicKey(), keys: map[string]map[string]bool{}, conns: map[net.Conn]struct{}{}}
	return v, v.listen(port)
}

func (v *VPS) listen(port int) error {
	ln, err := net.Listen("tcp", net.JoinHostPort("127.0.0.1", strconv.Itoa(port)))
	if err != nil {
		return err
	}
	v.mu.Lock()
	v.ln, v.Addr, v.stopped = ln, ln.Addr().(*net.TCPAddr), false
	v.mu.Unlock()
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go v.serve(c)
		}
	}()
	return nil
}

// Stop hangs up on everyone and answers no more, until Again.
func (v *VPS) Stop() {
	v.mu.Lock()
	defer v.mu.Unlock()
	v.stopped = true
	v.ln.Close()
	for c := range v.conns {
		c.Close()
	}
}

// Again answers at the same address once more.
func (v *VPS) Again() error { return v.listen(v.Addr.Port) }

// Change alters what it is like from now on.
func (v *VPS) Change(edit func(*Options)) {
	v.mu.Lock()
	defer v.mu.Unlock()
	edit(&v.o)
}

// Authorize lets a line for authorized_keys sign in as user.
func (v *VPS) Authorize(user, line string) error {
	key, _, _, _, err := ssh.ParseAuthorizedKey([]byte(line))
	if err != nil {
		return err
	}
	v.mu.Lock()
	defer v.mu.Unlock()
	v.authorize(user, key)
	return nil
}

func (v *VPS) authorize(user string, key ssh.PublicKey) {
	if v.keys[user] == nil {
		v.keys[user] = map[string]bool{}
	}
	v.keys[user][string(key.Marshal())] = true
}

// Authorized reports whether user has any key left to sign in with.
func (v *VPS) Authorized(user string) bool {
	v.mu.Lock()
	defer v.mu.Unlock()
	return len(v.keys[user]) > 0
}

// Ran is the scripts that were run, in order.
func (v *VPS) Ran() []string {
	v.mu.Lock()
	defer v.mu.Unlock()
	return append([]string{}, v.ran...)
}

// Received is what it was last sent to unpack.
func (v *VPS) Received() string {
	v.mu.Lock()
	defer v.mu.Unlock()
	return v.received
}

// Asked is every host:port it was asked to open a connection to.
func (v *VPS) Asked() []string {
	v.mu.Lock()
	defer v.mu.Unlock()
	return append([]string{}, v.asked...)
}

func (v *VPS) serve(raw net.Conn) {
	v.mu.Lock()
	if v.stopped {
		v.mu.Unlock()
		raw.Close()
		return
	}
	v.conns[raw] = struct{}{}
	v.mu.Unlock()
	defer func() {
		raw.Close()
		v.mu.Lock()
		delete(v.conns, raw)
		v.mu.Unlock()
	}()
	conf := &ssh.ServerConfig{PublicKeyCallback: func(m ssh.ConnMetadata, key ssh.PublicKey) (*ssh.Permissions, error) {
		v.mu.Lock()
		defer v.mu.Unlock()
		if v.o.AnyKey || v.keys[m.User()][string(key.Marshal())] {
			return nil, nil
		}
		return nil, fmt.Errorf("%s has no such key", m.User())
	}}
	conf.AddHostKey(v.signer)
	c, chans, reqs, err := ssh.NewServerConn(raw, conf)
	if err != nil {
		return
	}
	go ssh.DiscardRequests(reqs)
	for ch := range chans {
		switch ch.ChannelType() {
		case "session":
			go v.session(c.User(), ch)
		case "direct-tcpip":
			go v.forward(ch)
		default:
			ch.Reject(ssh.UnknownChannelType, "no")
		}
	}
}

func (v *VPS) forward(ch ssh.NewChannel) {
	var to struct {
		Host       string
		Port       uint32
		OriginHost string
		OriginPort uint32
	}
	if ssh.Unmarshal(ch.ExtraData(), &to) != nil {
		ch.Reject(ssh.ConnectionFailed, "bad request")
		return
	}
	address := net.JoinHostPort(to.Host, strconv.Itoa(int(to.Port)))
	v.mu.Lock()
	v.asked = append(v.asked, address)
	closed, really := v.o.NoForwarding, v.o.Hosts[address]
	v.mu.Unlock()
	if closed {
		ch.Reject(ssh.Prohibited, "administratively prohibited")
		return
	}
	if really == "" && to.Host == "127.0.0.1" {
		really = address
	}
	if really == "" {
		ch.Reject(ssh.ConnectionFailed, "no route to host")
		return
	}
	out, err := net.DialTimeout("tcp", really, 5*time.Second)
	if err != nil {
		ch.Reject(ssh.ConnectionFailed, err.Error())
		return
	}
	in, reqs, err := ch.Accept()
	if err != nil {
		out.Close()
		return
	}
	go ssh.DiscardRequests(reqs)
	go func() {
		io.Copy(out, in)
		out.(*net.TCPConn).CloseWrite()
	}()
	io.Copy(in, out)
	in.Close()
	out.Close()
}

func (v *VPS) session(user string, ch ssh.NewChannel) {
	c, reqs, err := ch.Accept()
	if err != nil {
		return
	}
	defer c.Close()
	for r := range reqs {
		if r.Type != "exec" {
			r.Reply(false, nil)
			continue
		}
		var body struct{ Command string }
		ssh.Unmarshal(r.Payload, &body)
		r.Reply(true, nil)
		status := v.exec(user, body.Command, c)
		c.SendRequest("exit-status", false, ssh.Marshal(struct{ Status uint32 }{status}))
		return
	}
}

// exec answers a command as a VPS would.
func (v *VPS) exec(user, command string, c ssh.Channel) uint32 {
	v.mu.Lock()
	o := v.o
	v.mu.Unlock()
	switch command {
	case "id -u":
		if user == "root" {
			fmt.Fprintln(c, 0)
		} else {
			fmt.Fprintln(c, 1000)
		}
		return 0
	case "sudo -n id -u":
		if o.NoRoot {
			return 1
		}
		fmt.Fprintln(c, 0)
		return 0
	}
	script, _ := io.ReadAll(c)
	if strings.Contains(command, "tar -xzf -") {
		v.mu.Lock()
		v.ran, v.received = append(v.ran, "receive"), string(script)
		v.mu.Unlock()
		fmt.Fprintln(c, "dir=/tmp/x")
		return 0
	}
	vars := given(string(script))
	name := nameOf(string(script))
	v.mu.Lock()
	v.ran = append(v.ran, name)
	v.mu.Unlock()
	if o.Fail == name && name != "" {
		fmt.Fprintf(c, "warn something is wrong with %s\n", name)
		return 1
	}
	switch name {
	case "check":
		if o.NoSystemd {
			fmt.Fprintln(c, "problem=no-systemd")
			return 0
		}
		fmt.Fprint(c, "arch=x86_64\nready=yes\n")
	case "install":
		for i, step := range []string{"What it needs", "The user 'cobalt'", "The release binary", "The service's unit and settings", "A copy of the data, then the new binary", "The service", "Is it running?"} {
			fmt.Fprintf(c, "\n[%d/7] %s\n", i+1, step)
			time.Sleep(o.Pause)
		}
		password := o.Password
		if password == "" {
			password = vars["NEW_PASSWORD"]
		}
		if o.Install != nil {
			if err := o.Install(password); err != nil {
				fmt.Fprintln(c, err)
				return 1
			}
		}
		fmt.Fprintf(c, "port=%d\npassword=%s\ninstalled=v0.0.1\n", o.Port, password)
	case "tunnel", "seal":
		key, _, _, _, err := ssh.ParseAuthorizedKey([]byte(vars["PUBLIC_KEY"]))
		if err != nil {
			fmt.Fprintln(c, err)
			return 1
		}
		v.mu.Lock()
		if name == "tunnel" {
			v.authorize("cobalt-tunnel", key)
		} else {
			delete(v.keys[user], string(key.Marshal()))
		}
		v.mu.Unlock()
		if name == "tunnel" {
			fmt.Fprintln(c, "user=cobalt-tunnel")
		} else {
			fmt.Fprintln(c, "sealed=yes")
		}
	default:
		fmt.Fprintln(c, "no such script")
		return 127
	}
	return 0
}

// nameOf knows a script by what only it does.
func nameOf(script string) string {
	for mark, name := range map[string]string{
		"ready=yes": "check", "COBALT_BINARY=": "install", "useradd --system": "tunnel", "sealed=yes": "seal",
	} {
		if strings.Contains(script, mark) {
			return name
		}
	}
	return ""
}

// given is the variables a script was given: the shell itself unquotes them.
func given(script string) map[string]string {
	vars := map[string]string{}
	for _, line := range strings.Split(script, "\n") {
		name, value, ok := strings.Cut(line, "=")
		if !ok || name == "" || strings.Trim(name, "ABCDEFGHIJKLMNOPQRSTUVWXYZ_") != "" {
			break
		}
		if out, err := exec.Command("sh", "-c", "printf %s "+value).Output(); err == nil {
			vars[name] = string(out)
		}
	}
	return vars
}
