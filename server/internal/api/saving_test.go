package api

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/http/cookiejar"
	"net/http/httptest"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/chinmay28/cobalt/server/internal/davfake"
	"github.com/chinmay28/cobalt/server/internal/fakeportal"
	"github.com/chinmay28/cobalt/server/internal/hub"
	"github.com/chinmay28/cobalt/server/internal/profiles"
	"github.com/chinmay28/cobalt/server/internal/relay"
	"github.com/chinmay28/cobalt/server/internal/save"
	"github.com/chinmay28/cobalt/server/internal/stalker"
	"github.com/chinmay28/cobalt/server/internal/transfers"
	"github.com/chinmay28/cobalt/server/internal/webdav"
)

// filmBytes is how long the pretend portal's film is: every film and every
// episode is the same clip.
const filmBytes = 392427

// savingRig is the server with saving hooked up the way api.go hooks it up,
// in front of a pretend portal and a pretend SAND, as a browser sees it.
type savingRig struct {
	t      *testing.T
	dir    string
	portal *fakeportal.Portal
	// demo is the pretend portal's address, as typed into a profile.
	demo   string
	store  *profiles.Store
	hub    *hub.Hub
	server *Server
	inner  http.Handler
	saving *Saving
	// fake is the pretend SAND, and sand its address as typed into Settings.
	fake *davfake.Share
	sand string

	url     string
	current atomic.Value // http.Handler
	client  *http.Client

	mu   sync.Mutex
	said []string
	sent []string
}

func newSavingRig(t *testing.T, change ...func(*Server)) *savingRig {
	t.Helper()
	r := &savingRig{t: t, dir: t.TempDir(), portal: fakeportal.New(), fake: davfake.New(davfake.Options{})}
	// A channel is sent far faster than it plays: these tests count bytes.
	r.portal.Pace = 400
	upstream := httptest.NewServer(r.portal)
	t.Cleanup(upstream.Close)
	r.demo = upstream.URL + "/stalker_portal/c/"
	share := httptest.NewServer(r.fake)
	t.Cleanup(share.Close)
	r.sand = davfake.URL(share.URL, "")

	var err error
	if r.store, err = profiles.Open(filepath.Join(r.dir, "profiles.json")); err != nil {
		t.Fatal(err)
	}
	r.hub = &hub.Hub{Store: r.store, HTTP: stalker.NewTransport(nil), Timezone: "Europe/London"}
	r.server = &Server{Store: r.store, Hub: r.hub, Relay: &relay.Relay{Prefix: "/stream"}, Version: "v-test"}
	for _, c := range change {
		c(r.server)
	}
	r.inner = r.server.Handler()
	r.start()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, req *http.Request) {
		r.current.Load().(http.Handler).ServeHTTP(w, req)
	}))
	r.url = srv.URL
	jar, _ := cookiejar.New(nil)
	r.client = &http.Client{Jar: jar}
	t.Cleanup(func() {
		srv.Close()
		r.saving.Close()
		for _, p := range r.store.List() {
			r.hub.Forget(p.ID)
		}
		r.nothingGivenAway()
	})
	return r
}

// start starts saving over the rig's data directory, and puts its endpoints
// in front of the rest of the API, each behind the server's login.
func (r *savingRig) start() {
	r.saving = NewSaving(r.dir, r.hub, nil, func(line string) {
		r.mu.Lock()
		r.said = append(r.said, line)
		r.mu.Unlock()
	})
	mux := http.NewServeMux()
	r.saving.Routes(mux, func(h http.HandlerFunc) http.HandlerFunc { return r.server.requireLogin(h).ServeHTTP })
	mux.Handle("/", r.inner)
	r.current.Store(http.Handler(mux))
}

// restart is the server stopped and started again over what it kept.
func (r *savingRig) restart() {
	r.t.Helper()
	r.saving.Close()
	r.start()
}

// nothingGivenAway fails the test if the share's password, or a link's
// token, was logged or sent to the page at any time.
func (r *savingRig) nothingGivenAway() {
	r.t.Helper()
	r.mu.Lock()
	defer r.mu.Unlock()
	for what, lines := range map[string][]string{"logged": r.said, "sent to the page": r.sent} {
		for _, line := range lines {
			for _, secret := range []string{davfake.DefaultPassword, "sesame", "play_token", "hunter2"} {
				if strings.Contains(line, secret) {
					r.t.Errorf("%s with %q in it: %s", what, secret, line)
				}
			}
		}
	}
}

// do makes a request, decodes a JSON answer into out if given, and gives
// the status and the answer as it came.
func (r *savingRig) do(method, path string, body any, out any) (int, string) {
	r.t.Helper()
	var reader io.Reader
	if body != nil {
		data, ok := body.([]byte)
		if !ok {
			data, _ = json.Marshal(body)
		}
		reader = bytes.NewReader(data)
	}
	req, err := http.NewRequest(method, r.url+path, reader)
	if err != nil {
		r.t.Fatal(err)
	}
	res, err := r.client.Do(req)
	if err != nil {
		r.t.Fatalf("%s %s: %v", method, path, err)
	}
	defer res.Body.Close()
	data, _ := io.ReadAll(res.Body)
	r.mu.Lock()
	r.sent = append(r.sent, fmt.Sprintf("%s %s: %s", method, path, data))
	r.mu.Unlock()
	if out != nil {
		if err := json.Unmarshal(data, out); err != nil {
			r.t.Fatalf("%s %s answered %d with what is not JSON: %s", method, path, res.StatusCode, data)
		}
	}
	return res.StatusCode, string(data)
}

// want makes a request that should be answered with status, and decodes the
// answer.
func (r *savingRig) want(status int, method, path string, body any, out any) string {
	r.t.Helper()
	got, text := r.do(method, path, body, out)
	if got != status {
		r.t.Fatalf("%s %s answered %d, want %d: %s", method, path, got, status, text)
	}
	return text
}

// refused makes a request that should fail with status and code.
func (r *savingRig) refused(status int, code, method, path string, body any) failure {
	r.t.Helper()
	var f failure
	got, text := r.do(method, path, body, &f)
	if got != status || f.Code != code {
		r.t.Errorf("%s %s answered %d %s, want %d %s: %s", method, path, got, f.Code, status, code, text)
	}
	if f.Error == "" {
		r.t.Errorf("%s %s failed without a word", method, path)
	}
	return f
}

func (r *savingRig) profile(mac string) string {
	r.t.Helper()
	var p profiles.Profile
	r.want(http.StatusCreated, "POST", "/api/profiles", profiles.Draft{Name: "Home", PortalURL: r.demo, MAC: mac}, &p)
	return p.ID
}

// sandSeen is the share as GET /api/sand tells of it.
type sandSeen struct {
	Kind        string
	Path        string
	Whole       bool
	Configured  bool
	URL         string
	User        string
	Folder      string
	HasPassword bool
	// Password is never sent; it is here to see that it is not.
	Password *string
}

// setShare sets the pretend SAND up as the share, with folder in it.
func (r *savingRig) setShare(folder string) {
	r.t.Helper()
	var got sandSeen
	r.want(http.StatusOK, "PUT", "/api/sand", map[string]string{"url": r.sand, "user": "", "password": davfake.DefaultPassword, "folder": folder}, &got)
	if !got.Configured || got.URL != r.sand || got.Folder != folder || !got.HasPassword {
		r.t.Fatalf("the share was set as %+v", got)
	}
}

// jobSeen is a job as the page is sent it.
type jobSeen struct {
	ID, Profile, Kind, State, Title, Folder, Path string
	Bytes, Total, Rate                            int64
	Error                                         string
	Retryable                                     bool
	EndsAt, CreatedAt, FinishedAt                 string
}

type transfersSeen struct {
	Jobs  []jobSeen
	Share *struct {
		Configured bool
		URL        string
		Folder     string
	}
}

func (r *savingRig) transfers() transfersSeen {
	r.t.Helper()
	var got transfersSeen
	r.want(http.StatusOK, "GET", "/api/transfers", nil, &got)
	return got
}

func (r *savingRig) job(id string) (jobSeen, bool) {
	r.t.Helper()
	for _, job := range r.transfers().Jobs {
		if job.ID == id {
			return job, true
		}
	}
	return jobSeen{}, false
}

// eventually waits for ok to say so.
func (r *savingRig) eventually(what string, ok func() bool) {
	r.t.Helper()
	deadline := time.Now().Add(30 * time.Second)
	for !ok() {
		if time.Now().After(deadline) {
			r.t.Fatalf("it never came about that %s", what)
		}
		time.Sleep(15 * time.Millisecond)
	}
}

// await waits for the job to reach state, and gives it as it was then.
func (r *savingRig) await(id, state string) jobSeen {
	r.t.Helper()
	var job jobSeen
	deadline := time.Now().Add(30 * time.Second)
	for {
		job, _ = r.job(id)
		if job.State == state {
			return job
		}
		if time.Now().After(deadline) {
			r.t.Fatalf("job %s never was %s: it is %q (%s)", id, state, job.State, job.Error)
		}
		time.Sleep(15 * time.Millisecond)
	}
}

// items is a list of the library as the page is given it: each item just as
// the page would send it back.
func (r *savingRig) items(profile string, query map[string]string) []json.RawMessage {
	r.t.Helper()
	var page struct{ Items []json.RawMessage }
	r.want(http.StatusOK, "POST", "/api/profiles/"+profile+"/library/items", map[string]any{"query": query, "page": 1}, &page)
	return page.Items
}

// named is the item of a list with a name.
func (r *savingRig) named(list []json.RawMessage, name string) json.RawMessage {
	r.t.Helper()
	for _, raw := range list {
		var it struct{ Name string }
		json.Unmarshal(raw, &it)
		if it.Name == name {
			return raw
		}
	}
	r.t.Fatalf("no %q in the list", name)
	return nil
}

type planSeen struct {
	Title string
	Files []struct {
		Title, Path string
		Bytes       int64
		Sized       bool
	}
	Bytes                         int64
	Sized, Unknown                int
	Listing, Measuring, Truncated bool
	Error, Folder                 string
}

// plan starts a plan and waits until it has found and sized everything.
func (r *savingRig) plan(profile string, what map[string]any) (string, planSeen) {
	r.t.Helper()
	var started struct{ ID string }
	r.want(http.StatusCreated, "POST", "/api/profiles/"+profile+"/plans", what, &started)
	if started.ID == "" {
		r.t.Fatal("a plan with no id")
	}
	var got planSeen
	r.eventually("the plan was worked out", func() bool {
		got = planSeen{}
		r.want(http.StatusOK, "GET", "/api/plans/"+started.ID, nil, &got)
		return !got.Listing && !got.Measuring
	})
	return started.ID, got
}

