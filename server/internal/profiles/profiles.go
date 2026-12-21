// Package profiles keeps the portals a household has set up: the profile
// model, the editor's validation, and a file to keep them in.
package profiles

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"

	"github.com/chinmay28/cobalt/server/internal/stalker"
)

// Profile is one portal that has been set up. Kept on the server only.
//
// The identity fields are stored as typed, and were validated by Draft.Errors
// on the way in.
type Profile struct {
	ID        string `json:"id"`
	Name      string `json:"name"`
	PortalURL string `json:"portalUrl"`
	// Endpoint is filled after the first successful login, so later ones skip
	// discovery.
	Endpoint  string `json:"endpoint,omitempty"`
	MAC       string `json:"mac"`
	Model     string `json:"model"`
	Serial    string `json:"serial,omitempty"`
	DeviceID  string `json:"deviceId,omitempty"`
	DeviceID2 string `json:"deviceId2,omitempty"`
	Signature string `json:"signature,omitempty"`
}

// Config is the portal this profile logs in to, as the box it claims to be in
// the time zone timezone.
func (p Profile) Config(timezone string) (stalker.Config, error) {
	mac, ok := stalker.ParseMAC(p.MAC)
	if !ok {
		return stalker.Config{}, fmt.Errorf("profile %s holds an invalid MAC", p.ID)
	}
	return stalker.Config{
		URL:      p.PortalURL,
		Endpoint: p.Endpoint,
		Identity: stalker.Identity{
			MAC: mac, Model: p.Model, Serial: p.Serial, DeviceID: p.DeviceID,
			DeviceID2: p.DeviceID2, Signature: p.Signature, Timezone: timezone,
		},
	}, nil
}

// Draft is what the profile editor holds while the user types: plain strings,
// checked by Errors before anything is saved.
type Draft struct {
	Name      string `json:"name"`
	PortalURL string `json:"portalUrl"`
	MAC       string `json:"mac"`
	Model     string `json:"model"`
	Serial    string `json:"serial"`
	DeviceID  string `json:"deviceId"`
	DeviceID2 string `json:"deviceId2"`
	Signature string `json:"signature"`
}

// Why a field was refused, for the editor to word.
const (
	Required   = "required"
	InvalidURL = "invalid_url"
	InvalidMAC = "invalid_mac"
	TooLong    = "too_long"
)

// MaxLength is the longest any field may be.
const MaxLength = 512

// Errors is every field's problem at once, by the field's JSON name, so the
// editor can mark them all. Empty when the draft is valid. A draft with no
// model is the default box, not an error.
func (d Draft) Errors() map[string]string {
	errs := map[string]string{}
	if strings.TrimSpace(d.Name) == "" {
		errs["name"] = Required
	}
	if strings.TrimSpace(d.PortalURL) == "" {
		errs["portalUrl"] = Required
	} else if _, ok := stalker.NormalizeURL(d.PortalURL); !ok {
		errs["portalUrl"] = InvalidURL
	}
	if !stalker.ValidMAC(d.MAC) {
		errs["mac"] = InvalidMAC
	}
	for field, value := range map[string]string{
		"name": d.Name, "portalUrl": d.PortalURL, "model": d.Model, "serial": d.Serial,
		"deviceId": d.DeviceID, "deviceId2": d.DeviceID2, "signature": d.Signature,
	} {
		if _, bad := errs[field]; !bad && len(value) > MaxLength {
			errs[field] = TooLong
		}
	}
	return errs
}

// Invalid is a draft's refusal: which fields, and why.
type Invalid struct{ Fields map[string]string }

func (e *Invalid) Error() string { return fmt.Sprintf("profiles: draft is not valid: %v", e.Fields) }

// ErrNotFound is the answer for a profile id that is not kept.
var ErrNotFound = errors.New("profiles: no such profile")

// profile is the profile a valid draft describes, tidied: trimmed, the MAC in
// its canonical form. A changed portal URL or MAC forgets the endpoint found
// for the old one.
func (d Draft) profile(id string, previous *Profile) Profile {
	mac, _ := stalker.ParseMAC(d.MAC)
	p := Profile{
		ID:        id,
		Name:      strings.TrimSpace(d.Name),
		PortalURL: strings.TrimSpace(d.PortalURL),
		MAC:       string(mac),
		Model:     strings.TrimSpace(d.Model),
		Serial:    strings.TrimSpace(d.Serial),
		DeviceID:  strings.TrimSpace(d.DeviceID),
		DeviceID2: strings.TrimSpace(d.DeviceID2),
		Signature: strings.TrimSpace(d.Signature),
	}
	if p.Model == "" {
		p.Model = stalker.DefaultModel
	}
	if previous != nil && previous.PortalURL == p.PortalURL && previous.MAC == p.MAC {
		p.Endpoint = previous.Endpoint
	}
	return p
}

