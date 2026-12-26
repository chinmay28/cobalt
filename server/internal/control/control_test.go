package control

import (
	"errors"
	"path/filepath"
	"testing"
	"time"
)

type clock struct{ at time.Time }

func (c *clock) now() time.Time { return c.at }

func open(t *testing.T) (*Store, *clock, string) {
	t.Helper()
	path := filepath.Join(t.TempDir(), "control.json")
	st, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	c := &clock{time.Date(2026, 12, 1, 12, 0, 0, 0, time.UTC)}
	st.Clock(c.now)
	return st, c, path
}

func join(t *testing.T, st *Store, name string) string {
	t.Helper()
	c, token, err := st.Register(name)
	if err != nil {
		t.Fatal(err)
	}
	if got, err := st.Auth(c.ID, token); err != nil || got.Name != name {
		t.Fatalf("Auth(%s) = %v, %v", name, got, err)
	}
	return c.ID
}

func TestCanClaim(t *testing.T) {
	now := time.Date(2026, 12, 20, 0, 0, 0, 0, time.UTC)
	ago := func(d time.Duration) time.Time { return now.Add(-d) }
	day := 24 * time.Hour
	for _, c := range []struct {
		name     string
		primary  *Primary
		accessed time.Time
		who      string
		want     bool
	}{
		{"nobody is the primary", nil, time.Time{}, "b", true},
		{"it is the primary already", &Primary{"a", ago(day)}, ago(time.Hour), "a", true},
		{"the primary watched yesterday", &Primary{"a", ago(30 * day)}, ago(day), "b", false},
		{"the primary watched eight days ago", &Primary{"a", ago(30 * day)}, ago(8 * day), "b", true},
		{"the primary watched just under a week ago", &Primary{"a", ago(30 * day)}, ago(7*day - time.Minute), "b", false},
		{"the primary took the part yesterday and has watched nothing", &Primary{"a", ago(day)}, time.Time{}, "b", true},
		{"the primary took the part today and watched nine days ago", &Primary{"a", ago(time.Hour)}, ago(9 * day), "b", true},
		{"the primary took the part a month ago and has watched nothing", &Primary{"a", ago(30 * day)}, time.Time{}, "b", true},
	} {
		if got := CanClaim(c.primary, c.accessed, c.who, now); got != c.want {
			t.Errorf("%s: CanClaim = %v, want %v", c.name, got, c.want)
		}
	}
}

func TestAClientIsItselfOnlyWithItsToken(t *testing.T) {
	st, _, _ := open(t)
	c, token, _ := st.Register("  Living room  ")
	if c.Name != "Living room" {
		t.Errorf("name = %q", c.Name)
	}
	if _, err := st.Auth(c.ID, token+"x"); !errors.Is(err, ErrUnknown) {
		t.Errorf("a wrong token: %v", err)
	}
	if _, err := st.Auth("nobody", token); !errors.Is(err, ErrUnknown) {
		t.Errorf("a wrong id: %v", err)
	}
}