// theFilm is the pretend portal's film, as its stream server sends it to a
// box.
func (r *savingRig) theFilm() []byte {
	r.t.Helper()
	req, _ := http.NewRequest("GET", strings.TrimSuffix(r.demo, "/stalker_portal/c/")+"/vod/film11.mp4", nil)
	req.Header.Set("User-Agent", stalker.UserAgent)
	req.Header.Set("Cookie", "mac=00%3A1A%3A79%3A00%3A00%3A01")
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		r.t.Fatal(err)
	}
	defer res.Body.Close()
	data, _ := io.ReadAll(res.Body)
	if res.StatusCode != http.StatusOK || len(data) != filmBytes {
		r.t.Fatalf("the portal's film: status %d, %d bytes", res.StatusCode, len(data))
	}
	return data
}

// --- the share ---

func TestThereIsNowhereToSaveUntilAShareIsSet(t *testing.T) {
	r := newSavingRig(t)
	id := r.profile("00:1A:79:00:00:01")

	var sand sandSeen
	text := r.want(http.StatusOK, "GET", "/api/sand", nil, &sand)
	if sand.Configured || sand.URL != "" || sand.HasPassword {
		t.Errorf("the share before one is set: %s", text)
	}
	// The page reads these without looking: they are there, and empty.
	if !strings.Contains(text, `"url":""`) || !strings.Contains(text, `"configured":false`) {
		t.Errorf("the share before one is set: %s", text)
	}

	text = r.want(http.StatusOK, "GET", "/api/transfers", nil, nil)
	if strings.Join(strings.Fields(text), "") != `{"jobs":[],"share":null}` {
		t.Errorf("transfers before a share is set: %s", text)
	}

	r.refused(http.StatusConflict, "SAND_NOT_SET", "POST", "/api/profiles/"+id+"/record", map[string]any{"channel": "201", "minutes": 30})
	film := r.named(r.items(id, map[string]string{"section": "vod"}), "Northbound")
	r.refused(http.StatusConflict, "SAND_NOT_SET", "POST", "/api/profiles/"+id+"/plans", map[string]any{"item": film})
	if jobs := r.transfers().Jobs; len(jobs) != 0 {
		t.Errorf("queued with nowhere to save to: %+v", jobs)
	}

	// A plan made while there was a share is not queued once there is none.
	r.setShare("")
	plan, _ := r.plan(id, map[string]any{"item": film})
	r.want(http.StatusNoContent, "DELETE", "/api/sand", nil, nil)
	r.refused(http.StatusConflict, "SAND_NOT_SET", "POST", "/api/plans/"+plan+"/queue", map[string]any{})
	if jobs := r.transfers().Jobs; len(jobs) != 0 {
		t.Errorf("queued with nowhere to save to: %+v", jobs)
	}
}

func TestAShareIsTriedOutAndKept(t *testing.T) {
	r := newSavingRig(t)
	var got sandSeen
	// As a person types it: no scheme's case, a folder with slashes about it.
	typed := strings.Replace(r.sand, "http://", "HTTP://", 1)
	text := r.want(http.StatusOK, "PUT", "/api/sand", map[string]string{"url": typed, "user": "pi", "password": davfake.DefaultPassword, "folder": "/Cobalt/Films/"}, &got)
	want := sandSeen{Configured: true, Kind: "share", URL: r.sand, User: "pi", Folder: "Cobalt/Films", HasPassword: true}
	if !reflect.DeepEqual(got, want) {
		t.Errorf("answered %s, want %+v", text, want)
	}
	if strings.Contains(text, "assword\":\"") {
		t.Errorf("the answer has a password in it: %s", text)
	}

	// The share was asked what it is, its folder made, and a file written
	// to it and taken away again.
	if !r.fake.HasFolder("Cobalt/Films") {
		t.Error("the folder was not made")
	}
	if left := r.fake.Stored(); len(left) != 0 {
		t.Errorf("left on the share: %q", left)
	}
	var methods []string
	for _, seen := range r.fake.Requests() {
		methods = append(methods, seen.Method)
	}
	if all := strings.Join(methods, " "); !strings.HasPrefix(all, "OPTIONS MKCOL") || !strings.HasSuffix(all, "PUT DELETE") {
		t.Errorf("the share was asked: %s", all)
	}

	// Kept: asked again, it is the same, and in a file only its owner reads.
	var again sandSeen
	r.want(http.StatusOK, "GET", "/api/sand", nil, &again)
	if !reflect.DeepEqual(again, want) {
		t.Errorf("asked again: %+v", again)
	}
	path := filepath.Join(r.dir, "sand.json")
	info, err := os.Stat(path)
	if err != nil {
		t.Fatal(err)
	}
	if info.Mode().Perm() != 0o600 {
		t.Errorf("the settings' mode is %o, want 600", info.Mode().Perm())
	}
	if data, _ := os.ReadFile(path); !strings.Contains(string(data), davfake.DefaultPassword) {
		t.Errorf("the password is not kept: %s", data)
	}
	if list := r.transfers(); list.Share == nil || !list.Share.Configured || list.Share.URL != r.sand || list.Share.Folder != "Cobalt/Films" {
		t.Errorf("the share, as the list of transfers has it: %+v", list.Share)
	}

	// No password typed keeps the one that is kept.
	r.want(http.StatusOK, "PUT", "/api/sand", map[string]string{"url": r.sand, "user": "", "password": "", "folder": "Elsewhere"}, &got)
	if !got.Configured || got.Folder != "Elsewhere" || got.User != "" || !got.HasPassword {
		t.Errorf("changed without a password: %+v", got)
	}
	if !r.fake.HasFolder("Elsewhere") {
		t.Error("the new folder was not made")
	}

	// And a restart keeps it all.
	r.restart()
	r.want(http.StatusOK, "GET", "/api/sand", nil, &again)
	if !again.Configured || again.URL != r.sand || again.Folder != "Elsewhere" || !again.HasPassword {
		t.Errorf("after a restart: %+v", again)
	}
}

func TestAPasswordWrittenIntoTheAddressIsTakenOutOfIt(t *testing.T) {
	r := newSavingRig(t)
	typed := strings.Replace(r.sand, "http://", "http://pi:"+strings.ReplaceAll(davfake.DefaultPassword, " ", "%20")+"@", 1)
	var got sandSeen
	text := r.want(http.StatusOK, "PUT", "/api/sand", map[string]string{"url": typed + "?x=1"}, &got)
	if got.URL != r.sand || got.User != "pi" || !got.HasPassword {
		t.Errorf("answered %s", text)
	}
	if strings.Contains(text, "@") {
		t.Errorf("the address still has who and what in it: %s", text)
	}
}

func TestAKeptPasswordIsNotSentToAnotherServer(t *testing.T) {
	r := newSavingRig(t)
	r.setShare("Cobalt")
	// Another share, which the same password would open.
	other := davfake.New(davfake.Options{})
	srv := httptest.NewServer(other)
	defer srv.Close()

	r.refused(http.StatusBadGateway, "SAND_AUTH", "PUT", "/api/sand", map[string]string{"url": davfake.URL(srv.URL, ""), "password": ""})
	if len(other.Requests()) == 0 {
		t.Error("the other share was not asked")
	}
	if other.HasFolder("Cobalt") || len(other.Stored()) != 0 {
		t.Error("the other share was let into with the password kept for the first")
	}
	// What was kept is still kept.
	var got sandSeen
	r.want(http.StatusOK, "GET", "/api/sand", nil, &got)
	if got.URL != r.sand || got.Folder != "Cobalt" {
		t.Errorf("after a share that would not do: %+v", got)
	}
}

func TestAShareThatWillNotDoIsNotKept(t *testing.T) {
	r := newSavingRig(t)
	good := map[string]string{"url": r.sand, "password": davfake.DefaultPassword, "folder": "Cobalt"}
	with := func(change map[string]string) map[string]string {
		out := map[string]string{}
		for k, v := range good {
			out[k] = v
		}
		for k, v := range change {
			out[k] = v
		}
		return out
	}
	unset := func(what string) {
		t.Helper()
		var got sandSeen
		r.want(http.StatusOK, "GET", "/api/sand", nil, &got)
		if got.Configured || got.URL != "" {
			t.Errorf("%s: kept all the same, as %+v", what, got)
		}
	}

	// What was typed is not something to try.
	for what, body := range map[string]any{
		"no address":            with(map[string]string{"url": ""}),
		"not an address":        with(map[string]string{"url": "ftp://sand/dav/"}),
		"a folder out of it":    with(map[string]string{"folder": "../../etc"}),
		"a user name with a :":  with(map[string]string{"user": "a:b"}),
		"not JSON":              []byte("{"),
		"not what is asked for": []byte(`{"url": 7}`),
	} {
		f := r.refused(http.StatusBadRequest, "BAD_REQUEST", "PUT", "/api/sand", body)
		if _, raw := body.([]byte); !raw && len(f.Fields) != 1 {
			t.Errorf("%s: the field at fault is not named: %+v", what, f)
		}
		unset(what)
	}
	if n := len(r.fake.Requests()); n != 0 {
		t.Errorf("the share was asked %d times about what could not be tried", n)
	}

	// The share says no, each in its own way.
	f := r.refused(http.StatusBadGateway, "SAND_AUTH", "PUT", "/api/sand", with(map[string]string{"password": "hunter2"}))
	if strings.Contains(f.Error+f.Detail, "hunter2") {
		t.Errorf("the failure repeats the password: %+v", f)
	}
	unset("a wrong password")

	r.refused(http.StatusBadGateway, "SAND_UNREACHABLE", "PUT", "/api/sand", with(map[string]string{"url": "http://127.0.0.1:1/dav/"}))
	unset("nothing at the address")

	r.fake.SetDAV(false)
	r.refused(http.StatusBadGateway, "SAND_NOT_DAV", "PUT", "/api/sand", good)
	r.fake.SetDAV(true)
	unset("not a share")

	// The server's own page is no share either.
	r.refused(http.StatusBadGateway, "SAND_NOT_DAV", "PUT", "/api/sand", with(map[string]string{"url": r.url + "/"}))

	r.fake.AnswerAll(http.StatusForbidden)
	f = r.refused(http.StatusBadGateway, "SAND_FORBIDDEN", "PUT", "/api/sand", good)
	if f.Status != http.StatusForbidden {
		t.Errorf("a share that forbids: %+v", f)
	}
	r.fake.AnswerAll(http.StatusInsufficientStorage)
	r.refused(http.StatusBadGateway, "SAND_FULL", "PUT", "/api/sand", good)
	r.fake.AnswerAll(http.StatusTeapot)
	f = r.refused(http.StatusBadGateway, "SAND_FAILED", "PUT", "/api/sand", good)
	if f.Status != http.StatusTeapot || f.Detail == "" {
		t.Errorf("a share that says something else: %+v", f)
	}
	r.fake.AnswerAll(0)
	unset("a share that refuses")

	// And when it will do, it is kept.
	r.want(http.StatusOK, "PUT", "/api/sand", good, nil)
	// One that will not do after that does not take its place.
	r.refused(http.StatusBadGateway, "SAND_AUTH", "PUT", "/api/sand", with(map[string]string{"password": "hunter2", "folder": "Other"}))
	var got sandSeen
	r.want(http.StatusOK, "GET", "/api/sand", nil, &got)
	if !got.Configured || got.Folder != "Cobalt" {
		t.Errorf("after a share that would not do: %+v", got)
	}
}

