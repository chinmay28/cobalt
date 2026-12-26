// Package control is who may say what the clients of one VPS list: the
// clients that go by it, which of them is the primary, the policies the
// primary has written and which client has which.
//
// It is kept by the Cobalt on the VPS, which every client reaches down its
// own tunnel; package audit, beside it, keeps what they watched. The clients'
// side of it is in package vps.
package control

import (
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"
)

// HeldFor is how long after the primary last accessed something nobody else
// can take its part.
const HeldFor = 7 * 24 * time.Hour

// Client is one app that goes by the VPS: an Android device, or a Cobalt
// server with all its screens.
type Client struct {
	ID   string `json:"id"`
	Name string `json:"name"`
	// Policy is the id of the policy it is under; empty for none.
	Policy string `json:"policy,omitempty"`
	// Direct says the primary lets it reach the portals straight from where
	// it is, with the VPS proxy off. The primary itself always may.
	Direct bool `json:"direct,omitempty"`
	// Since is when it first came; Seen when it last asked how it stands;
	// Accessed when it last played something.
	Since    time.Time `json:"since"`
	Seen     time.Time `json:"seen,omitzero"`
	Accessed time.Time `json:"accessed,omitzero"`
	// Proof is the hash of the token that shows a caller to be this client.
	Proof string `json:"proof,omitempty"`
}

// Primary is which client writes the policies and reads what was watched.
type Primary struct {
	Client string    `json:"client"`
	Since  time.Time `json:"since"`
}

// CanClaim reports whether claimant may be the primary at now. It may when
// nobody is, when it already is, and when the one who is has accessed
// nothing for HeldFor. accessed is the primary's last-accessed time: when it
// last played something by the VPS; zero for never, and then the part is
// anyone's. Taking the part is not accessing: a primary holds it by watching.
func CanClaim(primary *Primary, accessed time.Time, claimant string, now time.Time) bool {
	if primary == nil || primary.Client == claimant {
		return true
	}
	return accessed.IsZero() || now.Sub(accessed) > HeldFor
}

// Standing is how things stand for one client.
type Standing struct {
	Client ClientView `json:"client"`
	// Primary is nil when nobody is.
	Primary   *PrimaryView `json:"primary"`
	IsPrimary bool         `json:"isPrimary"`
	// InCharge says this client has the primary's rights: it is the primary,
	// or nobody is, and then every client has them.
	InCharge bool `json:"inCharge"`
	// CanClaim says the part is this client's for the asking.
	CanClaim bool `json:"canClaim"`
	// Direct says this client may switch the VPS proxy off: it is in
	// charge, or the primary has said it may.
	Direct bool `json:"direct"`
	// Policy is the one this client is under; nil for none.
	Policy *Policy `json:"policy"`
}

// ClientView is a client as others see it: without its proof.
type ClientView struct {
	ID       string    `json:"id"`
	Name     string    `json:"name"`
	Policy   string    `json:"policy,omitempty"`
	Direct   bool      `json:"direct,omitempty"`
	Since    time.Time `json:"since"`
	Seen     time.Time `json:"seen,omitzero"`
	Accessed time.Time `json:"accessed,omitzero"`
	Primary  bool      `json:"primary,omitempty"`
}

// PrimaryView is the primary, by name, and until when the part is held.
type PrimaryView struct {
	ID    string    `json:"id"`
	Name  string    `json:"name"`
	Since time.Time `json:"since"`
	// Accessed is when it last watched something; HeldUntil when the part
	// can be taken from it, if it watches nothing more.
	Accessed  time.Time `json:"accessed,omitzero"`
	HeldUntil time.Time `json:"heldUntil,omitzero"`
}

// What a request that cannot be done fails with.
var (
	ErrUnknown    = errors.New("control: no such client, or not its token")
	ErrHeld       = errors.New("control: another client is the primary, and has watched something this week")
	ErrNotPrimary = errors.New("control: only the primary may do that, or anyone while nobody is")
	ErrNotFound   = errors.New("control: no such policy or client")
	ErrInvalid    = errors.New("control: that is not a policy")
	ErrFull       = errors.New("control: there are as many as will be kept")
)

