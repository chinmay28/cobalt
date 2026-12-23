// Package tunnel is an SSH connection to a machine that opens connections for
// this one: how to make it, and how to keep it up.
package tunnel

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"net"
	"strconv"
	"sync"
	"time"

	"golang.org/x/crypto/ssh"
)

// Target is a machine that answers SSH, and who to be there.
type Target struct {
	Host string `json:"host"`
	Port int    `json:"port"`
	User string `json:"user"`
}

// Address is host:port.
func (t Target) Address() string { return net.JoinHostPort(t.Host, strconv.Itoa(t.Port)) }

// ErrRefused is the machine turning the key away.
var ErrRefused = errors.New("tunnel: the machine did not take the key")

// ErrDown is what a connection asked of a Tunnel that is not up fails with.
var ErrDown = errors.New("the connection to the VPS is down")

// UnknownHost is a machine that showed another key than the one expected, or
// any key when none was. Nothing has been told to it: not even who we are.
type UnknownHost struct {
	// Key is what it showed.
	Key ssh.PublicKey
	// Expected is nil when there was nothing to compare with.
	Expected ssh.PublicKey
}

func (e *UnknownHost) Error() string {
	if e.Expected == nil {
		return "tunnel: the machine is not known yet; its key is " + ssh.FingerprintSHA256(e.Key)
	}
	return "tunnel: the machine's key has changed: it is " + ssh.FingerprintSHA256(e.Key) +
		" and was " + ssh.FingerprintSHA256(e.Expected)
}

const (
	dialWithin      = 15 * time.Second
	keepAliveEvery  = 15 * time.Second
	keepAliveWithin = 15 * time.Second
)

// Dial signs in to a machine by key. known is the key the machine must show.
//
// It fails with *UnknownHost when it shows another, or when known is nil;
// with ErrRefused when it does not take our key; and otherwise with the
// network's error.
func Dial(ctx context.Context, to Target, key ssh.Signer, known ssh.PublicKey) (*ssh.Client, error) {
	ctx, cancel := context.WithTimeout(ctx, dialWithin)
	defer cancel()
	raw, err := (&net.Dialer{KeepAlive: 30 * time.Second}).DialContext(ctx, "tcp", to.Address())
	if err != nil {
		return nil, err
	}
	// The handshake knows nothing of ctx: it is hung up on when ctx is done.
	stop := context.AfterFunc(ctx, func() { raw.Close() })
	var stranger *UnknownHost
	offered := false
	conf := &ssh.ClientConfig{
		User: to.User,
		Auth: []ssh.AuthMethod{ssh.PublicKeysCallback(func() ([]ssh.Signer, error) {
			offered = true
			return []ssh.Signer{key}, nil
		})},
		HostKeyCallback: func(_ string, _ net.Addr, shown ssh.PublicKey) error {
			if known == nil || !bytes.Equal(known.Marshal(), shown.Marshal()) {
				stranger = &UnknownHost{Key: shown, Expected: known}
				return stranger
			}
			return nil
		},
		HostKeyAlgorithms: algorithms(known),
	}
	c, chans, reqs, err := ssh.NewClientConn(raw, to.Address(), conf)
	if !stop() && err == nil {
		c.Close()
		err = ctx.Err()
	}
	if err != nil {
		raw.Close()
		switch {
		case stranger != nil:
			return nil, stranger
		case ctx.Err() != nil:
			return nil, ctx.Err()
		case offered:
			return nil, fmt.Errorf("%w (%v)", ErrRefused, err)
		}
		return nil, err
	}
	return ssh.NewClient(c, chans, reqs), nil
}

// algorithms asks for the kind of key that is known: a machine has several,
// and would otherwise be free to show another of its own.
func algorithms(known ssh.PublicKey) []string {
	switch {
	case known == nil:
		return nil
	case known.Type() == ssh.KeyAlgoRSA:
		return []string{ssh.KeyAlgoRSASHA512, ssh.KeyAlgoRSASHA256}
	default:
		return []string{known.Type()}
	}
}

// State is how a Tunnel stands.
type State struct {
	Up bool `json:"up"`
	// Since is when it came up, or went down.
	Since time.Time `json:"since"`
	// Failure is why it is down.
	Failure string `json:"failure,omitempty"`
}

// Tunnel is an SSH connection that is made again whenever it is lost. It is a
// route.Dialer: what it is asked for is opened by the machine at the far end.
//
// The contract:
//
//   - Nothing happens before Run, or once the context Run was given is done.
//   - DialContext while it is down waits a little for it to come up, and then
//     fails with ErrDown.
//   - A connection that has died without saying so is noticed within half a
//     minute.
//   - It is safe for use by many goroutines at once.
type Tunnel struct {
	// Dial makes the connection.
	Dial func(ctx context.Context) (*ssh.Client, error)
	// Log is told when it comes up and goes down; nothing when nil.
	Log func(string)
	// Patience is how long DialContext waits for it to come up; eight seconds
	// when zero.
	Patience time.Duration
	// Every is how often the far end is asked whether it is there; fifteen
	// seconds when zero.
	Every time.Duration
	// Wait is how long to wait before the nth try to make it again.
	Wait func(n int) time.Duration

	mu     sync.Mutex
	client *ssh.Client
	state  State
	change chan struct{} // closed, and replaced, when client changes
}