// Store keeps the profiles in one JSON file, written whole and swapped into
// place, so a power cut leaves the old file or the new one and never half of
// either. The file holds what a portal knows a box by, so it is the owner's
// alone to read (0600).
//
// It is safe for use by many goroutines at once. Every method that changes
// something returns only once the change is on disk.
type Store struct {
	path string
	mu   sync.Mutex
	all  []Profile
}

// Open reads the profiles kept at path. A file that is not there yet is an
// empty store; one that cannot be read is an error, not an empty store, so a
// damaged file is never written over.
func Open(path string) (*Store, error) {
	s := &Store{path: path}
	data, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		return s, nil
	}
	if err != nil {
		return nil, err
	}
	var file struct {
		Profiles []Profile `json:"profiles"`
	}
	if err := json.Unmarshal(data, &file); err != nil {
		return nil, fmt.Errorf("profiles: %s cannot be read: %w", path, err)
	}
	s.all = file.Profiles
	return s, nil
}

// List is every profile, in the order they were added.
func (s *Store) List() []Profile {
	s.mu.Lock()
	defer s.mu.Unlock()
	return append([]Profile{}, s.all...)
}

// Get is the profile with id; ErrNotFound if there is none.
func (s *Store) Get(id string) (Profile, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if i := s.index(id); i >= 0 {
		return s.all[i], nil
	}
	return Profile{}, ErrNotFound
}

// Create adds the profile a draft describes, under a new id. It fails with
// *Invalid for a draft that is not valid.
func (s *Store) Create(d Draft) (Profile, error) {
	if errs := d.Errors(); len(errs) > 0 {
		return Profile{}, &Invalid{Fields: errs}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	p := d.profile(newID(), nil)
	return p, s.save(append(append([]Profile{}, s.all...), p))
}

// Update replaces the profile with id by what a draft describes.
func (s *Store) Update(id string, d Draft) (Profile, error) {
	if errs := d.Errors(); len(errs) > 0 {
		return Profile{}, &Invalid{Fields: errs}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	i := s.index(id)
	if i < 0 {
		return Profile{}, ErrNotFound
	}
	p := d.profile(id, &s.all[i])
	next := append([]Profile{}, s.all...)
	next[i] = p
	return p, s.save(next)
}

// SetEndpoint remembers the endpoint a login found, so the next skips
// discovery. Nothing happens for a profile that has gone.
func (s *Store) SetEndpoint(id, endpoint string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	i := s.index(id)
	if i < 0 || s.all[i].Endpoint == endpoint {
		return nil
	}
	next := append([]Profile{}, s.all...)
	next[i].Endpoint = endpoint
	return s.save(next)
}

// Delete forgets the profile with id; ErrNotFound if there is none.
func (s *Store) Delete(id string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	i := s.index(id)
	if i < 0 {
		return ErrNotFound
	}
	next := append([]Profile{}, s.all[:i]...)
	return s.save(append(next, s.all[i+1:]...))
}

func (s *Store) index(id string) int {
	for i, p := range s.all {
		if p.ID == id {
			return i
		}
	}
	return -1
}

// save writes next to disk and, only if that worked, makes it what is kept.
// Call with mu held.
func (s *Store) save(next []Profile) error {
	data, err := json.MarshalIndent(struct {
		Profiles []Profile `json:"profiles"`
	}{next}, "", "  ")
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(s.path), 0o700); err != nil {
		return err
	}
	tmp, err := os.CreateTemp(filepath.Dir(s.path), ".profiles-*")
	if err != nil {
		return err
	}
	defer os.Remove(tmp.Name())
	if err := tmp.Chmod(0o600); err != nil {
		tmp.Close()
		return err
	}
	if _, err := tmp.Write(append(data, '\n')); err != nil {
		tmp.Close()
		return err
	}
	if err := tmp.Sync(); err != nil {
		tmp.Close()
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	if err := os.Rename(tmp.Name(), s.path); err != nil {
		return err
	}
	s.all = next
	return nil
}

func newID() string {
	b := make([]byte, 8)
	if _, err := rand.Read(b); err != nil {
		panic("profiles: no randomness: " + err.Error())
	}
	return hex.EncodeToString(b)
}
