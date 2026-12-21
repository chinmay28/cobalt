package davfake

import (
	"bytes"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"reflect"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"
)

// The fake is held to SandHarbor's internal/davfs/partial.go: these are that
// file's rules, status for status, as its own tests state them.

type harness struct {
	t      *testing.T
	share  *Share
	server *httptest.Server
}

func newHarness(t *testing.T, o Options) *harness {
	t.Helper()
	share := New(o)
	server := httptest.NewServer(share)
	t.Cleanup(server.Close)
	return &harness{t: t, share: share, server: server}
}

type result struct {
	code   int
	header http.Header
	body   []byte
}

func (h *harness) do(method, path string, body []byte, contentRange string, password string) result {
	h.t.Helper()
	var reader io.Reader
	if body != nil {
		reader = bytes.NewReader(body)
	}
	req, err := http.NewRequest(method, h.server.URL+path, reader)
	if err != nil {
		h.t.Fatal(err)
	}
	if contentRange != "" {
		req.Header.Set("Content-Range", contentRange)
	}
	if password != "" {
		req.SetBasicAuth("anyone", password)
	}
	res, err := h.server.Client().Do(req)
	if err != nil {
		return result{code: -1}
	}
	defer res.Body.Close()
	got, _ := io.ReadAll(res.Body)
	return result{code: res.StatusCode, header: res.Header, body: got}
}

func (h *harness) ask(method, path string, body []byte, contentRange string) result {
	h.t.Helper()
	return h.do(method, path, body, contentRange, h.share.Password())
}

func size(total int64) string {
	if total < 0 {
		return "*"
	}
	return strconv.FormatInt(total, 10)
}

func (h *harness) part(path string, start int64, body []byte, total int64) result {
	h.t.Helper()
	return h.ask("PUT", path, body, fmt.Sprintf("bytes %d-%d/%s", start, start+int64(len(body))-1, size(total)))
}

func (h *harness) question(path string, total int64) result {
	h.t.Helper()
	return h.ask("PUT", path, nil, "bytes */"+size(total))
}

func (h *harness) wantOffset(what string, got result, status int, offset int64) {
	h.t.Helper()
	if got.code != status {
		h.t.Fatalf("%s = %d (%s), want %d", what, got.code, strings.TrimSpace(string(got.body)), status)
	}
	if said := got.header.Get("Upload-Offset"); said != strconv.FormatInt(offset, 10) {
		h.t.Fatalf("%s: Upload-Offset = %q, want %d", what, said, offset)
	}
}

func (h *harness) wantStatus(what string, got result, status int) {
	h.t.Helper()
	if got.code != status {
		h.t.Fatalf("%s = %d (%s), want %d", what, got.code, strings.TrimSpace(string(got.body)), status)
	}
	if said := got.header.Get("Upload-Offset"); said != "" && status != http.StatusBadGateway {
		h.t.Fatalf("%s: Upload-Offset = %q, want none", what, said)
	}
}

func payload(n int) []byte {
	b := make([]byte, n)
	for i := range b {
		b[i] = byte(i*31 + i/7)
	}
	return b
}

func TestAFileSentInPartsIsStoredWhole(t *testing.T) {
	h := newHarness(t, Options{})
	body := payload(25_000)
	total := int64(len(body))

	h.wantOffset("the first part", h.part("/dav/film.mkv", 0, body[:10_000], total), 202, 10_000)
	h.wantOffset("the second part", h.part("/dav/film.mkv", 10_000, body[10_000:20_000], total), 202, 20_000)
	if _, ok := h.share.File("/film.mkv"); ok {
		t.Fatal("a file with parts still to come is already stored")
	}
	h.wantStatus("the last part", h.part("/dav/film.mkv", 20_000, body[20_000:], total), 201)
	if got, _ := h.share.File("/film.mkv"); !bytes.Equal(got, body) {
		t.Error("the file did not come back as its parts went in")
	}
	// And it reads back over the share like any other, from any byte.
	if got := h.ask("GET", "/dav/film.mkv", nil, ""); got.code != 200 || !bytes.Equal(got.body, body) {
		t.Errorf("GET = %d, %d bytes", got.code, len(got.body))
	}
	req, _ := http.NewRequest("GET", h.server.URL+"/dav/film.mkv", nil)
	req.SetBasicAuth("x", h.share.Password())
	req.Header.Set("Range", "bytes=24990-")
	res, err := h.server.Client().Do(req)
	if err != nil {
		t.Fatal(err)
	}
	tail, _ := io.ReadAll(res.Body)
	res.Body.Close()
	if res.StatusCode != 206 || !bytes.Equal(tail, body[24_990:]) {
		t.Errorf("a ranged GET = %d, %d bytes", res.StatusCode, len(tail))
	}
	if !reflect.DeepEqual(h.share.Stored(), []string{"/film.mkv"}) {
		t.Errorf("stored: %v", h.share.Stored())
	}
}