func TestAShareWithNoRoomIsSaidToBeFull(t *testing.T) {
	r := newSavingRig(t)
	full := davfake.New(davfake.Options{Capacity: 8})
	srv := httptest.NewServer(full)
	defer srv.Close()
	r.refused(http.StatusBadGateway, "SAND_FULL", "PUT", "/api/sand", map[string]string{"url": davfake.URL(srv.URL, ""), "password": davfake.DefaultPassword})
	if left := full.Stored(); len(left) != 0 {
		t.Errorf("left on the share: %q", left)
	}
}

func TestAShareIsForgotten(t *testing.T) {
	r := newSavingRig(t)
	r.setShare("Cobalt")
	r.want(http.StatusNoContent, "DELETE", "/api/sand", nil, nil)
	var got sandSeen
	r.want(http.StatusOK, "GET", "/api/sand", nil, &got)
	if got.Configured || got.URL != "" || got.HasPassword {
		t.Errorf("forgotten, and still %+v", got)
	}
	if _, err := os.Stat(filepath.Join(r.dir, "sand.json")); !os.IsNotExist(err) {
		t.Errorf("the settings are still on disk: %v", err)
	}
	if r.transfers().Share != nil {
		t.Error("the list of transfers still has a share")
	}
	// Twice is once; and a restart does not bring it back.
	r.want(http.StatusNoContent, "DELETE", "/api/sand", nil, nil)
	r.restart()
	r.want(http.StatusOK, "GET", "/api/sand", nil, &got)
	if got.Configured {
		t.Errorf("back after a restart: %+v", got)
	}
}

func TestShareFailuresAreToldInThePagesWords(t *testing.T) {
	const address = "http://sand.local/dav/"
	for _, c := range []struct {
		err    error
		code   string
		status int
	}{
		{&webdav.Error{Kind: webdav.Unreachable, Err: errors.New("dial tcp: refused")}, "SAND_UNREACHABLE", 0},
		{&webdav.Error{Kind: webdav.WrongPassword}, "SAND_AUTH", 0},
		{&webdav.Error{Kind: webdav.NotWebDAV}, "SAND_NOT_DAV", 0},
		{&webdav.Error{Kind: webdav.NoFolder}, "SAND_FORBIDDEN", 0},
		{&webdav.Error{Kind: webdav.Refused, Code: 403, Message: "read only"}, "SAND_FORBIDDEN", 403},
		{&webdav.Error{Kind: webdav.Refused, Code: 507, Message: "full"}, "SAND_FULL", 507},
		{&webdav.Error{Kind: webdav.Refused, Code: 500, Message: "oops"}, "SAND_FAILED", 500},
		{&webdav.Error{Kind: webdav.NoParts}, "SAND_FAILED", 0},
		{&webdav.Error{Kind: webdav.Locked}, "SAND_FAILED", 0},
		{&webdav.Error{Kind: webdav.TooLarge}, "SAND_FAILED", 0},
		{&webdav.Error{Kind: webdav.Busy}, "SAND_FAILED", 0},
		{&webdav.Error{Kind: webdav.StoreFailed, Message: "disk error"}, "SAND_FAILED", 0},
		{fmt.Errorf("trying: %w", context.DeadlineExceeded), "SAND_UNREACHABLE", 0},
		{errors.New("something else"), "SAND_FAILED", 0},
	} {
		status, f := sandFailure(c.err, address)
		if status != http.StatusBadGateway || f.Code != c.code || f.Status != c.status {
			t.Errorf("%v: %d %+v, want 502 %s (status %d)", c.err, status, f, c.code, c.status)
		}
		if f.Error == "" || strings.HasSuffix(f.Error, ".") {
			t.Errorf("%v: the words are %q", c.err, f.Error)
		}
		// The page shows what the share said where it has no words of its own.
		if c.code == "SAND_FAILED" && f.Detail == "" {
			t.Errorf("%v: nothing for the page to show", c.err)
		}
	}
}

// --- films ---

func TestAFilmIsPlannedSizedAndSaved(t *testing.T) {
	r := newSavingRig(t)
	id := r.profile("00:1A:79:00:00:01")
	r.setShare("Cobalt")
	film := r.named(r.items(id, map[string]string{"section": "vod"}), "The Long Harbour")

	// As the page asks: the item as it was given it, found under the
	// section's own title.
	plan, got := r.plan(id, map[string]any{"item": film, "under": []string{"Video club"}})
	if got.Title != "The Long Harbour" || len(got.Files) != 1 || got.Error != "" || got.Truncated {
		t.Fatalf("plan %+v", got)
	}
	file := got.Files[0]
	if file.Title != "The Long Harbour" || file.Path != "Video club/The Long Harbour (2019).mp4" || file.Bytes != filmBytes || !file.Sized {
		t.Errorf("file %+v", file)
	}
	if got.Bytes != filmBytes || got.Sized != 1 || got.Unknown != 0 || got.Folder != "Cobalt/Video club" {
		t.Errorf("plan %+v", got)
	}
	if n := len(r.fake.Stored()); n != 0 {
		t.Errorf("%d files on the share before anything was queued", n)
	}

	var queued struct{ Queued int }
	r.want(http.StatusOK, "POST", "/api/plans/"+plan+"/queue", map[string]any{}, &queued)
	if queued.Queued != 1 {
		t.Errorf("queued %d, want 1", queued.Queued)
	}
	// The plan is done with.
	r.refused(http.StatusNotFound, "NO_SUCH_PLAN", "GET", "/api/plans/"+plan, nil)
	r.refused(http.StatusNotFound, "NO_SUCH_PLAN", "POST", "/api/plans/"+plan+"/queue", map[string]any{})

	list := r.transfers()
	if len(list.Jobs) != 1 {
		t.Fatalf("%d jobs, want 1", len(list.Jobs))
	}
	job := r.await(list.Jobs[0].ID, "done")
	if job.Kind != "file" || job.Profile != id || job.Title != "The Long Harbour" || job.Folder != "Video club" ||
		job.Path != "Video club/The Long Harbour (2019).mp4" || job.Bytes != filmBytes || job.Total != filmBytes ||
		job.Rate != 0 || job.Error != "" || job.EndsAt != "" {
		t.Errorf("job %+v", job)
	}
	for what, stamp := range map[string]string{"createdAt": job.CreatedAt, "finishedAt": job.FinishedAt} {
		at, err := time.Parse(time.RFC3339, stamp)
		if err != nil || time.Since(at) > time.Minute || time.Since(at) < -time.Minute {
			t.Errorf("%s is %q", what, stamp)
		}
	}

	stored, ok := r.fake.File("Cobalt/Video club/The Long Harbour (2019).mp4")
	if !ok || !bytes.Equal(stored, r.theFilm()) {
		t.Errorf("on the share: %d bytes (there: %v), want the film's %d", len(stored), ok, filmBytes)
	}
	if all := r.fake.Stored(); len(all) != 1 {
		t.Errorf("on the share: %q", all)
	}

	// What the page is sent says how the job is doing, and nothing of what
	// the portal is asked for it.
	_, text := r.do("GET", "/api/transfers", nil, nil)
	for _, key := range []string{"origin", "cmd", "cursor", "film11"} {
		if strings.Contains(text, key) {
			t.Errorf("the list of transfers holds %q: %s", key, text)
		}
	}

	// Saved again, it is there already: done, with nothing sent.
	parts := len(r.fake.PartSizes("Cobalt/Video club/The Long Harbour (2019).mp4"))
	if parts == 0 {
		t.Fatal("no part of the film was seen on its way to the share")
	}
	plan, _ = r.plan(id, map[string]any{"item": film, "under": []string{"Video club"}})
	r.want(http.StatusOK, "POST", "/api/plans/"+plan+"/queue", map[string]any{}, &queued)
	list = r.transfers()
	if queued.Queued != 1 || len(list.Jobs) != 2 {
		t.Fatalf("queued %d, %d jobs", queued.Queued, len(list.Jobs))
	}
	r.await(list.Jobs[1].ID, "done")
	if again := len(r.fake.PartSizes("Cobalt/Video club/The Long Harbour (2019).mp4")); again != parts {
		t.Errorf("%d parts sent for a film already there", again-parts)
	}
}

func TestAWholeSeriesIsSavedUnderItsFoldersOneFileAtATime(t *testing.T) {
	r := newSavingRig(t)
	id := r.profile("00:1A:79:00:00:01")
	r.setShare("")
	series := r.named(r.items(id, map[string]string{"section": "vod"}), "Harbour Lights")

	plan, got := r.plan(id, map[string]any{"item": series, "under": []string{"Video club"}})
	if got.Title != "Harbour Lights" || len(got.Files) != 8 || got.Sized != 8 || got.Unknown != 0 || got.Bytes != 8*filmBytes {
		t.Fatalf("plan %+v", got)
	}
	if got.Files[0].Path != "Video club/Harbour Lights/Season 1/Episode 1.mp4" || got.Files[7].Path != "Video club/Harbour Lights/Season 2/Episode 4.mp4" {
		t.Errorf("files %+v", got.Files)
	}
	if got.Folder != "Video club/Harbour Lights" {
		t.Errorf("folder %q", got.Folder)
	}

	var queued struct{ Queued int }
	r.want(http.StatusOK, "POST", "/api/plans/"+plan+"/queue", map[string]any{}, &queued)
	if queued.Queued != 8 {
		t.Fatalf("queued %d, want 8", queued.Queued)
	}
	// Files go one at a time, oldest first.
	most := 0
	r.eventually("every episode was saved", func() bool {
		under, done := 0, 0
		jobs := r.transfers().Jobs
		for i, job := range jobs {
			switch job.State {
			case "running", "storing":
				under++
			case "done":
				done++
				if i > 0 && jobs[i-1].State != "done" {
					t.Errorf("job %d was done before job %d", i, i-1)
				}
			case "queued":
			default:
				t.Fatalf("job %s is %s: %s", job.Path, job.State, job.Error)
			}
		}
		most = max(most, under)
		return done == 8
	})
	if most > 1 {
		t.Errorf("%d files were under way at once", most)
	}
	want := []string{}
	for season := 1; season <= 2; season++ {
		for episode := 1; episode <= 4; episode++ {
			want = append(want, fmt.Sprintf("/Video club/Harbour Lights/Season %d/Episode %d.mp4", season, episode))
		}
	}
	if stored := r.fake.Stored(); !reflect.DeepEqual(stored, want) {
		t.Errorf("on the share: %q", stored)
	}
	for _, path := range want {
		if data, _ := r.fake.File(path); len(data) != filmBytes {
			t.Errorf("%s is %d bytes", path, len(data))
		}
	}
	// Each was asked of the portal as the episode it is.
	asked := map[string]bool{}
	for _, q := range r.portal.Asked() {
		if q.Get("action") == "create_link" {
			asked[q.Get("cmd")] = true
		}
	}
	for _, cmd := range []string{"ep1", "ep2", "ep3", "ep4"} {
		if !asked[cmd] {
			t.Errorf("the portal was never asked for a link to %s: %v", cmd, asked)
		}
	}

	// Done with, they are cleared.
	r.want(http.StatusNoContent, "POST", "/api/transfers/clear", map[string]any{}, nil)
	if jobs := r.transfers().Jobs; len(jobs) != 0 {
		t.Errorf("%d jobs after clearing", len(jobs))
	}
}