func TestThePrimaryIsHeldForAWeekOfItsWatching(t *testing.T) {
	st, c, _ := open(t)
	a, b := join(t, st, "A"), join(t, st, "B")
	if s, _ := st.Standing(a); !s.CanClaim || s.Primary != nil || !s.InCharge || !s.Direct {
		t.Fatalf("before anyone claims: %+v", s)
	}
	if err := st.Claim(a); err != nil {
		t.Fatal(err)
	}
	if err := st.Claim(a); err != nil {
		t.Errorf("claiming twice: %v", err)
	}
	// Taking the part does not hold it: watching does.
	if s, _ := st.Standing(b); !s.CanClaim || !s.Primary.HeldUntil.IsZero() {
		t.Errorf("A has watched nothing, and B is told it cannot claim: %+v", s)
	}
	st.Accessed(a, c.at)
	if err := st.Claim(b); !errors.Is(err, ErrHeld) {
		t.Fatalf("B took it from A, which has just watched: %v", err)
	}
	s, _ := st.Standing(b)
	if s.IsPrimary || s.CanClaim || s.Primary == nil || s.Primary.Name != "A" || !s.Primary.HeldUntil.Equal(c.at.Add(HeldFor)) {
		t.Errorf("B's standing: %+v %+v", s, s.Primary)
	}
	// A watches on the sixth day: held for a week from then.
	c.at = c.at.Add(6 * 24 * time.Hour)
	st.Accessed(a, c.at)
	c.at = c.at.Add(6 * 24 * time.Hour)
	if err := st.Claim(b); !errors.Is(err, ErrHeld) {
		t.Fatalf("B took it six days after A watched: %v", err)
	}
	c.at = c.at.Add(25 * time.Hour)
	if s, _ := st.Standing(b); !s.CanClaim {
		t.Error("B is not told it can claim")
	}
	if err := st.Claim(b); err != nil {
		t.Fatalf("B could not take it a week after A watched: %v", err)
	}
	if st.IsPrimary(a) || !st.IsPrimary(b) {
		t.Error("the part did not move")
	}
	if err := st.Resign(a); !errors.Is(err, ErrNotPrimary) {
		t.Errorf("A resigned a part it has not: %v", err)
	}
	if err := st.Resign(b); err != nil {
		t.Fatal(err)
	}
	if err := st.Claim(a); err != nil {
		t.Errorf("nobody holds it, and A cannot take it: %v", err)
	}
}

func TestOnlyThePrimaryWritesPoliciesAndGivesThem(t *testing.T) {
	st, _, path := open(t)
	a, b := join(t, st, "A"), join(t, st, "B")
	kids := Policy{Name: " Kids ", Rules: []Rule{
		{Portal: "tv.example/stalker_portal", Section: "live", Categories: []Category{{ID: "3", Title: "Kids"}, {ID: "3"}, {ID: ""}}},
		{Portal: "tv.example/stalker_portal", Section: "live", Categories: []Category{{ID: "9"}}},
		{Portal: "", Section: "vod"},
	}}
	// While nobody is the primary, every client has its rights.
	if !st.InCharge(a) || !st.InCharge(b) {
		t.Fatal("nobody is the primary, and not everyone is in charge")
	}
	if at, _ := st.Standing(b); !at.InCharge || !at.Direct || at.IsPrimary {
		t.Fatalf("B, while nobody is the primary: %+v", at)
	}
	early, err := st.PutPolicy(b, Policy{Name: "Early"})
	if err != nil {
		t.Fatalf("a policy, while nobody is the primary: %v", err)
	}
	if err := st.Assign(b, a, early.ID); err != nil {
		t.Fatalf("giving it out, while nobody is the primary: %v", err)
	}
	if list, err := st.Clients(b); err != nil || len(list) != 2 {
		t.Fatalf("the clients, while nobody is the primary: %v %v", list, err)
	}
	if err := st.DeletePolicy(a, early.ID); err != nil {
		t.Fatal(err)
	}
	// Once one is, the rest are not.
	if err := st.Claim(a); err != nil {
		t.Fatal(err)
	}
	if st.InCharge(b) || !st.InCharge(a) {
		t.Fatal("A is the primary, and B is still in charge")
	}
	if at, _ := st.Standing(b); at.InCharge || at.Direct {
		t.Fatalf("B, once A is the primary: %+v", at)
	}
	if _, err := st.PutPolicy(b, kids); !errors.Is(err, ErrNotPrimary) {
		t.Fatalf("a policy from one who is not the primary: %v", err)
	}
	if _, err := st.Policies(b); !errors.Is(err, ErrNotPrimary) {
		t.Errorf("the policies, read by one who is not the primary: %v", err)
	}
	if _, err := st.Clients(b); !errors.Is(err, ErrNotPrimary) {
		t.Errorf("the clients, read by one who is not the primary: %v", err)
	}
	st.Claim(a)
	if _, err := st.PutPolicy(a, Policy{Name: "  "}); !errors.Is(err, ErrInvalid) {
		t.Errorf("a policy with no name: %v", err)
	}
	made, err := st.PutPolicy(a, kids)
	if err != nil {
		t.Fatal(err)
	}
	if made.ID == "" || made.Name != "Kids" || len(made.Rules) != 1 || len(made.Rules[0].Categories) != 1 {
		t.Fatalf("kept as %+v", made)
	}
	if err := st.Assign(b, b, made.ID); !errors.Is(err, ErrNotPrimary) {
		t.Errorf("B gave itself a policy: %v", err)
	}
	if err := st.Assign(a, b, "nope"); !errors.Is(err, ErrNotFound) {
		t.Errorf("a policy there is not: %v", err)
	}
	// The primary may put itself under one too.
	for _, who := range []string{a, b} {
		if err := st.Assign(a, who, made.ID); err != nil {
			t.Fatal(err)
		}
	}
	if err := st.AllowDirect(b, b, true); !errors.Is(err, ErrNotPrimary) {
		t.Errorf("B let itself go straight: %v", err)
	}
	if s, _ := st.Standing(b); s.Direct || s.Policy == nil || s.Policy.ID != made.ID {
		t.Errorf("B's standing: %+v", s)
	}
	if s, _ := st.Standing(a); !s.Direct {
		t.Error("the primary may not go straight")
	}
	if err := st.AllowDirect(a, b, true); err != nil {
		t.Fatal(err)
	}
	if s, _ := st.Standing(b); !s.Direct {
		t.Error("B was let go straight, and is not told so")
	}

	// It is all there when read again.
	again, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	if s, err := again.Standing(b); err != nil || s.Policy == nil || s.Policy.Name != "Kids" || !s.Direct || s.Primary.ID != a {
		t.Errorf("read again: %+v, %v", s, err)
	}

	made.Name = "Children"
	if _, err := st.PutPolicy(a, made); err != nil {
		t.Fatal(err)
	}
	if list, _ := st.Policies(a); len(list) != 1 || list[0].Name != "Children" {
		t.Errorf("policies = %+v", list)
	}
	if err := st.DeletePolicy(a, made.ID); err != nil {
		t.Fatal(err)
	}
	if s, _ := st.Standing(b); s.Policy != nil || s.Client.Policy != "" {
		t.Errorf("B is still under a policy that is gone: %+v", s)
	}
	if err := st.Remove(a, a); !errors.Is(err, ErrNotFound) {
		t.Errorf("the primary removed itself: %v", err)
	}
	if err := st.Remove(a, b); err != nil {
		t.Fatal(err)
	}
	if _, err := st.Standing(b); !errors.Is(err, ErrUnknown) {
		t.Errorf("a removed client still stands: %v", err)
	}
}