func TestAFileSentInPartsReplacesOnlyOnceWhole(t *testing.T) {
	h := newHarness(t, Options{})
	original := payload(5000)
	h.share.Put("/keep.bin", original)
	replacement := bytes.Repeat([]byte("new "), 500)

	h.wantOffset("the first part", h.part("/dav/keep.bin", 0, replacement[:1500], 2000), 202, 1500)
	if got, _ := h.share.File("/keep.bin"); !bytes.Equal(got, original) {
		t.Fatal("a part changed the file before the rest of it arrived")
	}
	// 204, not 201: it replaced a file.
	h.wantStatus("the last part", h.part("/dav/keep.bin", 1500, replacement[1500:], 2000), 204)
	if got, _ := h.share.File("/keep.bin"); !bytes.Equal(got, replacement) {
		t.Error("the file was not replaced")
	}
}

func TestAFileOfUnknownLengthEndsWithTheQuestion(t *testing.T) {
	h := newHarness(t, Options{})
	body := payload(900)
	h.wantOffset("the first part", h.part("/dav/live.ts", 0, body[:400], -1), 202, 400)
	h.wantOffset("the second part", h.part("/dav/live.ts", 400, body[400:], -1), 202, 900)
	h.wantOffset("the open question", h.question("/dav/live.ts", -1), 202, 900)
	h.wantStatus("the question that names the length", h.question("/dav/live.ts", 900), 201)
	if got, _ := h.share.File("/live.ts"); !bytes.Equal(got, body) {
		t.Error("the recording did not come back as it went in")
	}
}

func TestTheQuestionSaysHowFarAFileHasGot(t *testing.T) {
	h := newHarness(t, Options{})
	body := payload(3000)
	h.wantOffset("before anything", h.question("/dav/a.bin", 3000), 202, 0)
	h.part("/dav/a.bin", 0, body[:1000], 3000)
	h.wantOffset("part-way", h.question("/dav/a.bin", 3000), 202, 1000)
	h.wantOffset("part-way, length not said", h.question("/dav/a.bin", -1), 202, 1000)
	// More is here than the file is now said to hold.
	h.wantOffset("a shorter length", h.question("/dav/a.bin", 500), 409, 1000)
	h.part("/dav/a.bin", 1000, body[1000:], 3000)
	// Stored: a file of the length named is the sender's file; another length is not.
	h.wantStatus("once stored", h.question("/dav/a.bin", 3000), 204)
	h.wantOffset("another length", h.question("/dav/a.bin", 2999), 202, 0)
	h.wantOffset("no length", h.question("/dav/a.bin", -1), 202, 0)
	// A question carries no body.
	h.wantStatus("a question with a body", h.ask("PUT", "/dav/a.bin", []byte("x"), "bytes */3000"), 400)
}

func TestAPartOutOfPlaceIsAnsweredWithWhereTheFileIs(t *testing.T) {
	h := newHarness(t, Options{})
	body := payload(3000)
	h.wantOffset("a part with no beginning", h.part("/dav/a.bin", 1000, body[1000:2000], 3000), 409, 0)
	h.part("/dav/a.bin", 0, body[:1000], 3000)
	h.wantOffset("a part too far on", h.part("/dav/a.bin", 2000, body[2000:], 3000), 409, 1000)
	h.wantOffset("a part sent twice", h.part("/dav/a.bin", 500, body[500:1000], 3000), 409, 1000)
	h.wantOffset("the part in place", h.part("/dav/a.bin", 1000, body[1000:2000], 3000), 202, 2000)
	// A part at 0 begins the file again, whatever had arrived.
	h.wantOffset("a part at 0", h.part("/dav/a.bin", 0, body[:10], 3000), 202, 10)
}