func TestASeasonAndAnEpisodeGoWhereTheSeriesWould(t *testing.T) {
	r := newSavingRig(t)
	id := r.profile("00:1A:79:00:00:01")
	r.setShare("")
	seasons := r.items(id, map[string]string{"section": "vod", "movie": "90"})
	season := r.named(seasons, "Season 2")

	// A season, held in its series' list: the page says the section, and
	// the series.
	_, got := r.plan(id, map[string]any{"item": season, "under": []string{"Video club", "Harbour Lights"}})
	if len(got.Files) != 4 || got.Files[0].Path != "Video club/Harbour Lights/Season 2/Episode 1.mp4" {
		t.Errorf("a season: %+v", got.Files)
	}
	// The whole season from inside it, and one episode of it: the page says
	// where it is as it shows it, joined up.
	_, got = r.plan(id, map[string]any{"item": season, "under": []string{"Video club · Harbour Lights"}})
	if len(got.Files) != 4 || got.Files[3].Path != "Video club/Harbour Lights/Season 2/Episode 4.mp4" {
		t.Errorf("a season from inside: %+v", got.Files)
	}
	episodes := r.items(id, map[string]string{"section": "vod", "movie": "90", "season": "90:2"})
	_, got = r.plan(id, map[string]any{"item": r.named(episodes, "Episode 3"), "under": []string{"Video club · Harbour Lights", "Season 2"}})
	if len(got.Files) != 1 || got.Files[0].Path != "Video club/Harbour Lights/Season 2/Episode 3.mp4" || got.Folder != "Video club/Harbour Lights/Season 2" {
		t.Errorf("an episode: %+v", got)
	}
}

func TestWhereAPageSaysSomethingWasFound(t *testing.T) {
	for _, c := range []struct {
		section stalker.Section
		under   []string
		want    []string
	}{
		{stalker.VOD, nil, nil},
		{stalker.VOD, []string{"Video club"}, nil},
		{stalker.VOD, []string{"video CLUB", "Harbour Lights"}, []string{"Harbour Lights"}},
		{stalker.VOD, []string{"Video club · Harbour Lights", "Season 1"}, []string{"Harbour Lights", "Season 1"}},
		{stalker.VOD, []string{"Video club · Harbour Lights · Season 1"}, []string{"Harbour Lights", "Season 1"}},
		{stalker.Series, []string{"Series", "", "  ", "Old Show"}, []string{"Old Show"}},
		// Only the section's own title is the section.
		{stalker.Series, []string{"Video club", "Old Show"}, []string{"Video club", "Old Show"}},
		{stalker.VOD, []string{"Harbour Lights", "Video club"}, []string{"Harbour Lights", "Video club"}},
		{stalker.VOD, strings.Split("a b c d e f g h i j k l", " "), strings.Split("a b c d e f g h", " ")},
	} {
		if got := underFolders(c.section, c.under); len(got)+len(c.want) > 0 && !reflect.DeepEqual(got, c.want) {
			t.Errorf("%s under %q: %q, want %q", c.section, c.under, got, c.want)
		}
	}
}

func TestAWholeListIsSaved(t *testing.T) {
	r := newSavingRig(t)
	id := r.profile("00:1A:79:00:00:01")
	r.setShare("")

	// What a search found: "↓ All".
	_, got := r.plan(id, map[string]any{
		"query": map[string]string{"section": "vod", "category": "*", "search": "harbour"},
		"title": "Video club: harbour", "under": []string{"Video club"},
	})
	if got.Title != "Video club: harbour" || len(got.Files) != 1 || got.Files[0].Path != "Video club/The Long Harbour (2019).mp4" {
		t.Errorf("a search: %+v", got)
	}

	// A whole category: its films, and what its series hold.
	_, got = r.plan(id, map[string]any{"query": map[string]string{"section": "vod"}})
	if got.Title != "Video club" || len(got.Files) != 12 || got.Bytes != 12*filmBytes || got.Folder != "Video club" {
		t.Errorf("a category: %+v", got)
	}
	distinct := map[string]bool{}
	for _, file := range got.Files {
		distinct[file.Path] = true
	}
	if len(distinct) != 12 || !distinct["Video club/Northbound (2015).mp4"] || !distinct["Video club/Harbour Lights/Season 1/Episode 2.mp4"] {
		t.Errorf("files %+v", got.Files)
	}
}

func TestAPlanOfNothingQueuesNothing(t *testing.T) {
	r := newSavingRig(t)
	id := r.profile("00:1A:79:00:00:01")
	r.setShare("")
	station := r.items(id, map[string]string{"section": "radio"})[0]
	plan, got := r.plan(id, map[string]any{"item": station})
	if len(got.Files) != 0 || got.Bytes != 0 || got.Folder != "" || got.Error != "" {
		t.Errorf("a station: %+v", got)
	}
	// The page reads the files without looking: there are none, not nothing.
	if _, text := r.do("GET", "/api/plans/"+plan, nil, nil); !strings.Contains(text, `"files":[]`) {
		t.Errorf("a plan of nothing: %s", text)
	}
	r.refused(http.StatusConflict, "NOTHING_TO_SAVE", "POST", "/api/plans/"+plan+"/queue", map[string]any{})
	if jobs := r.transfers().Jobs; len(jobs) != 0 {
		t.Errorf("queued: %+v", jobs)
	}
}

func TestAPlanThatCannotBeStartedSaysWhy(t *testing.T) {
	r := newSavingRig(t)
	id := r.profile("00:1A:79:00:00:01")
	r.setShare("")
	film := r.named(r.items(id, map[string]string{"section": "vod"}), "Northbound")
	plans := "/api/profiles/" + id + "/plans"

	r.refused(http.StatusBadRequest, "BAD_REQUEST", "POST", plans, map[string]any{})
	r.refused(http.StatusBadRequest, "BAD_REQUEST", "POST", plans, map[string]any{"item": film, "query": map[string]string{"section": "vod"}})
	r.refused(http.StatusBadRequest, "BAD_REQUEST", "POST", plans, []byte("nonsense"))
	r.refused(http.StatusBadRequest, "NO_SUCH_SECTION", "POST", plans, map[string]any{"query": map[string]string{"section": "cinema"}})
	r.refused(http.StatusBadRequest, "NO_SUCH_SECTION", "POST", plans, map[string]any{"item": map[string]string{"id": "1", "name": "x"}})
	r.refused(http.StatusNotFound, "NO_SUCH_PROFILE", "POST", "/api/profiles/nobody/plans", map[string]any{"item": film})
	// A portal that will not have the box says so now, not in a plan that
	// finds nothing.
	blocked := r.profile(fakeportal.BlockedMAC)
	r.refused(http.StatusBadGateway, "PORTAL_MAC_NOT_REGISTERED", "POST", "/api/profiles/"+blocked+"/plans", map[string]any{"item": film})
	if n := r.saving.plans.count(); n != 0 {
		t.Errorf("%d plans held after none could be started", n)
	}
	r.refused(http.StatusNotFound, "NO_SUCH_PLAN", "GET", "/api/plans/nothing", nil)
	r.refused(http.StatusNotFound, "NO_SUCH_PLAN", "POST", "/api/plans/nothing/queue", map[string]any{})
}

func TestAPlanIsDroppedWhenThePageIsDoneWithIt(t *testing.T) {
	r := newSavingRig(t)
	id := r.profile("00:1A:79:00:00:01")
	r.setShare("")
	film := r.named(r.items(id, map[string]string{"section": "vod"}), "Northbound")
	plan, _ := r.plan(id, map[string]any{"item": film})
	r.want(http.StatusNoContent, "DELETE", "/api/plans/"+plan, nil, nil)
	r.refused(http.StatusNotFound, "NO_SUCH_PLAN", "GET", "/api/plans/"+plan, nil)
	// Twice is once, and so is one that never was.
	r.want(http.StatusNoContent, "DELETE", "/api/plans/"+plan, nil, nil)
	r.want(http.StatusNoContent, "DELETE", "/api/plans/never", nil, nil)
	if n := r.saving.plans.count(); n != 0 {
		t.Errorf("%d plans still held", n)
	}
}

// waiting is a library that answers nothing until its planner is stopped.
type waiting struct{}

func (waiting) Items(ctx context.Context, _ stalker.Query, _ int) (stalker.Page, error) {
	<-ctx.Done()
	return stalker.Page{}, ctx.Err()
}

func (waiting) MediaStream(ctx context.Context, _ stalker.Item) (stalker.Stream, error) {
	<-ctx.Done()
	return stalker.Stream{}, ctx.Err()
}