// State is how it stands now.
func (t *Tunnel) State() State {
	t.mu.Lock()
	defer t.mu.Unlock()
	return t.state
}

func (t *Tunnel) set(c *ssh.Client, failure string) {
	t.mu.Lock()
	was := t.state
	if t.client = c; c != nil {
		t.state = State{Up: true, Since: time.Now()}
	} else if was.Up || was.Since.IsZero() {
		t.state = State{Since: time.Now(), Failure: failure}
	} else {
		t.state.Failure = failure
	}
	if t.change != nil {
		close(t.change)
		t.change = nil
	}
	t.mu.Unlock()
	if t.Log == nil {
		return
	}
	if c != nil {
		t.Log("the tunnel to the VPS is up")
	} else if was.Up || was.Failure != failure {
		t.Log("the tunnel to the VPS is down: " + failure)
	}
}

func backoff(n int) time.Duration {
	if n > 5 {
		n = 5
	}
	return time.Second << n // 1, 2, 4 … 32 seconds
}

// Run keeps the tunnel up until ctx is done.
func (t *Tunnel) Run(ctx context.Context) {
	wait := t.Wait
	if wait == nil {
		wait = backoff
	}
	for n := 0; ctx.Err() == nil; {
		c, err := t.Dial(ctx)
		if err == nil {
			n = 0
			t.set(c, "")
			err = t.hold(ctx, c)
			c.Close()
		}
		if ctx.Err() != nil {
			break
		}
		t.set(nil, err.Error())
		timer := time.NewTimer(wait(n))
		n++
		select {
		case <-ctx.Done():
			timer.Stop()
		case <-timer.C:
		}
	}
	t.set(nil, "switched off")
}

// hold returns when c is lost, or ctx is done.
func (t *Tunnel) hold(ctx context.Context, c *ssh.Client) error {
	every := t.Every
	if every <= 0 {
		every = keepAliveEvery
	}
	gone := make(chan error, 1)
	go func() { gone <- c.Wait() }()
	tick := time.NewTicker(every)
	defer tick.Stop()
	for {
		select {
		case <-ctx.Done():
			return ctx.Err()
		case err := <-gone:
			if err == nil {
				err = errors.New("the VPS hung up")
			}
			return err
		case <-tick.C:
			answered := make(chan error, 1)
			go func() {
				_, _, err := c.SendRequest("keepalive@openssh.com", true, nil)
				answered <- err
			}()
			timer := time.NewTimer(min(keepAliveWithin, every))
			select {
			case err := <-answered:
				timer.Stop()
				if err != nil {
					return err
				}
			case <-ctx.Done():
				timer.Stop()
				return ctx.Err()
			case <-timer.C:
				return errors.New("the VPS stopped answering")
			}
		}
	}
}

// Ready waits until the tunnel is up: nil, or ctx's error.
func (t *Tunnel) Ready(ctx context.Context) error {
	_, err := t.wait(ctx)
	return err
}

func (t *Tunnel) wait(ctx context.Context) (*ssh.Client, error) {
	for {
		t.mu.Lock()
		c := t.client
		if c == nil && t.change == nil {
			t.change = make(chan struct{})
		}
		change := t.change
		t.mu.Unlock()
		if c != nil {
			return c, nil
		}
		select {
		case <-change:
		case <-ctx.Done():
			return nil, ctx.Err()
		}
	}
}

// DialContext has the far end open a connection to address.
func (t *Tunnel) DialContext(ctx context.Context, network, address string) (net.Conn, error) {
	patience := t.Patience
	if patience <= 0 {
		patience = 8 * time.Second
	}
	waiting, cancel := context.WithTimeout(ctx, patience)
	c, err := t.wait(waiting)
	cancel()
	if err != nil {
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		return nil, ErrDown
	}
	return Over(c).DialContext(ctx, network, address)
}

// Over is a Dialer through one SSH connection.
func Over(c *ssh.Client) Far { return Far{c} }

// Far opens connections at the far end of an SSH connection.
type Far struct{ client *ssh.Client }

// reachWithin is how long the far end is given to open a connection.
const reachWithin = 20 * time.Second

func (f Far) DialContext(ctx context.Context, network, address string) (net.Conn, error) {
	ctx, cancel := context.WithTimeout(ctx, reachWithin)
	defer cancel()
	return f.client.DialContext(ctx, network, address)
}

// Forbidden reports whether err is the far end refusing to open connections
// at all (AllowTcpForwarding no), and not failing to open one.
func Forbidden(err error) bool {
	var refused *ssh.OpenChannelError
	return errors.As(err, &refused) && refused.Reason == ssh.Prohibited
}