func TestScope(t *testing.T) {
	p := &Policy{Rules: []Rule{
		{Portal: "tv.example", Section: SectionLive, Categories: []Category{{ID: "3"}, {ID: "7"}}},
		{Portal: "tv.example", Section: "vod", Categories: []Category{}},
	}}
	live := p.Scope("tv.example", SectionLive)
	if !live.Narrowed || !live.Has("3") || !live.Has("7") || live.Has("4") || live.Has("*") {
		t.Errorf("live: %+v", live)
	}
	if got := live.IDs(); len(got) != 2 || got[0] != "3" || got[1] != "7" {
		t.Errorf("IDs = %v", got)
	}
	if vod := p.Scope("tv.example", "vod"); !vod.Narrowed || vod.Has("1") {
		t.Error("a rule with no categories lists something")
	}
	for _, open := range []Scope{p.Scope("tv.example", "series"), p.Scope("other.example", SectionLive), (*Policy)(nil).Scope("tv.example", SectionLive)} {
		if open.Narrowed || !open.Has("anything") || !open.Has("*") {
			t.Errorf("a section with no rule is narrowed: %+v", open)
		}
	}
}

func TestPortalKey(t *testing.T) {
	for in, want := range map[string]string{
		"http://TV.Example:8080/stalker_portal/c/": "tv.example:8080/stalker_portal",
		"tv.example:8080/stalker_portal":           "tv.example:8080/stalker_portal",
		"https://tv.example/c":                     "tv.example",
		"":                                         "",
		"ftp://tv.example":                         "",
	} {
		if got := PortalKey(in); got != want {
			t.Errorf("PortalKey(%q) = %q, want %q", in, got, want)
		}
	}
}