func TestAPartCutOffIsDiscarded(t *testing.T) {
	h := newHarness(t, Options{})
	body := payload(3000)
	h.part("/dav/a.bin", 0, body[:1000], 3000)

	h.share.Fail(Discard)
	h.wantOffset("a discarded part", h.part("/dav/a.bin", 1000, body[1000:2000], 3000), 400, 1000)
	h.share.Fail(Drop, LoseAnswer)
	if got := h.part("/dav/a.bin", 1000, body[1000:2000], 3000); got.code != -1 {
		t.Fatalf("a dropped part was answered %d", got.code)
	}
	h.wantOffset("after the drop", h.question("/dav/a.bin", 3000), 202, 1000)
	if got := h.part("/dav/a.bin", 1000, body[1000:2000], 3000); got.code != -1 {
		t.Fatalf("a part whose answer is lost was answered %d", got.code)
	}
	// It landed all the same.
	h.wantOffset("after the lost answer", h.question("/dav/a.bin", 3000), 202, 2000)

	// The length cannot change.
	h.wantOffset("another length", h.part("/dav/a.bin", 2000, body[2000:2500], 2500), 400, 2000)
	// A body that is not the length its range covers.
	req, _ := http.NewRequest("PUT", h.server.URL+"/dav/a.bin", bytes.NewReader(body[:10]))
	req.Header.Set("Content-Range", "bytes 2000-2999/3000")
	req.SetBasicAuth("x", h.share.Password())
	res, err := h.server.Client().Do(req)
	if err != nil {
		t.Fatal(err)
	}
	res.Body.Close()
	if res.StatusCode != 400 || res.Header.Get("Upload-Offset") != "" {
		t.Errorf("a short body = %d, offset %q", res.StatusCode, res.Header.Get("Upload-Offset"))
	}
	if n, _ := h.share.Arrived("/a.bin"); n != 2000 {
		t.Errorf("%d bytes are held, want 2000", n)
	}
	if got := h.share.PartSizes("/a.bin"); !reflect.DeepEqual(got, []int64{1000, 1000, 1000, 1000, 500, 10}) {
		t.Errorf("parts seen: %v", got)
	}
}

func TestContentRangeIsRead(t *testing.T) {
	for header, want := range map[string]contentRange{
		"bytes 0-99/1000":   {start: 0, length: 100, total: 1000},
		"bytes 100-999/*":   {start: 100, length: 900, total: -1},
		"bytes */1000":      {total: 1000, query: true},
		"bytes */*":         {total: -1, query: true},
		" bytes 5-5/6 ":     {start: 5, length: 1, total: 6},
		"bytes 0-0/1":       {start: 0, length: 1, total: 1},
		"bytes */0":         {total: 0, query: true},
		"bytes 10-19/ 20":   {},
		"bytes 0-99/100000": {start: 0, length: 100, total: 100000},
	} {
		got, err := parseContentRange(header)
		if header == "bytes 10-19/ 20" {
			if err == nil {
				t.Errorf("%q was read as %+v", header, got)
			}
			continue
		}
		if err != nil || got != want {
			t.Errorf("%q = %+v, %v; want %+v", header, got, err, want)
		}
	}
	for _, header := range []string{
		"", "0-99/1000", "bytes 0-99", "bytes 99-0/1000", "bytes 0-1000/1000", "bytes -5/10", "bytes a-b/c",
		"bytes 0-9/-1", "items 0-9/10", "bytes 0-9/10/11",
	} {
		if got, err := parseContentRange(header); err == nil {
			t.Errorf("%q was read as %+v", header, got)
		}
	}
	h := newHarness(t, Options{})
	h.wantStatus("a range that makes no sense", h.ask("PUT", "/dav/a.bin", []byte("x"), "bytes 9-0/10"), 400)
}

func TestAPartIsRefusedWhereAPutWouldBe(t *testing.T) {
	h := newHarness(t, Options{MaxPartSize: 1000})
	body := payload(2000)

	h.wantStatus("no password", h.do("PUT", "/dav/a.bin", body[:10], "bytes 0-9/10", ""), 401)
	got := h.do("PUT", "/dav/a.bin", body[:10], "bytes 0-9/10", "guess")
	h.wantStatus("a wrong password", got, 401)
	if !strings.Contains(got.header.Get("WWW-Authenticate"), "Basic") {
		t.Error("401 does not ask for a password")
	}
	h.wantStatus("off the share", h.ask("PUT", "/files/a.bin", body[:10], "bytes 0-9/10"), 404)

	// 409 without Upload-Offset: the folder is not there.
	h.wantStatus("into no folder", h.part("/dav/Nowhere/a.bin", 0, body[:10], 10), 409)
	h.wantStatus("into no folder, asked", h.question("/dav/Nowhere/a.bin", 10), 409)
	h.wantStatus("making the folder", h.ask("MKCOL", "/dav/Films", nil, ""), 201)
	h.wantStatus("making it again", h.ask("MKCOL", "/dav/Films", nil, ""), 405)
	h.wantStatus("making one inside nothing", h.ask("MKCOL", "/dav/A/B", nil, ""), 409)
	h.wantStatus("onto a folder", h.part("/dav/Films", 0, body[:10], 10), 405)
	h.wantStatus("onto the share itself", h.part("/dav/", 0, body[:10], 10), 405)
	h.wantOffset("into the folder", h.part("/dav/Films/a.bin", 0, body[:10], 20), 202, 10)

	// One part may hold so much.
	h.wantStatus("a part too large", h.part("/dav/big.bin", 0, body[:1001], 5000), 413)
	h.wantOffset("a part as large as may be", h.part("/dav/big.bin", 0, body[:1000], 5000), 202, 1000)

	// And one file so much.
	h.share.SetUploadLimit(1500)
	h.wantStatus("a file too large", h.part("/dav/huge.bin", 0, body[:10], 1501), 413)
	h.wantStatus("a file too large, asked", h.question("/dav/huge.bin", 1501), 413)
	h.wantOffset("a file of no length yet", h.part("/dav/huge.bin", 0, body[:1000], -1), 202, 1000)
	h.wantStatus("which then grows too large", h.part("/dav/huge.bin", 1000, body[1000:1501], -1), 413)
	h.share.SetUploadLimit(0)

	h.share.SetTakesParts(false)
	h.wantStatus("a share that takes no parts", h.part("/dav/a.bin", 0, body[:10], 10), 400)
	h.wantStatus("an unknown method", h.ask("PATCH", "/dav/a.bin", nil, ""), 405)
}