type state struct {
	Clients  []Client  `json:"clients"`
	Primary  *Primary  `json:"primary,omitempty"`
	Policies []Policy  `json:"policies"`
	Saved    time.Time `json:"saved,omitzero"`
}

// Store keeps the clients, the primary and the policies in one file.
//
// The contract:
//
//   - A client is known by an id and shown to be itself by a token, both
//     given once by Register. Nothing is done for a caller without them.
//   - There is at most one primary. Claim makes a client it by CanClaim's
//     rule and no other way; Resign gives the part up.
//   - Only the primary changes policies, who is under which, and who else
//     may go straight to the portals. Deleting a
//     policy leaves the clients that were under it under none.
//   - What is changed is on disk before the call returns, except when a
//     client was seen, which is written with the next change or within a
//     minute.
//   - It is safe for use by many goroutines at once.
type Store struct {
	path string
	now  func() time.Time

	mu sync.Mutex
	s  state
}

// Open reads the file at path, or begins with nothing if there is none.
func Open(path string) (*Store, error) {
	st := &Store{path: path, now: time.Now}
	data, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		return st, nil
	}
	if err != nil {
		return nil, err
	}
	if err := json.Unmarshal(data, &st.s); err != nil {
		return nil, errors.New("control: " + path + " cannot be read: " + err.Error())
	}
	return st, nil
}

// Clock has the store tell the time by now; for tests.
func (st *Store) Clock(now func() time.Time) { st.now = now }

func (st *Store) save() error {
	st.s.Saved = st.now()
	data, err := json.MarshalIndent(st.s, "", "  ")
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(st.path), 0o700); err != nil {
		return err
	}
	tmp, err := os.CreateTemp(filepath.Dir(st.path), ".control-*")
	if err != nil {
		return err
	}
	defer os.Remove(tmp.Name())
	_, err = tmp.Write(append(data, '\n'))
	if closing := tmp.Close(); err == nil {
		err = closing
	}
	if err != nil {
		return err
	}
	return os.Rename(tmp.Name(), st.path)
}

// change does edit to a copy of what is kept, and keeps the copy only if it
// could be written.
func (st *Store) change(edit func(*state) error) error {
	next := st.s
	next.Clients = append([]Client{}, st.s.Clients...)
	next.Policies = append([]Policy{}, st.s.Policies...)
	if st.s.Primary != nil {
		p := *st.s.Primary
		next.Primary = &p
	}
	if err := edit(&next); err != nil {
		return err
	}
	was := st.s
	st.s = next
	if err := st.save(); err != nil {
		st.s = was
		return err
	}
	return nil
}

func random(n int) string {
	b := make([]byte, n)
	if _, err := rand.Read(b); err != nil {
		panic("control: no randomness: " + err.Error())
	}
	return base64.RawURLEncoding.EncodeToString(b)
}

func proof(token string) string {
	sum := sha256.Sum256([]byte(token))
	return hex.EncodeToString(sum[:])
}

func (s *state) client(id string) int {
	for i := range s.Clients {
		if s.Clients[i].ID == id {
			return i
		}
	}
	return -1
}

func (s *state) policy(id string) int {
	for i := range s.Policies {
		if s.Policies[i].ID == id {
			return i
		}
	}
	return -1
}

// Register takes a new client in under name, and returns it with the token
// that will show it to be itself. The token is kept nowhere here.
func (st *Store) Register(name string) (Client, string, error) {
	st.mu.Lock()
	defer st.mu.Unlock()
	if name = cut(strings.TrimSpace(name), 80); name == "" {
		name = "Cobalt TV"
	}
	token := random(24)
	c := Client{ID: "c" + random(9), Name: name, Since: st.now(), Seen: st.now(), Proof: proof(token)}
	err := st.change(func(s *state) error {
		if len(s.Clients) >= maxClients {
			return ErrFull
		}
		s.Clients = append(s.Clients, c)
		return nil
	})
	return c, token, err
}

