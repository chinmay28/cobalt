package vps

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/cookiejar"
	"net/url"
	"sort"
	"strconv"
	"time"

	"github.com/chinmay28/cobalt/server/internal/profiles"
	"github.com/chinmay28/cobalt/server/internal/route"
)

// Snapshot is everything the VPS's Cobalt is given a copy of: the portals,
// and what the page remembers for each, by the portal's id. The share things
// are saved to is not among it: it is at home, and its password stays there.
type Snapshot struct {
	Profiles []profiles.Profile
	Kept     map[string]map[string]json.RawMessage
}

// hash changes when anything that is copied does.
func (s Snapshot) hash() string {
	list := append([]profiles.Profile{}, s.Profiles...)
	for i := range list {
		list[i].Endpoint = "" // found by each server for itself
	}
	data, _ := json.Marshal(Snapshot{list, s.Kept}) // maps are written in order
	sum := sha256.Sum256(data)
	return hex.EncodeToString(sum[:])
}

// mirrored is what the VPS holds of ours.
type mirrored struct {
	// IDs is a portal's id here to its id there.
	IDs map[string]string `json:"ids,omitempty"`
	// Kept is the names of the values copied for a portal, by its id here.
	Kept map[string][]string `json:"kept,omitempty"`
	// Hash is the Snapshot's that was copied last.
	Hash string    `json:"hash,omitempty"`
	At   time.Time `json:"at,omitzero"`
}

// far is the VPS's own Cobalt, spoken to as a page speaks to it.
type far struct {
	http *http.Client
	base string
}

// signIn opens a session with the Cobalt at the far end of d.
func signIn(ctx context.Context, d route.Dialer, port int, password string) (*far, error) {
	jar, _ := cookiejar.New(nil)
	// Straight to d, by no Router: 127.0.0.1 here means the VPS itself.
	t := &http.Transport{DialContext: d.DialContext, DisableKeepAlives: true}
	f := &far{
		http: &http.Client{Transport: t, Jar: jar, Timeout: 30 * time.Second},
		base: "http://127.0.0.1:" + strconv.Itoa(port),
	}
	return f, f.call(ctx, http.MethodPost, "/api/login", map[string]string{"password": password}, nil)
}

func (f *far) call(ctx context.Context, method, path string, body, into any) error {
	var in io.Reader
	if body != nil {
		data, err := json.Marshal(body)
		if err != nil {
			return err
		}
		in = bytes.NewReader(data)
	}
	req, err := http.NewRequestWithContext(ctx, method, f.base+path, in)
	if err != nil {
		return err
	}
	if in != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	res, err := f.http.Do(req)
	if err != nil {
		return err
	}
	defer res.Body.Close()
	if res.StatusCode >= 300 {
		var said struct{ Error string }
		json.NewDecoder(io.LimitReader(res.Body, 1<<16)).Decode(&said)
		return &farError{res.StatusCode, said.Error}
	}
	if into == nil {
		return nil
	}
	return json.NewDecoder(res.Body).Decode(into)
}

type farError struct {
	status int
	words  string
}

func (e *farError) Error() string {
	return fmt.Sprintf("the VPS's Cobalt answered %d: %s", e.status, e.words)
}

func draft(p profiles.Profile) profiles.Draft {
	return profiles.Draft{
		Name: p.Name, PortalURL: p.PortalURL, MAC: p.MAC, Model: p.Model,
		Serial: p.Serial, DeviceID: p.DeviceID, DeviceID2: p.DeviceID2, Signature: p.Signature,
	}
}

// copyTo makes the far Cobalt hold what s holds, and returns what it now has
// of ours. A portal that was there already, from the same address and MAC, is
// taken for ours. Portals there that never came from here are left alone.
//
// What it returns is right even when it fails part-way, so the next copy
// carries on and adds nothing twice.
func (f *far) copyTo(ctx context.Context, s Snapshot, was mirrored) (mirrored, error) {
	now := mirrored{IDs: map[string]string{}, Kept: map[string][]string{}}
	for k, v := range was.IDs {
		now.IDs[k] = v
	}
	for k, v := range was.Kept {
		now.Kept[k] = v
	}
	var list []profiles.Profile
	if err := f.call(ctx, http.MethodGet, "/api/profiles", nil, &list); err != nil {
		return now, err
	}
	there := map[string]profiles.Profile{}
	for _, p := range list {
		there[p.ID] = p
	}
	taken := map[string]bool{}
	for home, id := range now.IDs {
		if _, ok := there[id]; ok {
			taken[id] = true
		} else {
			delete(now.IDs, home)
			delete(now.Kept, home)
		}
	}
	here := map[string]bool{}
	for _, p := range s.Profiles {
		here[p.ID] = true
		id := now.IDs[p.ID]
		if id == "" {
			for _, q := range list {
				if !taken[q.ID] && q.PortalURL == p.PortalURL && q.MAC == p.MAC {
					id = q.ID
					break
				}
			}
		}
		if id == "" {
			var made profiles.Profile
			if err := f.call(ctx, http.MethodPost, "/api/profiles", draft(p), &made); err != nil {
				return now, err
			}
			id = made.ID
		} else if draft(there[id]) != draft(p) {
			if err := f.call(ctx, http.MethodPut, "/api/profiles/"+url.PathEscape(id), draft(p), nil); err != nil {
				return now, err
			}
		}
		taken[id] = true
		now.IDs[p.ID] = id
		if err := f.copyKept(ctx, id, s.Kept[p.ID], now.Kept[p.ID]); err != nil {
			return now, err
		}
		names := make([]string, 0, len(s.Kept[p.ID]))
		for name := range s.Kept[p.ID] {
			names = append(names, name)
		}
		sort.Strings(names)
		now.Kept[p.ID] = names
	}
	for home, id := range now.IDs {
		if here[home] {
			continue
		}
		if err := f.call(ctx, http.MethodDelete, "/api/profiles/"+url.PathEscape(id), nil, nil); err != nil {
			return now, err
		}
		delete(now.IDs, home)
		delete(now.Kept, home)
	}
	now.Hash, now.At = s.hash(), time.Now()
	return now, nil
}

func (f *far) copyKept(ctx context.Context, id string, values map[string]json.RawMessage, before []string) error {
	at := func(name string) string {
		return "/api/profiles/" + url.PathEscape(id) + "/kept/" + url.PathEscape(name)
	}
	for name, value := range values {
		if err := f.call(ctx, http.MethodPut, at(name), value, nil); err != nil {
			return err
		}
	}
	for _, name := range before {
		if _, still := values[name]; !still {
			if err := f.call(ctx, http.MethodDelete, at(name), nil, nil); err != nil {
				return err
			}
		}
	}
	return nil
}
