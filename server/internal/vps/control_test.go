package vps_test

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"path/filepath"
	"testing"
	"time"

	"github.com/chinmay28/cobalt/server/internal/audit"
	"github.com/chinmay28/cobalt/server/internal/control"
	"github.com/chinmay28/cobalt/server/internal/keep"
	"github.com/chinmay28/cobalt/server/internal/profiles"
	"github.com/chinmay28/cobalt/server/internal/vps"
)

// another is a second home that goes by r's VPS.
func (r *rig) another() *rig {
	r.t.Helper()
	o := &rig{t: r.t, dir: r.t.TempDir(), every: time.Hour, portal: r.portal, vps: r.vps, far: r.far, farAll: r.farAll, clients: r.clients}
	o.home, _ = profiles.Open(filepath.Join(o.dir, "profiles.json"))
	o.kept = &keep.Store{Dir: filepath.Join(o.dir, "kept")}
	if _, err := o.home.Create(profiles.Draft{Name: "Theirs", PortalURL: "http://" + host + "/stalker_portal/c/", MAC: "00:1A:79:AA:BB:CC"}); err != nil {
		r.t.Fatal(err)
	}
	o.open()
	o.aim()
	if p := o.setUp(); p.Phase != vps.Done {
		r.t.Fatalf("the second home's setup: %+v", p.Failure)
	}
	return o
}

// ask puts a request to the VPS's Cobalt as r's client, and wants status.
func (r *rig) ask(method, path string, body, into any, status int) {
	r.t.Helper()
	var data []byte
	if body != nil {
		data, _ = json.Marshal(body)
	}
	got, said, err := r.proxy.Ask(context.Background(), method, path, data)
	if err != nil || got != status {
		r.t.Fatalf("%s %s: %d %s %v, want %d", method, path, got, said, err, status)
	}
	if into != nil {
		if err := json.Unmarshal(said, into); err != nil {
			r.t.Fatal(err)
		}
	}
}

func (r *rig) refresh() vps.ControlState {
	r.t.Helper()
	if err := r.proxy.Refresh(context.Background()); err != nil {
		r.t.Fatal(err)
	}
	return r.proxy.Control()
}