func TestDeleteGivesAnUploadUp(t *testing.T) {
	h := newHarness(t, Options{})
	body := payload(100)
	h.part("/dav/a.bin", 0, body[:40], 100)
	h.wantStatus("giving it up", h.ask("DELETE", "/dav/a.bin", nil, ""), 204)
	if _, ok := h.share.Arrived("/a.bin"); ok {
		t.Fatal("the upload is still there")
	}
	h.wantOffset("afterwards", h.question("/dav/a.bin", 100), 202, 0)
	h.wantStatus("nothing to delete", h.ask("DELETE", "/dav/a.bin", nil, ""), 404)

	// A stored file, and a folder with what it holds.
	h.share.Put("/Films/Old/b.bin", body)
	h.part("/dav/Films/c.bin", 0, body[:40], 100)
	h.wantStatus("a stored file", h.ask("DELETE", "/dav/Films/Old/b.bin", nil, ""), 204)
	h.share.Put("/Films/Old/b.bin", body)
	h.wantStatus("a folder", h.ask("DELETE", "/dav/Films", nil, ""), 204)
	if h.share.HasFolder("/Films") || h.share.HasFolder("/Films/Old") || len(h.share.Stored()) != 0 || h.share.Used() != 0 {
		t.Errorf("left behind: %v, %d bytes", h.share.Stored(), h.share.Used())
	}
	h.wantStatus("the share itself", h.ask("DELETE", "/dav/", nil, ""), 404)
}

func TestOptionsSaysPartsAreTaken(t *testing.T) {
	h := newHarness(t, Options{})
	got := h.ask("OPTIONS", "/dav/", nil, "")
	if got.code != 200 || got.header.Get("DAV") == "" || got.header.Get("Upload-Parts") != "max-size=67108864" {
		t.Errorf("OPTIONS = %d, DAV %q, Upload-Parts %q", got.code, got.header.Get("DAV"), got.header.Get("Upload-Parts"))
	}
	h.wantStatus("without the password", h.do("OPTIONS", "/dav/", nil, "", ""), 401)
	h.share.SetTakesParts(false)
	if got := h.ask("OPTIONS", "/dav/", nil, ""); got.header.Get("DAV") == "" || got.header.Get("Upload-Parts") != "" {
		t.Errorf("a share that takes no parts says %q", got.header.Get("Upload-Parts"))
	}
	h.share.SetDAV(false)
	if got := h.ask("OPTIONS", "/dav/", nil, ""); got.header.Get("DAV") != "" {
		t.Error("a server that is not WebDAV says it is")
	}
}