// Auth is the client that id and token are the id and token of, seen now.
func (st *Store) Auth(id, token string) (Client, error) {
	st.mu.Lock()
	defer st.mu.Unlock()
	i := st.s.client(id)
	if i < 0 || subtle.ConstantTimeCompare([]byte(st.s.Clients[i].Proof), []byte(proof(token))) != 1 {
		return Client{}, ErrUnknown
	}
	st.s.Clients[i].Seen = st.now()
	if st.now().Sub(st.s.Saved) > time.Minute {
		st.save() // Only when it was seen: nothing is lost if it cannot be written.
	}
	return st.s.Clients[i], nil
}

// Accessed notes that the client watched something at at.
func (st *Store) Accessed(id string, at time.Time) error {
	st.mu.Lock()
	defer st.mu.Unlock()
	return st.change(func(s *state) error {
		i := s.client(id)
		if i < 0 {
			return ErrUnknown
		}
		if at.After(s.Clients[i].Accessed) {
			s.Clients[i].Accessed = at
		}
		return nil
	})
}

func (st *Store) isPrimary(id string) bool { return st.s.Primary != nil && st.s.Primary.Client == id }

// inCharge reports whether the client has the primary's rights: while nobody
// has taken the part, every client has them.
func (st *Store) inCharge(id string) bool { return st.s.Primary == nil || st.s.Primary.Client == id }

func (st *Store) primaryAccessed() time.Time {
	if st.s.Primary == nil {
		return time.Time{}
	}
	if i := st.s.client(st.s.Primary.Client); i >= 0 {
		return st.s.Clients[i].Accessed
	}
	return time.Time{}
}

// Claim makes the client the primary, or fails with ErrHeld.
func (st *Store) Claim(id string) error {
	st.mu.Lock()
	defer st.mu.Unlock()
	if st.s.client(id) < 0 {
		return ErrUnknown
	}
	if st.isPrimary(id) {
		return nil
	}
	if !CanClaim(st.s.Primary, st.primaryAccessed(), id, st.now()) {
		return ErrHeld
	}
	return st.change(func(s *state) error {
		s.Primary = &Primary{Client: id, Since: st.now()}
		return nil
	})
}

// Resign leaves nobody the primary, if the client is it.
func (st *Store) Resign(id string) error {
	st.mu.Lock()
	defer st.mu.Unlock()
	if !st.isPrimary(id) {
		return ErrNotPrimary
	}
	return st.change(func(s *state) error {
		s.Primary = nil
		return nil
	})
}

func (st *Store) view(c Client) ClientView {
	return ClientView{ID: c.ID, Name: c.Name, Policy: c.Policy, Direct: c.Direct, Since: c.Since, Seen: c.Seen, Accessed: c.Accessed, Primary: st.isPrimary(c.ID)}
}

// Standing is how things stand for the client.
func (st *Store) Standing(id string) (Standing, error) {
	st.mu.Lock()
	defer st.mu.Unlock()
	i := st.s.client(id)
	if i < 0 {
		return Standing{}, ErrUnknown
	}
	c := st.s.Clients[i]
	out := Standing{Client: st.view(c), IsPrimary: st.isPrimary(id), InCharge: st.inCharge(id)}
	out.Direct = out.InCharge || c.Direct
	accessed := st.primaryAccessed()
	out.CanClaim = !out.IsPrimary && CanClaim(st.s.Primary, accessed, id, st.now())
	if p := st.s.Primary; p != nil {
		v := &PrimaryView{ID: p.Client, Since: p.Since, Accessed: accessed}
		if j := st.s.client(p.Client); j >= 0 {
			v.Name = st.s.Clients[j].Name
		}
		if !accessed.IsZero() {
			v.HeldUntil = accessed.Add(HeldFor)
		}
		out.Primary = v
	}
	if j := st.s.policy(c.Policy); j >= 0 {
		p := st.s.Policies[j]
		out.Policy = &p
	}
	return out, nil
}

// Clients is every client, the one seen last first, for the primary.
func (st *Store) Clients(asker string) ([]ClientView, error) {
	st.mu.Lock()
	defer st.mu.Unlock()
	if !st.inCharge(asker) {
		return nil, ErrNotPrimary
	}
	out := make([]ClientView, 0, len(st.s.Clients))
	for _, c := range st.s.Clients {
		out = append(out, st.view(c))
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].Seen.After(out[j].Seen) })
	return out, nil
}