func TestPlansLapseAndAreOnlySoMany(t *testing.T) {
	now := time.Unix(1_800_000_000, 0)
	held := &plans{max: 3, lapse: 10 * time.Minute, now: func() time.Time { return now }}
	start := func() *save.Planner {
		return save.Start(context.Background(), waiting{}, nil, save.WholeList("All", stalker.Query{Section: stalker.VOD}), stalker.VOD)
	}
	stopped := func(p *save.Planner) bool {
		select {
		case <-p.Done():
			return true
		case <-time.After(2 * time.Second):
			return false
		}
	}
	running := func(p *save.Planner) bool {
		select {
		case <-p.Done():
			return false
		default:
			return true
		}
	}

	first, second := start(), start()
	a := held.add("p1", first)
	now = now.Add(time.Minute)
	b := held.add("p2", second)
	if a == b || len(a) < 16 {
		t.Errorf("ids %q and %q", a, b)
	}
	if profile, planner, ok := held.get(a); !ok || profile != "p1" || planner != first {
		t.Errorf("the first plan: %q %v", profile, ok)
	}
	if _, _, ok := held.get("another"); ok {
		t.Error("a plan nobody made is held")
	}

	// Asked about, a plan is kept; not asked about for long enough, it is
	// stopped and forgotten.
	now = now.Add(9*time.Minute + time.Second)
	if _, _, ok := held.get(a); !ok {
		t.Error("a plan asked about a minute ago has lapsed")
	}
	if _, _, ok := held.get(b); !ok {
		t.Error("a plan made nine minutes ago has lapsed")
	}
	now = now.Add(10*time.Minute + time.Second)
	if _, _, ok := held.get(a); ok {
		t.Error("a plan nobody asked about for ten minutes is still held")
	}
	if held.count() != 0 || !stopped(first) || !stopped(second) {
		t.Errorf("%d plans held; the lapsed ones were not stopped", held.count())
	}

	// One more than there is room for pushes out the one asked about longest
	// ago.
	var ids []string
	var planners []*save.Planner
	for i := 0; i < 3; i++ {
		planners = append(planners, start())
		ids = append(ids, held.add("p", planners[i]))
		now = now.Add(time.Second)
	}
	held.get(ids[0])
	now = now.Add(time.Second)
	extra := start()
	last := held.add("p", extra)
	if held.count() != 3 {
		t.Errorf("%d plans held, want 3", held.count())
	}
	if _, _, ok := held.get(ids[1]); ok || !stopped(planners[1]) {
		t.Error("the plan asked about longest ago was not the one let go")
	}
	for _, id := range []string{ids[0], ids[2], last} {
		if _, _, ok := held.get(id); !ok {
			t.Errorf("plan %s was let go", id)
		}
	}
	if !running(planners[0]) || !running(extra) {
		t.Error("a plan still held was stopped")
	}

	held.drop(ids[0])
	if _, _, ok := held.get(ids[0]); ok || !stopped(planners[0]) {
		t.Error("a dropped plan is still held, or still running")
	}
	held.drop("never")
	held.clear()
	if held.count() != 0 || !stopped(planners[2]) || !stopped(extra) {
		t.Error("cleared, and plans are still held or running")
	}
}

// slowList is a library of one list: a film on its first page, then, once
// it is let go on, either a second film or the portal's refusal.
type slowList struct {
	goOn chan struct{}
	fail bool
}

func (l slowList) Items(ctx context.Context, q stalker.Query, page int) (stalker.Page, error) {
	film := func(id, name string) stalker.Item {
		return stalker.Item{Section: stalker.VOD, ID: id, Name: name, Cmd: "film" + id, Kind: stalker.KindPlayable, Parent: q}
	}
	switch page {
	case 1:
		return stalker.Page{Items: []stalker.Item{film("11", "The Long Harbour")}}, nil
	case 2:
		select {
		case <-l.goOn:
		case <-ctx.Done():
			return stalker.Page{}, ctx.Err()
		}
		if l.fail {
			return stalker.Page{}, &stalker.Error{Kind: stalker.HTTP, Code: 500}
		}
		return stalker.Page{Items: []stalker.Item{film("12", "Salt and Iron")}}, nil
	}
	return stalker.Page{}, nil
}

func (slowList) MediaStream(context.Context, stalker.Item) (stalker.Stream, error) {
	return stalker.Stream{}, errors.New("no link to ask")
}

func TestQueueingAPlanStillLookingWaitsForAllOfIt(t *testing.T) {
	r := newSavingRig(t)
	id := r.profile("00:1A:79:00:00:01")
	r.setShare("")
	lib := slowList{goOn: make(chan struct{})}
	planner := save.Start(context.Background(), lib, r.saving.size, save.WholeList("All", stalker.Query{Section: stalker.VOD}), stalker.VOD)
	plan := r.saving.plans.add(id, planner)

	// Part-way, the page is shown what there is so far.
	var got planSeen
	r.eventually("the first page was listed", func() bool {
		got = planSeen{}
		r.want(http.StatusOK, "GET", "/api/plans/"+plan, nil, &got)
		return len(got.Files) == 1
	})
	if !got.Listing || got.Measuring || got.Sized != 0 || got.Files[0].Sized || got.Files[0].Bytes != -1 || got.Bytes != 0 {
		t.Errorf("part-way: %+v", got)
	}

	// Download, pressed now, queues the whole of it once it is found.
	answered := make(chan int, 1)
	go func() {
		var queued struct{ Queued int }
		r.do("POST", "/api/plans/"+plan+"/queue", map[string]any{}, &queued)
		answered <- queued.Queued
	}()
	select {
	case n := <-answered:
		t.Fatalf("queued %d before the list was all found", n)
	case <-time.After(150 * time.Millisecond):
	}
	if jobs := r.transfers().Jobs; len(jobs) != 0 {
		t.Errorf("%d jobs before the list was all found", len(jobs))
	}
	close(lib.goOn)
	select {
	case n := <-answered:
		if n != 2 {
			t.Errorf("queued %d, want 2", n)
		}
	case <-time.After(10 * time.Second):
		t.Fatal("the queueing never answered")
	}
	// Nobody had asked how large they are: that is found out as they go.
	jobs := r.transfers().Jobs
	if len(jobs) != 2 {
		t.Fatalf("%d jobs", len(jobs))
	}
	for _, job := range jobs {
		if done := r.await(job.ID, "done"); done.Bytes != filmBytes || done.Total != filmBytes {
			t.Errorf("%s: %+v", job.Path, done)
		}
	}
}

func TestAListThePortalStopsGivingCanStillBeSavedAsFarAsItWent(t *testing.T) {
	r := newSavingRig(t)
	id := r.profile("00:1A:79:00:00:01")
	r.setShare("")
	lib := slowList{goOn: make(chan struct{}), fail: true}
	close(lib.goOn)
	planner := save.Start(context.Background(), lib, r.saving.size, save.WholeList("All", stalker.Query{Section: stalker.VOD}), stalker.VOD)
	plan := r.saving.plans.add(id, planner)
	var got planSeen
	r.eventually("the list ended", func() bool {
		got = planSeen{}
		r.want(http.StatusOK, "GET", "/api/plans/"+plan, nil, &got)
		return !got.Listing
	})
	// A sentence, for the page to put before its own.
	if got.Error != "The portal did not give the whole list (http 500)." || len(got.Files) != 1 || got.Measuring {
		t.Errorf("plan %+v", got)
	}
	var queued struct{ Queued int }
	r.want(http.StatusOK, "POST", "/api/plans/"+plan+"/queue", map[string]any{}, &queued)
	if queued.Queued != 1 {
		t.Errorf("queued %d, want the one that was found", queued.Queued)
	}
	r.await(r.transfers().Jobs[0].ID, "done")
}

// --- recordings ---

func TestAChannelIsRecordedUntilItsTime(t *testing.T) {
	r := newSavingRig(t)
	id := r.profile("00:1A:79:00:00:01")
	r.setShare("Cobalt")
	// The shortest recording there is to ask for is a minute. This one was
	// asked for 57 seconds ago, as far as the server knows.
	began := time.Now().Add(-57 * time.Second)
	r.saving.now = func() time.Time { return began }

	var job jobSeen
	text := r.want(http.StatusCreated, "POST", "/api/profiles/"+id+"/record", map[string]any{"channel": "201", "minutes": 1}, &job)
	name := "Sport One " + began.Format("2006-01-02 15.04") + ".ts"
	if job.ID == "" || job.Kind != "live" || job.Profile != id || job.Title != "Sport One" || job.Path != "Recordings/"+name ||
		job.Total != -1 || job.Bytes != 0 || (job.State != "queued" && job.State != "running") {
		t.Errorf("the recording: %s", text)
	}
	// The page reads when it ends as a date.
	ends, err := time.Parse(time.RFC3339, job.EndsAt)
	if err != nil || ends.Sub(began.Add(time.Minute)).Abs() > time.Second {
		t.Errorf("it ends at %q, want a minute after %s", job.EndsAt, began.Format(time.RFC3339))
	}
	if strings.Contains(text, "ffmpeg") || strings.Contains(text, "origin") {
		t.Errorf("the answer says what the portal is asked: %s", text)
	}

	done := r.await(job.ID, "done")
	if over := time.Since(ends); over < 0 || over > 10*time.Second {
		t.Errorf("it ended %v after its time", over)
	}
	// Over, how long it is is known.
	if done.Bytes <= 0 || done.Total != done.Bytes || done.Rate != 0 || done.Error != "" || done.FinishedAt == "" {
		t.Errorf("once done: %+v", done)
	}
	stored, ok := r.fake.File("Cobalt/Recordings/" + name)
	if !ok || int64(len(stored)) != done.Bytes {
		t.Errorf("on the share: %d bytes (there: %v), and the job says %d", len(stored), ok, done.Bytes)
	}
	if len(stored) > 0 && stored[0] != 0x47 {
		t.Errorf("what was recorded is not a transport stream: it begins %#x", stored[0])
	}
	// Nobody knew how long it would be: it went as parts of a file of
	// unknown length, and was closed with its length.
	var parts, closed int
	for _, seen := range r.fake.Requests() {
		if seen.Method != "PUT" || !strings.Contains(seen.Path, "Cobalt/Recordings/") {
			continue
		}
		switch {
		case strings.HasSuffix(seen.ContentRange, "/*") && seen.BodySize > 0:
			parts++
			if seen.BodySize > transfers.LargestPart {
				t.Errorf("a part of %d bytes", seen.BodySize)
			}
		case seen.ContentRange == fmt.Sprintf("bytes */%d", done.Bytes):
			closed++
		}
	}
	if parts == 0 || closed == 0 {
		t.Errorf("%d parts of unknown length and %d closings, among %+v", parts, closed, r.fake.Requests())
	}
}

func TestAChannelSentInSegmentsIsRecorded(t *testing.T) {
	r := newSavingRig(t)
	id := r.profile("00:1A:79:00:00:01")
	r.setShare("")
	began := time.Now().Add(-56 * time.Second)
	r.saving.now = func() time.Time { return began }
	var job jobSeen
	r.want(http.StatusCreated, "POST", "/api/profiles/"+id+"/record", map[string]any{"channel": "101", "minutes": 1}, &job)
	done := r.await(job.ID, "done")
	stored, ok := r.fake.File(job.Path)
	if !ok || done.Bytes <= 0 || int64(len(stored)) != done.Bytes || stored[0] != 0x47 {
		t.Errorf("on the share: %d bytes (there: %v), and the job says %d", len(stored), ok, done.Bytes)
	}
}