func TestAFileBeingStoredIsAllThereUntilItIs(t *testing.T) {
	h := newHarness(t, Options{})
	body := payload(100)
	h.share.SetStoringAsks(2)
	got := h.part("/dav/a.bin", 0, body, 100)
	h.wantOffset("the last part", got, 202, 100)
	if got.header.Get("Retry-After") == "" {
		t.Error("no Retry-After on a file being stored")
	}
	// Every byte arrived: the sender starting again has only not heard so yet.
	h.wantOffset("starting again meanwhile", h.part("/dav/a.bin", 0, body[:10], 100), 409, 100)
	h.wantOffset("asking", h.question("/dav/a.bin", 100), 202, 100)
	h.wantStatus("asking again", h.question("/dav/a.bin", 100), 201)

	// A storing that fails leaves the upload whole, to be asked after again.
	h.share.SetStoreFailures(1)
	failed := h.part("/dav/b.bin", 0, body, 100)
	h.wantOffset("a failed storing", failed, 502, 100)
	if !strings.Contains(string(failed.body), "storing b.bin") {
		t.Errorf("502 says %q", failed.body)
	}
	h.wantStatus("asked again", h.question("/dav/b.bin", 100), 201)
	if got, _ := h.share.File("/b.bin"); !bytes.Equal(got, body) {
		t.Error("the file stored is not what was sent")
	}
}

func TestOnlySoManyFilesArriveAtOnceAndIdleOnesAreSwept(t *testing.T) {
	now := time.Unix(1_800_000_000, 0)
	var mu sync.Mutex
	clock := func() time.Time {
		mu.Lock()
		defer mu.Unlock()
		return now
	}
	h := newHarness(t, Options{MaxUploads: 2, Now: clock})
	h.wantOffset("one", h.part("/dav/1.bin", 0, []byte("a"), 9), 202, 1)
	h.wantOffset("two", h.part("/dav/2.bin", 0, []byte("a"), 9), 202, 1)
	h.wantStatus("three", h.part("/dav/3.bin", 0, []byte("a"), 9), 429)
	// Beginning one of them again is not one more.
	h.wantOffset("one again", h.part("/dav/1.bin", 0, []byte("ab"), 9), 202, 2)

	mu.Lock()
	now = now.Add(31 * time.Minute)
	mu.Unlock()
	h.wantOffset("three, once the others are given up on", h.part("/dav/3.bin", 0, []byte("a"), 9), 202, 1)
	if _, ok := h.share.Arrived("/1.bin"); ok {
		t.Error("an upload nobody came back for is still held")
	}
}

func TestAShareHoldsOnlySoMuch(t *testing.T) {
	h := newHarness(t, Options{Capacity: 1000})
	body := payload(1000)
	h.wantOffset("the first part", h.part("/dav/a.bin", 0, body[:600], -1), 202, 600)
	h.wantStatus("a part that does not fit", h.part("/dav/a.bin", 600, body[:401], -1), 507)
	h.wantOffset("it is where it was", h.question("/dav/a.bin", -1), 202, 600)
	h.wantOffset("a part that just fits", h.part("/dav/a.bin", 600, body[600:], -1), 202, 1000)
	h.wantStatus("storing it", h.question("/dav/a.bin", 1000), 201)
	if h.share.Used() != 1000 {
		t.Errorf("%d bytes held, want 1000", h.share.Used())
	}
	h.wantStatus("another file", h.part("/dav/b.bin", 0, body[:1], -1), 507)
	// Replacing a file needs room for both until the new one is whole.
	h.wantStatus("giving the first up", h.ask("DELETE", "/dav/a.bin", nil, ""), 204)
	h.wantStatus("then there is room", h.part("/dav/b.bin", 0, body[:1], 1), 201)
}

func TestTheShareTakesManySendersAtOnce(t *testing.T) {
	h := newHarness(t, Options{})
	var wg sync.WaitGroup
	for i := 0; i < 6; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			path := fmt.Sprintf("/dav/%d.bin", i)
			body := payload(4000 + i)
			for at := 0; at < len(body); at += 500 {
				end := min(at+500, len(body))
				got := h.part(path, int64(at), body[at:end], int64(len(body)))
				if got.code != 202 && got.code != 201 {
					t.Errorf("%s at %d = %d", path, at, got.code)
					return
				}
				h.share.Requests()
				h.share.Used()
			}
			if got, _ := h.share.File(fmt.Sprintf("/%d.bin", i)); !bytes.Equal(got, body) {
				t.Errorf("%s did not come back as it went in", path)
			}
		}(i)
	}
	wg.Wait()
	if len(h.share.Stored()) != 6 {
		t.Errorf("stored: %v", h.share.Stored())
	}
}

func TestAnAddressIsWrittenAsItWouldBeTyped(t *testing.T) {
	for folder, want := range map[string]string{
		"":              "http://127.0.0.1:1/dav/",
		"Cobalt":        "http://127.0.0.1:1/dav/Cobalt/",
		"/Films/Cobalt": "http://127.0.0.1:1/dav/Films/Cobalt/",
	} {
		if got := URL("http://127.0.0.1:1/", folder); got != want {
			t.Errorf("URL(%q) = %q, want %q", folder, got, want)
		}
	}
}