// Names is every client's name by its id, for what was watched to be read by.
func (st *Store) Names() map[string]string {
	st.mu.Lock()
	defer st.mu.Unlock()
	out := map[string]string{}
	for _, c := range st.s.Clients {
		out[c.ID] = c.Name
	}
	return out
}

// IsPrimary reports whether the client is the primary.
func (st *Store) IsPrimary(id string) bool {
	st.mu.Lock()
	defer st.mu.Unlock()
	return st.isPrimary(id)
}

// InCharge reports whether the client has the primary's rights: it is the
// primary, or nobody is.
func (st *Store) InCharge(id string) bool {
	st.mu.Lock()
	defer st.mu.Unlock()
	return st.inCharge(id)
}

// Assign puts client under the policy with id policy, or under none for "".
func (st *Store) Assign(asker, client, policy string) error {
	st.mu.Lock()
	defer st.mu.Unlock()
	if !st.inCharge(asker) {
		return ErrNotPrimary
	}
	return st.change(func(s *state) error {
		i := s.client(client)
		if i < 0 || (policy != "" && s.policy(policy) < 0) {
			return ErrNotFound
		}
		s.Clients[i].Policy = policy
		return nil
	})
}

// AllowDirect says whether client may reach the portals with the VPS proxy
// off.
func (st *Store) AllowDirect(asker, client string, direct bool) error {
	st.mu.Lock()
	defer st.mu.Unlock()
	if !st.inCharge(asker) {
		return ErrNotPrimary
	}
	return st.change(func(s *state) error {
		i := s.client(client)
		if i < 0 {
			return ErrNotFound
		}
		s.Clients[i].Direct = direct
		return nil
	})
}

// Remove forgets a client that is not the primary itself: its token is good
// for nothing after, and it comes back, if it does, as a new one under no
// policy. What it watched stays.
func (st *Store) Remove(asker, client string) error {
	st.mu.Lock()
	defer st.mu.Unlock()
	if !st.inCharge(asker) {
		return ErrNotPrimary
	}
	return st.change(func(s *state) error {
		i := s.client(client)
		if i < 0 || client == asker {
			return ErrNotFound
		}
		s.Clients = append(s.Clients[:i], s.Clients[i+1:]...)
		return nil
	})
}

// Policies is every policy, by name, for the primary.
func (st *Store) Policies(asker string) ([]Policy, error) {
	st.mu.Lock()
	defer st.mu.Unlock()
	if !st.inCharge(asker) {
		return nil, ErrNotPrimary
	}
	out := append([]Policy{}, st.s.Policies...)
	sort.SliceStable(out, func(i, j int) bool { return strings.ToLower(out[i].Name) < strings.ToLower(out[j].Name) })
	return out, nil
}

// PutPolicy keeps p: as a new policy when it has no id, in the place of the
// one with its id otherwise. It returns the policy as kept.
func (st *Store) PutPolicy(asker string, p Policy) (Policy, error) {
	st.mu.Lock()
	defer st.mu.Unlock()
	if !st.inCharge(asker) {
		return Policy{}, ErrNotPrimary
	}
	p, ok := p.clean()
	if !ok {
		return Policy{}, ErrInvalid
	}
	err := st.change(func(s *state) error {
		if p.ID == "" {
			if len(s.Policies) >= maxPolicies {
				return ErrFull
			}
			p.ID = "p" + random(9)
			s.Policies = append(s.Policies, p)
			return nil
		}
		i := s.policy(p.ID)
		if i < 0 {
			return ErrNotFound
		}
		s.Policies[i] = p
		return nil
	})
	return p, err
}

// DeletePolicy forgets a policy; the clients under it are under none.
func (st *Store) DeletePolicy(asker, id string) error {
	st.mu.Lock()
	defer st.mu.Unlock()
	if !st.inCharge(asker) {
		return ErrNotPrimary
	}
	return st.change(func(s *state) error {
		i := s.policy(id)
		if i < 0 {
			return ErrNotFound
		}
		s.Policies = append(s.Policies[:i], s.Policies[i+1:]...)
		for j := range s.Clients {
			if s.Clients[j].Policy == id {
				s.Clients[j].Policy = ""
			}
		}
		return nil
	})
}
