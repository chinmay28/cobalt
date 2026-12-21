// Package keep holds what a person has set up for a portal beyond the portal
// itself: where films were left, which channels were on lately, which
// categories are pinned. It is kept here, on the server, so that the phone,
// the laptop and the television all see the same; and because a phone's
// browser forgets what a page stored when the page has not been opened for a
// while.
//
// The server does not know what any of it means. Each profile has a small
// set of named JSON values, which the page reads whole when it opens the
// profile and replaces one at a time as they change.
package keep

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"sync"
)

const (
	// MaxValue is the largest value kept, in bytes.
	MaxValue = 256 << 10
	// MaxKeys is how many values one profile may have.
	MaxKeys = 64
)

var (
	// ErrKey says a key is not one this package will keep: it is made of
	// lower-case letters, digits, dots, dashes and underscores, 64 at most.
	ErrKey = errors.New("keep: not a key")
	// ErrValue says a value is not JSON, or is larger than MaxValue.
	ErrValue = errors.New("keep: not a value")
	// ErrFull says the profile already has MaxKeys values.
	ErrFull = errors.New("keep: too many values")
)

var (
	validKey     = regexp.MustCompile(`^[a-z0-9][a-z0-9._-]{0,63}$`)
	validProfile = regexp.MustCompile(`^[A-Za-z0-9_-]{1,64}$`)
)

// Store keeps each profile's values in a file of its own under Dir.
//
// The contract:
//
//   - All gives a profile's values, an empty map for a profile with none.
//   - Put replaces one value and Remove takes one away; either is on disk
//     before it returns, written whole to a new file that then takes the old
//     one's place, so a power cut leaves the old values or the new, never
//     half of each.
//   - Forget removes everything kept for a profile: it goes with the profile.
//   - A file that cannot be read as what Put wrote counts as no values, and
//     is replaced by the next Put.
//   - It is safe for use by many goroutines at once.
type Store struct {
	Dir string

	mu sync.Mutex
}

func (s *Store) path(profile string) (string, error) {
	if !validProfile.MatchString(profile) {
		return "", fmt.Errorf("keep: %q is not a profile id", profile)
	}
	return filepath.Join(s.Dir, profile+".json"), nil
}

func (s *Store) load(path string) map[string]json.RawMessage {
	out := map[string]json.RawMessage{}
	data, err := os.ReadFile(path)
	if err != nil {
		return out
	}
	if json.Unmarshal(data, &out) != nil || out == nil {
		return map[string]json.RawMessage{}
	}
	return out
}

// All is everything kept for a profile.
func (s *Store) All(profile string) (map[string]json.RawMessage, error) {
	path, err := s.path(profile)
	if err != nil {
		return nil, err
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.load(path), nil
}

// Put keeps value, which must be JSON, under key.
func (s *Store) Put(profile, key string, value json.RawMessage) error {
	if !validKey.MatchString(key) {
		return ErrKey
	}
	if len(value) == 0 || len(value) > MaxValue || !json.Valid(value) {
		return ErrValue
	}
	return s.change(profile, func(all map[string]json.RawMessage) error {
		if _, held := all[key]; !held && len(all) >= MaxKeys {
			return ErrFull
		}
		all[key] = value
		return nil
	})
}

// Remove takes away what is kept under key. Removing what is not there is
// fine.
func (s *Store) Remove(profile, key string) error {
	if !validKey.MatchString(key) {
		return ErrKey
	}
	return s.change(profile, func(all map[string]json.RawMessage) error {
		delete(all, key)
		return nil
	})
}

// Forget removes everything kept for a profile.
func (s *Store) Forget(profile string) error {
	path, err := s.path(profile)
	if err != nil {
		return err
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if err := os.Remove(path); err != nil && !errors.Is(err, os.ErrNotExist) {
		return err
	}
	return nil
}

func (s *Store) change(profile string, edit func(map[string]json.RawMessage) error) error {
	path, err := s.path(profile)
	if err != nil {
		return err
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	all := s.load(path)
	if err := edit(all); err != nil {
		return err
	}
	if len(all) == 0 {
		if err := os.Remove(path); err != nil && !errors.Is(err, os.ErrNotExist) {
			return err
		}
		return nil
	}
	data, err := json.Marshal(all)
	if err != nil {
		return err
	}
	if err := os.MkdirAll(s.Dir, 0o700); err != nil {
		return err
	}
	tmp, err := os.CreateTemp(s.Dir, ".keep-*")
	if err != nil {
		return err
	}
	defer os.Remove(tmp.Name())
	if _, err := tmp.Write(data); err != nil {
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
	return os.Rename(tmp.Name(), path)
}
