package vps

import (
	"crypto/ed25519"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"encoding/pem"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"

	"golang.org/x/crypto/ssh"

	"github.com/chinmay28/cobalt/server/internal/tunnel"
)

// config is what is kept between runs, in one file only its owner can read:
// it holds a private key.
type config struct {
	Target tunnel.Target `json:"target"`
	// PrivateKey is the key pair's private half, as OpenSSH writes one.
	PrivateKey string `json:"privateKey"`
	// PublicKey is the line for authorized_keys.
	PublicKey string `json:"publicKey"`
	// HostKey is what the VPS showed, once a person has agreed to it.
	HostKey string `json:"hostKey,omitempty"`
	// TunnelUser is who the everyday tunnel signs in as; empty until setup
	// has made one.
	TunnelUser string `json:"tunnelUser,omitempty"`
	// Port and Password are the VPS's own Cobalt's.
	Port     int    `json:"port,omitempty"`
	Password string `json:"password,omitempty"`
	// Version is what was installed there.
	Version string    `json:"version,omitempty"`
	SetUpAt time.Time `json:"setUpAt,omitzero"`
	// On says everything goes by the VPS.
	On bool `json:"on"`
	// Mirror is what has been copied there.
	Mirror mirrored `json:"mirror"`
	// Client is who this server is to the VPS's Cobalt, and Ruled what that
	// last said of how it stands: see control.go.
	Client identity `json:"client,omitzero"`
	Ruled  ruled    `json:"ruled,omitzero"`
}

// ready reports whether setup has been through, so the tunnel can be used.
func (c config) ready() bool { return c.TunnelUser != "" && c.HostKey != "" }

func (c config) signer() (ssh.Signer, error) { return ssh.ParsePrivateKey([]byte(c.PrivateKey)) }

func (c config) hostKey() ssh.PublicKey {
	key, _, _, _, err := ssh.ParseAuthorizedKey([]byte(c.HostKey))
	if err != nil {
		return nil
	}
	return key
}

// newKey fills in a key pair. name goes at the end of the public line, for
// the person who finds it in authorized_keys one day.
func (c *config) newKey(name string) error {
	public, private, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		return err
	}
	block, err := ssh.MarshalPrivateKey(private, name)
	if err != nil {
		return err
	}
	line, err := ssh.NewPublicKey(public)
	if err != nil {
		return err
	}
	c.PrivateKey = string(pem.EncodeToMemory(block))
	c.PublicKey = strings.TrimSpace(string(ssh.MarshalAuthorizedKey(line))) + " " + name
	return nil
}

var unsafeInName = regexp.MustCompile(`[^A-Za-z0-9._-]+`)

func keyName() string {
	host, _ := os.Hostname()
	if host = strings.Trim(unsafeInName.ReplaceAllString(host, "-"), "-"); host == "" {
		return "cobalt-tv"
	}
	return "cobalt-tv@" + host
}

func newPassword() string {
	b := make([]byte, 18)
	if _, err := rand.Read(b); err != nil {
		panic("vps: no randomness: " + err.Error())
	}
	return base64.RawURLEncoding.EncodeToString(b)
}

var (
	hostShape = regexp.MustCompile(`^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$|^[0-9A-Fa-f:]+$`)
	userShape = regexp.MustCompile(`^[A-Za-z_][A-Za-z0-9_.-]{0,31}$`)
)

// Invalid is a target that is no use, by field.
type Invalid struct{ Fields map[string]string }

func (e *Invalid) Error() string {
	return fmt.Sprintf("vps: not a machine to sign in to: %v", e.Fields)
}

// clean tidies what was typed: port 22 and root when left out.
func clean(t tunnel.Target) (tunnel.Target, error) {
	t.Host, t.User = strings.Trim(strings.TrimSpace(t.Host), "[]"), strings.TrimSpace(t.User)
	if t.Port == 0 {
		t.Port = 22
	}
	if t.User == "" {
		t.User = "root"
	}
	bad := map[string]string{}
	if t.Host == "" {
		bad["host"] = "required"
	} else if len(t.Host) > 253 || !hostShape.MatchString(t.Host) {
		bad["host"] = "invalid"
	}
	if t.Port < 1 || t.Port > 65535 {
		bad["port"] = "invalid"
	}
	if !userShape.MatchString(t.User) {
		bad["user"] = "invalid"
	}
	if len(bad) > 0 {
		return t, &Invalid{Fields: bad}
	}
	return t, nil
}

// load reads the file at path; a config with nothing in it when there is none
// yet. One that cannot be read is an error and not an empty config: it may
// have said that everything goes by the VPS.
func load(path string) (config, error) {
	var c config
	data, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		return c, nil
	}
	if err != nil {
		return c, err
	}
	if err := json.Unmarshal(data, &c); err != nil {
		return c, fmt.Errorf("vps: %s cannot be read: %w", path, err)
	}
	if c.On && !c.ready() {
		return c, fmt.Errorf("vps: %s says to go by a VPS and not how", path)
	}
	if c.PrivateKey != "" {
		if _, err := c.signer(); err != nil {
			return c, fmt.Errorf("vps: the key in %s cannot be read: %w", path, err)
		}
	}
	return c, nil
}

// save writes c whole to a new file that then takes the old one's place.
func save(path string, c config) error {
	data, err := json.MarshalIndent(c, "", "  ")
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return err
	}
	tmp, err := os.CreateTemp(filepath.Dir(path), ".vps-*") // 0600
	if err != nil {
		return err
	}
	defer os.Remove(tmp.Name())
	_, err = tmp.Write(append(data, '\n'))
	if err == nil {
		err = tmp.Sync()
	}
	if closing := tmp.Close(); err == nil {
		err = closing
	}
	if err != nil {
		return err
	}
	return os.Rename(tmp.Name(), path)
}