func TestTwoClientsOfOneVPS(t *testing.T) {
	a := newRig(t, nil)
	a.aim()
	a.setUp()
	b := a.another()
	// Each asks how it stands as soon as it is set up.
	b.eventually("B hears how it stands", func() bool { return b.proxy.Control().Standing != nil })

	// Nobody is the primary yet, and both know how they stand.
	at := a.refresh()
	// While nobody is, each has the primary's rights, leaving the proxy among them.
	if at.Standing == nil || at.Standing.IsPrimary || !at.Standing.InCharge || !at.Standing.CanClaim || !at.MayLeave || at.Unsupported {
		t.Fatalf("A, before claiming: %+v", at)
	}
	if !b.proxy.InCharge() {
		t.Fatalf("B, before anyone claims: %+v", b.proxy.Control())
	}
	b.ask("GET", "clients", nil, nil, http.StatusOK)

	a.ask("POST", "primary", nil, nil, http.StatusOK)
	if !a.proxy.InCharge() || !a.proxy.Control().Standing.IsPrimary || !a.proxy.Control().MayLeave {
		t.Fatalf("A claimed, and does not know it: %+v", a.proxy.Control())
	}
	// A holds the part by watching, not by having taken it.
	if at := b.refresh(); !at.Standing.CanClaim {
		t.Fatalf("A has watched nothing, and B is told it cannot claim: %+v", at.Standing)
	}
	if err := a.clients.Accessed(a.proxy.Control().Standing.Client.ID, time.Now()); err != nil {
		t.Fatal(err)
	}
	b.ask("POST", "primary", nil, nil, http.StatusConflict)
	if at := b.refresh(); at.Standing.IsPrimary || at.Standing.CanClaim || at.Standing.Primary == nil || at.MayLeave {
		t.Fatalf("B, with A the primary: %+v", at.Standing)
	}
	if err := b.proxy.SetOn(false); !errors.Is(err, vps.ErrNotAllowed) {
		t.Fatalf("a client that is not the primary switched the proxy off: %v", err)
	}
	if err := b.proxy.Forget(); !errors.Is(err, vps.ErrNotAllowed) {
		t.Fatalf("a client that is not the primary forgot the VPS: %v", err)
	}

	// A writes a policy and puts B under it.
	var kids control.Policy
	key := control.PortalKey("http://" + host + "/stalker_portal/c/")
	a.ask("POST", "policies", control.Policy{Name: "Kids", Rules: []control.Rule{
		{Portal: key, Section: control.SectionLive, Categories: []control.Category{{ID: "4", Title: "Kids"}}},
	}}, &kids, http.StatusOK)
	a.ask("PUT", "clients/"+b.proxy.Control().Standing.Client.ID, map[string]string{"policy": kids.ID}, nil, http.StatusNoContent)
	if b.proxy.Policy() != nil {
		t.Fatal("B knows of its policy before it has asked")
	}
	b.refresh()
	if p := b.proxy.Policy(); p == nil || !p.Scope(key, control.SectionLive).Narrowed || p.Scope(key, control.SectionLive).Has("1") {
		t.Fatalf("B's policy: %+v", p)
	}
	if a.refresh(); a.proxy.Policy() != nil {
		t.Error("A is under B's policy")
	}

	// B may not go straight until A says so.
	if err := b.proxy.SetOn(false); !errors.Is(err, vps.ErrNotAllowed) {
		t.Fatalf("B switched the proxy off: %v", err)
	}
	if err := b.fetch(); err != nil || b.router.Stats().Direct != 0 {
		t.Fatalf("after B was refused: %v %+v", err, b.router.Stats())
	}

	// What B plays, A reads.
	b.proxy.Report(audit.Entry{Kind: "channel", Title: "Cartoon Coast", Portal: "Theirs"})
	b.proxy.Report(audit.Entry{Kind: "film", Title: "Northbound"})
	var got struct {
		Entries []audit.Entry
		Next    int64
	}
	a.eventually("what B played reaches the VPS", func() bool {
		a.ask("GET", "audit?limit=10", nil, &got, http.StatusOK)
		return len(got.Entries) == 2
	})
	if got.Entries[0].Title != "Northbound" || got.Entries[1].Title != "Cartoon Coast" || got.Entries[0].ClientName == "" || got.Next != 0 {
		t.Errorf("what was played: %+v", got.Entries)
	}
	b.ask("GET", "audit", nil, nil, http.StatusForbidden)

	// The policy holds when B starts again with the VPS out of reach.
	b.proxy.Close()
	a.vps.Stop()
	b.every = 50 * time.Millisecond
	b.open()
	if p := b.proxy.Policy(); p == nil || p.Name != "Kids" {
		t.Fatalf("after starting again: %+v", p)
	}
	if err := b.proxy.SetOn(false); !errors.Is(err, vps.ErrNotAllowed) {
		t.Fatalf("B switched the proxy off while the VPS was away: %v", err)
	}
	if _, _, err := b.proxy.Ask(context.Background(), "GET", "standing", nil); !errors.Is(err, vps.ErrUnreachable) {
		t.Errorf("asking a VPS that is away: %v", err)
	}
	// What is played meanwhile waits.
	b.proxy.Report(audit.Entry{Kind: "film", Title: "Salt and Iron", At: time.Now().Add(-time.Minute)})
	if err := a.vps.Again(); err != nil {
		t.Fatal(err)
	}
	a.eventually("A's tunnel is back", func() bool { return a.proxy.Status().Tunnel.Up })
	a.eventually("what B played while away reaches the VPS", func() bool {
		// A tunnel that is only just back may yet refuse a connection.
		status, said, err := a.proxy.Ask(context.Background(), "GET", "audit?limit=10", nil)
		if err != nil || status != http.StatusOK || json.Unmarshal(said, &got) != nil {
			return false
		}
		return len(got.Entries) == 3 && got.Entries[0].Title == "Salt and Iron"
	})

	// A lets B go straight.
	a.ask("PUT", "clients/"+b.proxy.Control().Standing.Client.ID, map[string]bool{"direct": true}, nil, http.StatusNoContent)
	b.eventually("B's tunnel is back", func() bool { return b.proxy.Status().Tunnel.Up })
	if at := b.refresh(); !at.MayLeave || at.Standing.Policy == nil {
		t.Fatalf("B, let go straight: %+v", at)
	}
	if err := b.proxy.SetOn(false); err != nil {
		t.Fatal(err)
	}
	// Off, B is still under its policy, and tells of nothing.
	if b.proxy.Policy() == nil {
		t.Error("switching the proxy off lifted B's policy")
	}
}

func TestAVPSFromBeforeThereWereClients(t *testing.T) {
	r := newRigLike(t, &rig{old: true}, nil)
	r.aim()
	r.setUp()
	status, _, err := r.proxy.Ask(context.Background(), "GET", "standing", nil)
	if err != nil || status != http.StatusNotFound {
		t.Fatalf("asking an old Cobalt: %d %v", status, err)
	}
	at := r.proxy.Control()
	if !at.Unsupported || at.Standing != nil || !at.MayLeave {
		t.Fatalf("%+v", at)
	}
	r.proxy.Report(audit.Entry{Kind: "film", Title: "Northbound"})
	if err := r.proxy.SetOn(false); err != nil {
		t.Fatalf("with nobody to say who is the primary, the proxy cannot be switched off: %v", err)
	}
}