func TestARecordingIsStoppedAndKeptOrCancelledAndThrownAway(t *testing.T) {
	r := newSavingRig(t)
	id := r.profile("00:1A:79:00:00:01")
	r.setShare("")
	record := func(channel string) jobSeen {
		t.Helper()
		var job jobSeen
		r.want(http.StatusCreated, "POST", "/api/profiles/"+id+"/record", map[string]any{"channel": channel, "minutes": 720}, &job)
		return job
	}

	// Two at once: a recording does not wait its turn.
	kept, thrown := record("202"), record("203")
	r.eventually("both recordings had something on the share", func() bool {
		a, _ := r.job(kept.ID)
		b, _ := r.job(thrown.ID)
		return a.State == "running" && b.State == "running" && a.Bytes > 0 && b.Bytes > 0
	})
	// The same channel again, in the same minute, is the same file.
	r.refused(http.StatusConflict, "ALREADY_SAVING", "POST", "/api/profiles/"+id+"/record", map[string]any{"channel": "202", "minutes": 30})

	// Under way, neither can be taken off the list.
	r.refused(http.StatusConflict, "TRANSFER_ACTIVE", "DELETE", "/api/transfers/"+kept.ID, nil)

	// Stop: what there is is kept.
	var stopped jobSeen
	r.want(http.StatusOK, "POST", "/api/transfers/"+kept.ID+"/stop", map[string]any{}, &stopped)
	if stopped.ID != kept.ID {
		t.Errorf("stop answered with %+v", stopped)
	}
	done := r.await(kept.ID, "done")
	stored, ok := r.fake.File(kept.Path)
	if !ok || done.Bytes <= 0 || int64(len(stored)) != done.Bytes {
		t.Errorf("kept: %d bytes on the share (there: %v), and the job says %d", len(stored), ok, done.Bytes)
	}

	// Cancel: what there is is thrown away.
	var cancelled jobSeen
	r.want(http.StatusOK, "POST", "/api/transfers/"+thrown.ID+"/cancel", map[string]any{}, &cancelled)
	if cancelled.State != "cancelled" || cancelled.Rate != 0 {
		t.Errorf("cancel answered with %+v", cancelled)
	}
	r.eventually("the share dropped what it held of the cancelled recording", func() bool {
		_, stored := r.fake.File(thrown.Path)
		_, arriving := r.fake.Arrived(thrown.Path)
		return !stored && !arriving
	})
	// Again changes nothing, and is no error.
	r.want(http.StatusOK, "POST", "/api/transfers/"+thrown.ID+"/cancel", map[string]any{}, &cancelled)
	r.want(http.StatusOK, "POST", "/api/transfers/"+kept.ID+"/stop", map[string]any{}, &stopped)
	if cancelled.State != "cancelled" || stopped.State != "done" {
		t.Errorf("after a second cancel and stop: %s and %s", cancelled.State, stopped.State)
	}

	// Over, each can be taken off the list.
	r.want(http.StatusNoContent, "DELETE", "/api/transfers/"+thrown.ID, nil, nil)
	if _, there := r.job(thrown.ID); there {
		t.Error("the removed job is still listed")
	}
	if _, there := r.job(kept.ID); !there {
		t.Error("the other job went with it")
	}
	r.want(http.StatusNoContent, "DELETE", "/api/transfers/"+thrown.ID, nil, nil)
	if _, still := r.fake.File(kept.Path); !still {
		t.Error("removing a job from the list took its file off the share")
	}

	for _, action := range []string{"cancel", "stop", "retry"} {
		r.refused(http.StatusNotFound, "NO_SUCH_TRANSFER", "POST", "/api/transfers/nothing/"+action, map[string]any{})
	}
	// Nothing else can be done to a job.
	if status, _ := r.do("POST", "/api/transfers/"+kept.ID+"/explode", map[string]any{}, nil); status != http.StatusNotFound {
		t.Errorf("an action there is not: %d", status)
	}
}

func TestARecordingThatCannotBeStartedSaysWhy(t *testing.T) {
	r := newSavingRig(t)
	id := r.profile("00:1A:79:00:00:01")
	r.setShare("")
	record := "/api/profiles/" + id + "/record"
	for _, body := range []any{
		map[string]any{"channel": "201", "minutes": 0},
		map[string]any{"channel": "201", "minutes": -5},
		map[string]any{"channel": "201", "minutes": 721},
		map[string]any{"channel": "201"},
		map[string]any{"minutes": 30},
		map[string]any{"channel": "201", "minutes": "an hour"},
		[]byte("{"),
	} {
		r.refused(http.StatusBadRequest, "BAD_REQUEST", "POST", record, body)
	}
	r.refused(http.StatusBadGateway, "PORTAL_NO_STREAM", "POST", record, map[string]any{"channel": "999", "minutes": 30})
	r.refused(http.StatusNotFound, "NO_SUCH_PROFILE", "POST", "/api/profiles/nobody/record", map[string]any{"channel": "201", "minutes": 30})
	if jobs := r.transfers().Jobs; len(jobs) != 0 {
		t.Errorf("queued all the same: %+v", jobs)
	}
	// The longest there is to ask for is taken.
	var job jobSeen
	r.want(http.StatusCreated, "POST", record, map[string]any{"channel": "201", "minutes": 720}, &job)
	r.want(http.StatusOK, "POST", "/api/transfers/"+job.ID+"/cancel", map[string]any{}, nil)
}

// --- when it goes wrong ---

func TestAFailedDownloadIsTriedAgain(t *testing.T) {
	r := newSavingRig(t)
	id := r.profile("00:1A:79:00:00:01")
	r.setShare("")
	film := r.named(r.items(id, map[string]string{"section": "vod"}), "Salt and Iron")
	plan, _ := r.plan(id, map[string]any{"item": film})

	// The share stops being one: something else answers at its address.
	r.fake.SetDAV(false)
	r.want(http.StatusOK, "POST", "/api/plans/"+plan+"/queue", map[string]any{}, nil)
	job := r.transfers().Jobs[0]
	failed := r.await(job.ID, "failed")
	if failed.Error == "" || !failed.Retryable || failed.Rate != 0 || failed.FinishedAt == "" {
		t.Errorf("failed as %+v", failed)
	}
	// Clearing what is done with leaves it: it can still be tried again.
	r.want(http.StatusNoContent, "POST", "/api/transfers/clear", map[string]any{}, nil)
	if _, there := r.job(job.ID); !there {
		t.Fatal("a job that can be tried again was cleared")
	}
	// Clearing what failed takes it; it is queued once more, to be tried again.
	r.want(http.StatusNoContent, "POST", "/api/transfers/clear-failed", map[string]any{}, nil)
	if _, there := r.job(job.ID); there {
		t.Fatal("a failed job was left when what failed was cleared")
	}
	again, _ := r.plan(id, map[string]any{"item": film})
	r.want(http.StatusOK, "POST", "/api/plans/"+again+"/queue", map[string]any{}, nil)
	job = r.transfers().Jobs[0]
	r.await(job.ID, "failed")

	r.fake.SetDAV(true)
	var retried jobSeen
	r.want(http.StatusOK, "POST", "/api/transfers/"+job.ID+"/retry", map[string]any{}, &retried)
	if retried.Error != "" || retried.State == "failed" {
		t.Errorf("retry answered with %+v", retried)
	}
	done := r.await(job.ID, "done")
	if stored, _ := r.fake.File(done.Path); len(stored) != filmBytes || done.Bytes != filmBytes {
		t.Errorf("after trying again: %d bytes on the share, the job says %d", len(stored), done.Bytes)
	}
	// Done, there is nothing to try again.
	r.want(http.StatusOK, "POST", "/api/transfers/"+job.ID+"/retry", map[string]any{}, &retried)
	if retried.State != "done" {
		t.Errorf("a retry of a job that is done: %s", retried.State)
	}
}

func TestADownloadIsCancelledWhileTheShareStoresItAndBegunAgain(t *testing.T) {
	r := newSavingRig(t)
	id := r.profile("00:1A:79:00:00:01")
	r.setShare("")
	film := r.named(r.items(id, map[string]string{"section": "vod"}), "A Lantern at Sea")
	plan, _ := r.plan(id, map[string]any{"item": film})

	// The share takes its time putting the file away.
	r.fake.SetStoringAsks(1000)
	r.want(http.StatusOK, "POST", "/api/plans/"+plan+"/queue", map[string]any{}, nil)
	job := r.transfers().Jobs[0]
	storing := r.await(job.ID, "storing")
	if storing.Bytes != filmBytes || storing.Total != filmBytes || storing.Rate != 0 {
		t.Errorf("while storing: %+v", storing)
	}
	r.refused(http.StatusConflict, "TRANSFER_ACTIVE", "DELETE", "/api/transfers/"+job.ID, nil)

	var cancelled jobSeen
	r.want(http.StatusOK, "POST", "/api/transfers/"+job.ID+"/cancel", map[string]any{}, &cancelled)
	if cancelled.State != "cancelled" {
		t.Errorf("cancel answered with %+v", cancelled)
	}
	r.eventually("the share dropped the cancelled film", func() bool {
		_, stored := r.fake.File(job.Path)
		_, arriving := r.fake.Arrived(job.Path)
		return !stored && !arriving
	})

	r.fake.SetStoringAsks(0)
	r.want(http.StatusOK, "POST", "/api/transfers/"+job.ID+"/retry", map[string]any{}, nil)
	r.await(job.ID, "done")
	if stored, _ := r.fake.File(job.Path); !bytes.Equal(stored, r.theFilm()) {
		t.Errorf("after trying again: %d bytes on the share", len(stored))
	}
}

// states is the state of every job, in the list's order.
func (r *savingRig) states() []string {
	r.t.Helper()
	var out []string
	for _, job := range r.transfers().Jobs {
		out = append(out, job.State)
	}
	return out
}

func TestEveryDownloadIsPausedAndResumedAtOnce(t *testing.T) {
	r := newSavingRig(t)
	id := r.profile("00:1A:79:00:00:01")
	r.setShare("")
	series := r.named(r.items(id, map[string]string{"section": "vod"}), "Harbour Lights")
	plan, _ := r.plan(id, map[string]any{"item": series, "under": []string{"Video club"}})

	// The share takes its time over the first episode, and the rest wait.
	r.fake.SetStoringAsks(1000)
	r.want(http.StatusOK, "POST", "/api/plans/"+plan+"/queue", map[string]any{}, nil)
	first := r.transfers().Jobs[0]
	r.await(first.ID, "storing")

	all := func(state string) bool {
		states := r.states()
		for _, s := range states {
			if s != state {
				return false
			}
		}
		return len(states) == 8
	}
	r.want(http.StatusNoContent, "POST", "/api/transfers/pause", map[string]any{}, nil)
	if !all("paused") {
		t.Fatalf("paused, the jobs are %v", r.states())
	}
	// Paused is not over: it is cancelled before it is removed.
	r.refused(http.StatusConflict, "TRANSFER_ACTIVE", "DELETE", "/api/transfers/"+first.ID, nil)
	// Nor is it cleared, or forgotten by a restart.
	r.want(http.StatusNoContent, "POST", "/api/transfers/clear", map[string]any{}, nil)
	r.restart()
	if !all("paused") {
		t.Fatalf("after a restart, the jobs are %v", r.states())
	}
	// A second pause changes nothing.
	r.want(http.StatusNoContent, "POST", "/api/transfers/pause", map[string]any{}, nil)

	r.fake.SetStoringAsks(0)
	r.want(http.StatusNoContent, "POST", "/api/transfers/resume", map[string]any{}, nil)
	r.eventually("every episode was saved once resumed", func() bool { return all("done") })
	if stored, _ := r.fake.File(first.Path); !bytes.Equal(stored, r.theFilm()) {
		t.Errorf("the episode that was paused is %d bytes on the share", len(stored))
	}
}

func TestEveryDownloadIsCancelledAtOnce(t *testing.T) {
	r := newSavingRig(t)
	id := r.profile("00:1A:79:00:00:01")
	r.setShare("")
	// With nothing to cancel, pause or resume, each does nothing.
	for _, what := range []string{"cancel", "pause", "resume"} {
		r.want(http.StatusNoContent, "POST", "/api/transfers/"+what, map[string]any{}, nil)
	}
	series := r.named(r.items(id, map[string]string{"section": "vod"}), "Harbour Lights")
	plan, _ := r.plan(id, map[string]any{"item": series, "under": []string{"Video club"}})
	r.fake.SetStoringAsks(1000)
	r.want(http.StatusOK, "POST", "/api/plans/"+plan+"/queue", map[string]any{}, nil)
	first := r.transfers().Jobs[0]
	r.await(first.ID, "storing")

	r.want(http.StatusNoContent, "POST", "/api/transfers/cancel", map[string]any{}, nil)
	states := r.states()
	for _, state := range states {
		if state != "cancelled" {
			t.Fatalf("cancelled, the jobs are %v", states)
		}
	}
	if len(states) != 8 {
		t.Fatalf("%d jobs", len(states))
	}
	r.eventually("the share dropped what it held", func() bool {
		_, stored := r.fake.File(first.Path)
		_, arriving := r.fake.Arrived(first.Path)
		return !stored && !arriving
	})

	// Paused ones are cancelled with the rest.
	r.want(http.StatusOK, "POST", "/api/transfers/"+first.ID+"/retry", map[string]any{}, nil)
	r.await(first.ID, "storing")
	r.want(http.StatusNoContent, "POST", "/api/transfers/pause", map[string]any{}, nil)
	r.want(http.StatusNoContent, "POST", "/api/transfers/cancel", map[string]any{}, nil)
	if job, _ := r.job(first.ID); job.State != "cancelled" {
		t.Errorf("paused and then cancelled, it is %s", job.State)
	}
	// And all of them go when the list is cleared.
	r.want(http.StatusNoContent, "POST", "/api/transfers/clear", map[string]any{}, nil)
	if jobs := r.transfers().Jobs; len(jobs) != 0 {
		t.Errorf("%d jobs after clearing", len(jobs))
	}
}

func TestWhatWasUnderWayIsCarriedOnWithAfterARestart(t *testing.T) {
	r := newSavingRig(t)
	id := r.profile("00:1A:79:00:00:01")
	r.setShare("Cobalt")
	list := r.items(id, map[string]string{"section": "vod"})

	// One film saved, and one the share is still putting away, when the
	// server stops.
	plan, _ := r.plan(id, map[string]any{"item": r.named(list, "Northbound")})
	r.want(http.StatusOK, "POST", "/api/plans/"+plan+"/queue", map[string]any{}, nil)
	first := r.transfers().Jobs[0]
	r.await(first.ID, "done")

	r.fake.SetStoringAsks(1000)
	plan, _ = r.plan(id, map[string]any{"item": r.named(list, "Salt and Iron")})
	r.want(http.StatusOK, "POST", "/api/plans/"+plan+"/queue", map[string]any{}, nil)
	second := r.transfers().Jobs[1]
	r.await(second.ID, "storing")
	// And a plan nobody queued.
	plan, _ = r.plan(id, map[string]any{"item": r.named(list, "The Long Harbour")})

	r.restart()

	jobs := r.transfers().Jobs
	if len(jobs) != 2 || jobs[0].ID != first.ID || jobs[0].State != "done" || jobs[1].ID != second.ID || jobs[1].Path != second.Path {
		t.Fatalf("after a restart: %+v", jobs)
	}
	if jobs[1].State == "done" || jobs[1].State == "failed" || jobs[1].State == "cancelled" {
		t.Errorf("the film under way came back %s", jobs[1].State)
	}
	// Plans are not kept: the page makes another.
	r.refused(http.StatusNotFound, "NO_SUCH_PLAN", "GET", "/api/plans/"+plan, nil)

	sent := len(r.fake.PartSizes("Cobalt/" + second.Path))
	if sent == 0 {
		t.Fatal("no part of the film was seen on its way to the share")
	}
	r.fake.SetStoringAsks(0)
	done := r.await(second.ID, "done")
	if stored, _ := r.fake.File("Cobalt/" + done.Path); len(stored) != filmBytes {
		t.Errorf("after the restart: %d bytes on the share", len(stored))
	}
	// Every byte was on the share already: none was sent again.
	if again := len(r.fake.PartSizes("Cobalt/" + second.Path)); again != sent {
		t.Errorf("%d parts were sent again after the restart", again-sent)
	}
}

func TestAJobThePortalCannotBeAskedForSaysSoAtOnce(t *testing.T) {
	r := newSavingRig(t)
	id := r.profile("00:1A:79:00:00:01")
	link := func(job transfers.Job) error {
		_, err := r.saving.link(context.Background(), job)
		return err
	}
	unobtainable := func(what string, err error) {
		t.Helper()
		var none *transfers.Unobtainable
		if !errors.As(err, &none) || none.Message == "" {
			t.Errorf("%s: %v, want it said that there is no asking again", what, err)
		}
	}
	film := &transfers.Media{Section: "vod", ID: "11", Name: "The Long Harbour", Cmd: "film11", Kind: "playable"}

	unobtainable("a job of nothing", link(transfers.Job{Profile: id}))
	unobtainable("a title that does not play", link(transfers.Job{Profile: id, Origin: transfers.Origin{Media: &transfers.Media{Section: "vod", ID: "90", Kind: "series"}}}))
	unobtainable("a film with nothing to ask about", link(transfers.Job{Profile: id, Origin: transfers.Origin{Media: &transfers.Media{Section: "vod", ID: "11", Kind: "playable"}}}))
	unobtainable("a profile that is gone", link(transfers.Job{Profile: "gone", Origin: transfers.Origin{Media: film}}))

	// A portal that will not have the box may yet: that is tried again, and
	// what it said is kept free of addresses.
	blocked := r.profile(fakeportal.BlockedMAC)
	err := link(transfers.Job{Profile: blocked, Origin: transfers.Origin{Media: film}})
	var none *transfers.Unobtainable
	if err == nil || errors.As(err, &none) || strings.Contains(err.Error(), "http://") {
		t.Errorf("a portal that refuses the box: %v", err)
	}

	// And what can be asked for is given, with what the stream server wants.
	stream, err := r.saving.link(context.Background(), transfers.Job{Profile: id, Origin: transfers.Origin{Media: film}})
	if err != nil || !strings.HasSuffix(stream.URL, "/vod/film11.mp4") || stream.Headers["User-Agent"] == "" || stream.Headers["Cookie"] == "" {
		t.Errorf("a film: %+v, %v", stream, err)
	}
	stream, err = r.saving.link(context.Background(), transfers.Job{Profile: id, Kind: transfers.Live,
		Origin: transfers.Origin{Live: &transfers.Channel{ID: "201", Number: 201, Name: "Sport One", Cmd: "ffrt http://localhost/ch/201"}}})
	if err != nil || !strings.Contains(stream.URL, "/live/201") {
		t.Errorf("a channel: %v", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if _, err := r.saving.link(ctx, transfers.Job{Profile: id, Origin: transfers.Origin{Media: film}}); !errors.Is(err, context.Canceled) {
		t.Errorf("with nobody waiting: %v", err)
	}
}

func TestAFilmWhoseProfileIsGoneFailsForGood(t *testing.T) {
	r := newSavingRig(t)
	id := r.profile("00:1A:79:00:00:01")
	r.setShare("")
	film := r.named(r.items(id, map[string]string{"section": "vod"}), "Northbound")
	plan, _ := r.plan(id, map[string]any{"item": film})
	// Held up at the share, the film is still waiting when its profile goes.
	r.fake.SetStoringAsks(1000)
	other, _ := r.plan(id, map[string]any{"item": r.named(r.items(id, map[string]string{"section": "vod"}), "Salt and Iron")})
	r.want(http.StatusOK, "POST", "/api/plans/"+other+"/queue", map[string]any{}, nil)
	r.want(http.StatusOK, "POST", "/api/plans/"+plan+"/queue", map[string]any{}, nil)
	jobs := r.transfers().Jobs
	r.await(jobs[0].ID, "storing")
	r.want(http.StatusNoContent, "DELETE", "/api/profiles/"+id, nil, nil)
	r.want(http.StatusOK, "POST", "/api/transfers/"+jobs[0].ID+"/cancel", map[string]any{}, nil)

	failed := r.await(jobs[1].ID, "failed")
	if failed.Retryable || !strings.Contains(failed.Error, "no longer set up") {
		t.Errorf("failed as %+v", failed)
	}
	// Not to be tried again, it goes when the list is cleared.
	r.want(http.StatusNoContent, "POST", "/api/transfers/clear", map[string]any{}, nil)
	if jobs := r.transfers().Jobs; len(jobs) != 0 {
		t.Errorf("after clearing: %+v", jobs)
	}
}

// --- the rest ---

func TestSavingIsBehindTheLogin(t *testing.T) {
	r := newSavingRig(t, func(s *Server) { s.Password = "let me in" })
	for _, route := range []struct{ method, path string }{
		{"GET", "/api/sand"},
		{"PUT", "/api/sand"},
		{"DELETE", "/api/sand"},
		{"GET", "/api/transfers"},
		{"POST", "/api/transfers/clear"},
		{"POST", "/api/transfers/clear-failed"},
		{"POST", "/api/transfers/x/cancel"},
		{"POST", "/api/transfers/x/stop"},
		{"POST", "/api/transfers/x/retry"},
		{"DELETE", "/api/transfers/x"},
		{"POST", "/api/profiles/p/record"},
		{"POST", "/api/profiles/p/plans"},
		{"GET", "/api/plans/x"},
		{"POST", "/api/plans/x/queue"},
		{"DELETE", "/api/plans/x"},
	} {
		r.refused(http.StatusUnauthorized, "PASSWORD_REQUIRED", route.method, route.path, map[string]any{})
	}
	r.want(http.StatusNoContent, "POST", "/api/login", map[string]string{"password": "let me in"}, nil)
	r.want(http.StatusOK, "GET", "/api/sand", nil, nil)
	r.want(http.StatusOK, "GET", "/api/transfers", nil, nil)

	// With no guard given, the routes are open: a server with no password.
	mux := http.NewServeMux()
	r.saving.Routes(mux, nil)
	rec := httptest.NewRecorder()
	mux.ServeHTTP(rec, httptest.NewRequest("GET", "/api/sand", nil))
	if rec.Code != http.StatusOK {
		t.Errorf("with no guard: %d", rec.Code)
	}
}

// The routes are added to the mux the rest of the API is on: none of them
// may be one the mux cannot tell from another.
func TestSavingsRoutesSitBesideTheRest(t *testing.T) {
	r := newSavingRig(t)
	mux := http.NewServeMux()
	nothing := func(http.ResponseWriter, *http.Request) {}
	for _, pattern := range []string{
		"GET /api/info", "POST /api/login", "POST /api/logout",
		"GET /api/profiles", "POST /api/profiles", "PUT /api/profiles/{id}", "DELETE /api/profiles/{id}",
		"POST /api/profiles/{id}/open", "POST /api/profiles/{id}/ping",
		"PUT /api/profiles/{id}/kept/{key}", "DELETE /api/profiles/{id}/kept/{key}",
		"GET /api/profiles/{id}/live", "PUT /api/profiles/{id}/favourites",
		"GET /api/profiles/{id}/epg/now", "GET /api/profiles/{id}/epg/day", "GET /api/profiles/{id}/epg/grid",
		"GET /api/profiles/{id}/library/{section}/categories", "POST /api/profiles/{id}/library/items",
		"POST /api/profiles/{id}/play", "DELETE /api/streams/{id}", "GET /api/image/{token}",
		"GET /api/diagnostics", "DELETE /api/diagnostics", "/stream/", "/api/", "/",
	} {
		mux.HandleFunc(pattern, nothing)
	}
	r.saving.Routes(mux, nil)
	rec := httptest.NewRecorder()
	mux.ServeHTTP(rec, httptest.NewRequest("GET", "/api/transfers", nil))
	if rec.Code != http.StatusOK || !strings.Contains(rec.Body.String(), `"jobs"`) {
		t.Errorf("GET /api/transfers beside the rest: %d %s", rec.Code, rec.Body)
	}
}

func TestAServerThatDoesNotSaveSaysSo(t *testing.T) {
	var none *Saving
	if none.Available() {
		t.Error("no saving at all is available")
	}
	none.Close()

	r := newSavingRig(t)
	if !r.saving.Available() {
		t.Error("saving is not available")
	}
	// Closed twice is closed once.
	r.saving.Close()
	r.saving.Close()
}

func TestProfilesBeingSavedFromAreKeptAwake(t *testing.T) {
	jobs := []transfers.Job{
		{ID: "1", Profile: "a", State: transfers.Running},
		{ID: "2", Profile: "a", State: transfers.Storing},
		{ID: "3", Profile: "b", State: transfers.Queued},
		{ID: "4", Profile: "c", State: transfers.Done},
		{ID: "5", Profile: "d", State: transfers.Running},
		{ID: "6", Profile: "e", State: transfers.Failed},
	}
	var mu sync.Mutex
	touched := map[string]int{}
	ctx, cancel := context.WithCancel(context.Background())
	stopped := make(chan struct{})
	go func() {
		defer close(stopped)
		keepAwake(ctx, 5*time.Millisecond, func() []transfers.Job { return jobs }, func(profile string) {
			mu.Lock()
			touched[profile]++
			mu.Unlock()
		})
	}()
	deadline := time.Now().Add(10 * time.Second)
	for {
		mu.Lock()
		a, d := touched["a"], touched["d"]
		mu.Unlock()
		if a >= 3 && d >= 3 {
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("the profiles with a job under way were not said to be in use")
		}
		time.Sleep(time.Millisecond)
	}
	cancel()
	select {
	case <-stopped:
	case <-time.After(5 * time.Second):
		t.Fatal("it went on after it was stopped")
	}
	mu.Lock()
	defer mu.Unlock()
	// Once a round for each, however many jobs it has; and none for those
	// with nothing under way.
	if touched["a"] != touched["d"] && touched["a"] != touched["d"]+1 && touched["a"]+1 != touched["d"] {
		t.Errorf("a was told of %d times and d %d", touched["a"], touched["d"])
	}
	if len(touched) != 2 {
		t.Errorf("told of %v", touched)
	}
}

func TestWhenAJobIsShownItsTimesAreOnesAPageCanRead(t *testing.T) {
	at := time.Date(2026, 12, 21, 21, 0, 0, 123456789, time.FixedZone("east", 3600))
	data, _ := json.Marshal(viewOf(transfers.Job{ID: "j", Kind: transfers.Live, State: transfers.Running, CreatedAt: at, EndsAt: at.Add(time.Hour)}))
	text := string(data)
	for _, want := range []string{`"createdAt":"2026-12-21T20:00:00.123Z"`, `"endsAt":"2026-12-21T21:00:00.123Z"`, `"total":-1`, `"error":""`, `"retryable":false`} {
		if !strings.Contains(text, want) {
			t.Errorf("no %s in %s", want, text)
		}
	}
	if strings.Contains(text, "finishedAt") {
		t.Errorf("a time that is not set is sent: %s", text)
	}
	data, _ = json.Marshal(viewOf(transfers.Job{ID: "j", Kind: transfers.File, State: transfers.Done, CreatedAt: at, FinishedAt: at, Total: 5, Bytes: 5}))
	if text := string(data); strings.Contains(text, "endsAt") || !strings.Contains(text, `"finishedAt":"2026-12-21T20:00:00.123Z"`) || !strings.Contains(text, `"total":5`) {
		t.Errorf("a file: %s", text)
	}
}

// --- places that are not SAND's share ---

func TestAFolderOnTheServerIsSavedInto(t *testing.T) {
	r := newSavingRig(t)
	id := r.profile("00:1A:79:00:00:01")
	dir := filepath.Join(t.TempDir(), "Videos", "Cobalt")

	for _, bad := range []map[string]string{
		{"kind": "folder"},
		{"kind": "folder", "path": "Videos"},
		{"kind": "tape", "path": dir},
	} {
		r.refused(http.StatusBadRequest, "BAD_REQUEST", "PUT", "/api/sand", bad)
	}
	// One that cannot be made is not kept.
	blocked := filepath.Join(t.TempDir(), "a file")
	os.WriteFile(blocked, nil, 0o644)
	f := r.refused(http.StatusBadGateway, "SAND_FORBIDDEN", "PUT", "/api/sand", map[string]string{"kind": "folder", "path": filepath.Join(blocked, "x")})
	if !strings.Contains(f.Error, blocked) {
		t.Errorf("a folder that cannot be made: %+v", f)
	}
	var got sandSeen
	r.want(http.StatusOK, "GET", "/api/sand", nil, &got)
	if got.Configured {
		t.Fatalf("kept all the same, as %+v", got)
	}

	r.want(http.StatusOK, "PUT", "/api/sand", map[string]string{"kind": "folder", "path": dir + "/"}, &got)
	if !got.Configured || got.Kind != "folder" || got.Path != dir || got.URL != "" || got.HasPassword || got.Whole {
		t.Fatalf("the folder as set: %+v", got)
	}
	if left, err := os.ReadDir(dir); err != nil || len(left) != 0 {
		t.Errorf("trying the folder left %v: %v", left, err)
	}
	if len(r.fake.Requests()) != 0 {
		t.Error("the share was asked about a folder")
	}

	film := r.named(r.items(id, map[string]string{"section": "vod"}), "Salt and Iron")
	plan, planned := r.plan(id, map[string]any{"item": film})
	if !strings.HasPrefix(planned.Folder, filepath.ToSlash(dir)+"/") {
		t.Errorf("the plan says it goes to %q", planned.Folder)
	}
	r.want(http.StatusOK, "POST", "/api/plans/"+plan+"/queue", map[string]any{}, nil)
	job := r.transfers().Jobs[0]
	r.await(job.ID, "done")
	data, err := os.ReadFile(filepath.Join(dir, filepath.FromSlash(job.Path)))
	if err != nil || !bytes.Equal(data, r.theFilm()) {
		t.Fatalf("%d bytes in the folder: %v", len(data), err)
	}

	// It is still the folder after a restart, and is forgotten when asked.
	r.restart()
	got = sandSeen{}
	r.want(http.StatusOK, "GET", "/api/sand", nil, &got)
	if got.Kind != "folder" || got.Path != dir {
		t.Errorf("after a restart: %+v", got)
	}
	r.want(http.StatusNoContent, "DELETE", "/api/sand", nil, nil)
	got = sandSeen{}
	r.want(http.StatusOK, "GET", "/api/sand", nil, &got)
	if got.Configured || got.Kind != "" {
		t.Errorf("forgotten, it is %+v", got)
	}
}

func TestAShareThatTakesNoPartsIsKeptAndSaidToBeOne(t *testing.T) {
	r := newSavingRig(t)
	id := r.profile("00:1A:79:00:00:01")
	r.fake.SetTakesParts(false)
	var got sandSeen
	r.want(http.StatusOK, "PUT", "/api/sand", map[string]string{"url": r.sand, "password": davfake.DefaultPassword, "folder": "Cobalt"}, &got)
	if !got.Configured || got.Kind != "share" || !got.Whole {
		t.Fatalf("a plain share as set: %+v", got)
	}
	film := r.named(r.items(id, map[string]string{"section": "vod"}), "Salt and Iron")
	plan, _ := r.plan(id, map[string]any{"item": film})
	r.want(http.StatusOK, "POST", "/api/plans/"+plan+"/queue", map[string]any{}, nil)
	job := r.transfers().Jobs[0]
	r.await(job.ID, "done")
	if data, ok := r.fake.File("/Cobalt/" + job.Path); !ok || !bytes.Equal(data, r.theFilm()) {
		t.Fatalf("%d bytes on the share", len(data))
	}
	// SAND's own share is not said to be one.
	r.fake.SetTakesParts(true)
	got = sandSeen{}
	r.want(http.StatusOK, "PUT", "/api/sand", map[string]string{"url": r.sand, "password": davfake.DefaultPassword, "folder": "Cobalt"}, &got)
	if got.Whole {
		t.Errorf("SAND's share: %+v", got)
	}
}
