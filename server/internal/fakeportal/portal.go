// Package fakeportal is a Stalker portal and its stream server, to test
// against and to try the app with (cobalt serve --demo).
//
// It is the portal the Android app's walkthrough tests run against
// (app/src/test/.../FakePortalServer.kt), in Go: a handful of channels in five
// genres, with a guide around the time now, a full day's guide for any day
// and every channel's next few hours at once, catch-up on the news channels,
// favourites kept as a real portal keeps them, and a video club whose films
// have posters. The MAC BlockedMAC is turned away, as an unregistered box
// would be.
//
// Unlike that one, its stream server sends pictures: the news channels as HLS,
// the rest as a transport stream that goes on, films as an MP4 read from any
// byte. It is as particular as a real one: it wants a MAG box's User-Agent and
// cookie, and a channel's link may be opened once.
package fakeportal

import (
	"bytes"
	"fmt"
	"image"
	"image/color"
	"image/png"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"
)

// BlockedMAC is a MAC the portal does not know.
const BlockedMAC = "00:1A:79:00:00:99"

// Path is where the portal's API lives; the address to give a profile is the
// server's own with "/stalker_portal/c/".
const Path = "/stalker_portal/server/load.php"

// Portal is the fake portal: an http.Handler. Its exported fields may be set
// before it serves.
type Portal struct {
	// WholeGuide says whether the portal sends every channel's guide at once;
	// off, as on a portal that has only now and next.
	WholeGuide bool
	// Now is the portal's clock; time.Now when nil.
	Now func() time.Time
	// Pace is how fast a channel is sent, as a multiple of the speed it plays
	// at; 1 when zero. Tests that only count bytes turn it up.
	Pace float64

	mu         sync.Mutex
	favourites []string
	tokens     int
	used       map[string]bool
	asked      []url.Values
	loop       *tsLoop
}

// New is a portal with one favourite channel, as the Android app's has.
func New() *Portal {
	return &Portal{WholeGuide: true, favourites: []string{"201"}, used: map[string]bool{}, loop: newTSLoop(channelClip)}
}

// Favourites is the favourite channel ids, as the portal holds them.
func (p *Portal) Favourites() []string {
	p.mu.Lock()
	defer p.mu.Unlock()
	return append([]string(nil), p.favourites...)
}

// Asked is every API call the portal has been sent, oldest first.
func (p *Portal) Asked() []url.Values {
	p.mu.Lock()
	defer p.mu.Unlock()
	return append([]url.Values(nil), p.asked...)
}

func (p *Portal) now() time.Time {
	if p.Now != nil {
		return p.Now()
	}
	return time.Now()
}

type channel struct {
	number int
	name   string
	genre  string
}

var channels = []channel{
	{101, "Harbour News 24", "1"},
	{102, "World Report", "1"},
	{103, "Business Today", "1"},
	{201, "Sport One", "2"},
	{202, "Sport Two HD", "2"},
	{203, "Motor Racing", "2"},
	{301, "Classic Cinema", "3"},
	{302, "Premiere Films", "3"},
	{401, "Cartoon Coast", "4"},
	{501, "Dune FM Live", "5"},
}

// A film, and the category a search finds it in: every category lists every
// film, but a search of one looks only through its own, as a real portal's does.
type film struct{ id, name, year, category string }

var films = []film{
	{"11", "The Long Harbour", "2019", "7"},
	{"12", "Salt and Iron", "2017", "7"},
	{"130", "A Lantern at Sea", "2022", "8"},
	{"14", "Northbound", "2015", "8"},
}

// seriesCategory is the category a search finds the series in.
const seriesCategory = "7"

type show struct{ title, descr string }

var day = []show{
	{"Morning Bulletin", "The night's news, and the weather on the coast."},
	{"The Harbour Report", "Ships in, ships out, and the people who work the quays."},
	{"Market Watch", "Prices at the fish market and beyond."},
	{"World at One", "The day's news from around the world."},
	{"Coast Weather", "Wind, tide and swell for the week ahead."},
	{"Evening Edition", "The day's stories, told at length."},
}

// shows is what is on now, and next, by a channel's number.
var shows = []struct{ now, descr, next string }{
	{"Evening Bulletin", "The day's headlines, with weather from the coast.", "Late Debate"},
	{"Match of the Week", "Highlights and analysis from the weekend's fixtures.", "Goals Round-up"},
	{"The Lighthouse Keeper", "A keeper and his daughter weather a long winter on a rock in the sea.", "Night Feature"},
	{"Market Close", "Prices, trades and the stories behind them.", "Global Markets"},
}

func (p *Portal) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	switch path := r.URL.Path; {
	case strings.HasPrefix(path, "/posters/"):
		poster(w, path)
	case strings.HasPrefix(path, "/live/"), strings.HasPrefix(path, "/vod/"), strings.HasPrefix(path, "/archive/"),
		strings.HasPrefix(path, "/radio/"):
		p.stream(w, r)
	case path == Path:
		p.api(w, r)
	default:
		http.NotFound(w, r)
	}
}

// origin is the portal's own address, as the caller reached it.
func origin(r *http.Request) string {
	scheme := "http"
	if r.TLS != nil {
		scheme = "https"
	}
	return scheme + "://" + r.Host
}

func (p *Portal) api(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	p.mu.Lock()
	p.asked = append(p.asked, q)
	p.mu.Unlock()

	here := origin(r)
	blocked := strings.Contains(r.Header.Get("Cookie"), strings.ReplaceAll(BlockedMAC, ":", "%3A"))
	typ, action := q.Get("type"), q.Get("action")
	var body string
	switch {
	case typ == "vod" || typ == "series":
		body = p.vod(q, here)
	case typ == "radio" && action == "get_ordered_list":
		body = radio(q, here)
	case action == "get_ordered_list":
		// A module this portal does not run: nothing in it.
		body = `{"js":{"total_items":0,"max_page_items":14,"data":[]}}`
	case typ == "tv_archive":
		body = fmt.Sprintf(`{"js":{"cmd":"ffmpeg %s/archive/programme.mp4"}}`, here)
	case typ == "epg":
		body = p.day(q)
	case action == "handshake":
		body = `{"js":{"token":"T1"}}`
	case action == "get_profile":
		body = `{"js":{"id":"1","status":0,"watchdog_timeout":120}}`
		if blocked {
			body = `{"js":{"id":null,"status":1,"block_msg":"blocked"}}`
		}
	case action == "get_genres":
		body = `{"js":[{"id":"*","title":"All"},{"id":"1","title":"News"},{"id":"2","title":"Sports"},{"id":"3","title":"Films"},{"id":"4","title":"Kids"},{"id":"5","title":"Music"}]}`
	case action == "get_all_channels":
		body = allChannels()
	case action == "get_short_epg":
		body = p.shortEPG(q.Get("ch_id"))
	case action == "get_epg_info":
		if !p.WholeGuide {
			http.Error(w, "no such action", http.StatusBadRequest)
			return
		}
		hours, err := strconv.Atoi(q.Get("period"))
		if err != nil {
			hours = 3
		}
		body = p.epgInfo(hours)
	case action == "create_link":
		body = p.channelLink(q.Get("cmd"), here)
	case action == "get_events":
		body = `{"js":{"data":{}}}`
	case action == "get_fav_ids":
		body = `{"js":[` + strings.Join(p.Favourites(), ",") + `]}`
	case action == "set_fav":
		var ids []string
		for _, id := range strings.Split(q.Get("fav_ch"), ",") {
			if strings.TrimSpace(id) != "" {
				ids = append(ids, id)
			}
		}
		p.mu.Lock()
		p.favourites = ids
		p.mu.Unlock()
		body = `{"js":true}`
	case action == "get_main_info":
		body = `{"js":{"phone":"Gold, 2 screens","end_date":"2027-06-30 23:59:59"}}`
	default:
		http.Error(w, "no such action", http.StatusBadRequest)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	fmt.Fprint(w, body)
}

func allChannels() string {
	var data []string
	for _, c := range channels {
		archive := ""
		if c.genre == "1" {
			archive = `,"tv_archive":"1","tv_archive_duration":"72"`
		}
		data = append(data, fmt.Sprintf(`{"id":"%d","number":"%d","name":"%s","cmd":"ffmpeg http://localhost/ch/%d","tv_genre_id":"%s"%s}`,
			c.number, c.number, c.name, c.number, c.genre, archive))
	}
	return fmt.Sprintf(`{"js":{"total_items":%d,"data":[%s]}}`, len(channels), strings.Join(data, ","))
}

// channelLink is a channel's link: the news channels as HLS, the rest as a
// transport stream, behind a token that opens once.
func (p *Portal) channelLink(cmd, here string) string {
	number := cmd[strings.LastIndexByte(cmd, '/')+1:]
	p.mu.Lock()
	p.tokens++
	token := p.tokens
	p.mu.Unlock()
	for _, c := range channels {
		if strconv.Itoa(c.number) == number && c.genre == "1" {
			return fmt.Sprintf(`{"js":{"cmd":"ffmpeg %s/live/%s/index.m3u8?play_token=%d"}}`, here, number, token)
		}
	}
	return fmt.Sprintf(`{"js":{"cmd":"ffmpeg %s/live/%s?play_token=%d"}}`, here, number, token)
}

// hash is a small number that is a string's own, the same every run.
func hash(s string) int {
	h := 0
	for _, c := range s {
		h = (h*31 + int(c)) & 0x7fffffff
	}
	return h
}

func (p *Portal) shortEPG(channelID string) string {
	now := p.now().Unix()
	start := now - int64(hash(channelID)%40+5)*60
	n, _ := strconv.Atoi(channelID)
	s := shows[n%len(shows)]
	return fmt.Sprintf(`{"js":[
		{"name":"%s","descr":"%s","start_timestamp":%d,"stop_timestamp":%d},
		{"name":"%s","start_timestamp":%d,"stop_timestamp":%d}]}`,
		s.now, s.descr, start, start+3600, s.next, start+3600, start+5400)
}

// epgInfo is every channel's programmes from the one on now to hours ahead:
// the same two that now-and-next gives, then the day's, of mixed lengths.
func (p *Portal) epgInfo(hours int) string {
	now := p.now().Unix()
	until := now + int64(hours)*3600
	var byChannel []string
	for _, c := range channels {
		id := strconv.Itoa(c.number)
		s := shows[c.number%len(shows)]
		at := now - int64(hash(id)%40+5)*60
		var list []string
		add := func(title, descr string, seconds int64) {
			list = append(list, fmt.Sprintf(`{"id":"%s-%d","name":"%s","descr":"%s","start_timestamp":%d,"stop_timestamp":%d}`,
				id, at, title, descr, at, at+seconds))
			at += seconds
		}
		add(s.now, s.descr, 3600)
		add(s.next, "", 1800)
		for n := c.number; at < until; n++ {
			d := day[n%len(day)]
			add(d.title, d.descr, []int64{1800, 3600, 2700, 5400}[(n+1)%4])
		}
		byChannel = append(byChannel, fmt.Sprintf(`"%s":[%s]`, id, strings.Join(list, ",")))
	}
	return `{"js":{"data":{` + strings.Join(byChannel, ",") + `}}}`
}

// day is a day of the guide, a page at a time: hour-long programmes from
// midnight, the past ones kept for catch-up on the news channels.
func (p *Portal) day(q url.Values) string {
	id := q.Get("ch_id")
	date, err := time.ParseInLocation("2006-01-02", q.Get("date"), p.now().Location())
	if err != nil {
		date = p.now()
	}
	page, _ := strconv.Atoi(q.Get("p"))
	if page < 1 {
		page = 1
	}
	midnight := time.Date(date.Year(), date.Month(), date.Day(), 0, 0, 0, 0, p.now().Location()).Unix()
	now := p.now().Unix()
	kept := false
	for _, c := range channels {
		kept = kept || (strconv.Itoa(c.number) == id && c.genre == "1")
	}
	var all []string
	for h := 0; h < 24; h++ {
		start := midnight + int64(h)*3600
		d := day[(h+len(id))%len(day)]
		archived := 0
		if kept && start+3600 <= now {
			archived = 1
		}
		all = append(all, fmt.Sprintf(`{"id":"%s-%s-%d","name":"%s","descr":"%s","start_timestamp":%d,"stop_timestamp":%d,"mark_archive":%d}`,
			id, date.Format("2006-01-02"), h, d.title, d.descr, start, start+3600, archived))
	}
	const size = 10
	from := min((page-1)*size, len(all))
	to := min(from+size, len(all))
	return fmt.Sprintf(`{"js":{"total_items":%d,"max_page_items":%d,"cur_page":%d,"data":[%s]}}`,
		len(all), size, page, strings.Join(all[from:to], ","))
}

// stations are the radio: each station's cmd is its stream, as radio is on a
// real portal, with no link to ask for.
var stations = []string{"Dune FM", "Harbour Radio", "Night Tide Jazz"}

func radio(q url.Values, here string) string {
	var data []string
	if page, _ := strconv.Atoi(q.Get("p")); page <= 1 {
		for i, name := range stations {
			data = append(data, fmt.Sprintf(`{"id":"%d","name":"%s","number":"%d","cmd":"ffmpeg %s/radio/%d"}`, 700+i, name, i+1, here, i+1))
		}
	}
	return fmt.Sprintf(`{"js":{"total_items":%d,"max_page_items":14,"data":[%s]}}`, len(stations), strings.Join(data, ","))
}

// vod is a video club: two categories, films in one, and a series with
// seasons and episodes.
func (p *Portal) vod(q url.Values, here string) string {
	posterURL := func(id string) string { return here + "/posters/" + id + ".png" }
	switch q.Get("action") {
	case "get_categories":
		return `{"js":[{"id":"*","title":"All"},{"id":"7","title":"Drama"},{"id":"8","title":"Comedy"}]}`
	case "create_link":
		// Each title is a file of its own name: "film11", "ep3-2".
		name := lettersAndDigits(q.Get("cmd")[strings.LastIndexByte(q.Get("cmd"), '/')+1:])
		if name == "" {
			name = "film"
		}
		if s := q.Get("series"); s != "" && s != "0" {
			name += "-" + s
		}
		return fmt.Sprintf(`{"js":{"cmd":"ffmpeg %s/vod/%s.mp4"}}`, here, name)
	}
	page, _ := strconv.Atoi(q.Get("p"))
	movie := q.Get("movie_id")
	if movie == "0" {
		movie = ""
	}
	season := q.Get("season_id")
	if season == "0" {
		season = ""
	}
	series := `{"id":"90","name":"Harbour Lights","is_series":1,"year":"2021","genres_str":"Drama series","description":"Six lives around one harbour.","screenshot_uri":"` + posterURL("90") + `"}`
	if search := strings.ToLower(q.Get("search")); search != "" && movie == "" {
		var found []string
		category := q.Get("category")
		in := func(c string) bool { return category == "" || category == "*" || category == c }
		if q.Get("type") == "series" {
			if strings.Contains("harbour lights", search) && in(seriesCategory) {
				found = append(found, series)
			}
		} else {
			for _, f := range films {
				if strings.Contains(strings.ToLower(f.name), search) && in(f.category) {
					found = append(found, fmt.Sprintf(`{"id":"%s","name":"%s","year":"%s","cmd":"film%s","screenshot_uri":"%s"}`,
						f.id, f.name, f.year, f.id, posterURL(f.id)))
				}
			}
		}
		return fmt.Sprintf(`{"js":{"total_items":%d,"max_page_items":14,"data":[%s]}}`, len(found), strings.Join(found, ","))
	}
	var data []string
	switch {
	case page > 1:
	case season != "":
		for i := 1; i <= 4; i++ {
			data = append(data, fmt.Sprintf(`{"id":"%s-e%d","name":"Episode %d","is_episode":1,"cmd":"ep%d"}`, season, i, i, i))
		}
	case movie != "":
		for i := 1; i <= 2; i++ {
			data = append(data, fmt.Sprintf(`{"id":"%s:%d","name":"Season %d","is_season":1}`, movie, i, i))
		}
	default:
		if q.Get("type") != "series" {
			for _, f := range films {
				data = append(data, fmt.Sprintf(`{"id":"%s","name":"%s","year":"%s","time":"%d","rating_imdb":"7.%d","genres_str":"Drama","description":"%s: a story told on the coast.","cmd":"film%s","screenshot_uri":"%s"}`,
					f.id, f.name, f.year, 90+len(f.id)*7, len(f.id), f.name, f.id, posterURL(f.id)))
			}
		}
		data = append(data, series)
	}
	return fmt.Sprintf(`{"js":{"total_items":%d,"max_page_items":14,"data":[%s]}}`, len(films)+1, strings.Join(data, ","))
}

func lettersAndDigits(s string) string {
	var b strings.Builder
	for _, c := range s {
		if c >= '0' && c <= '9' || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' {
			b.WriteRune(c)
		}
	}
	return b.String()
}

// poster draws a picture for whatever path names: a sky, a sun and a sea, in
// colours that are the title's own. No words: the title is under it.
func poster(w http.ResponseWriter, path string) {
	name := path[strings.LastIndexByte(path, '/')+1:]
	name, _, _ = strings.Cut(name, ".")
	seed := 0
	for _, c := range name {
		seed += int(c) * 7
	}
	w.Header().Set("Content-Type", "image/png")
	w.Header().Set("Cache-Control", "max-age=3600")
	w.Write(PosterPNG(seed))
}

// PosterPNG is a 240×360 picture for seed, as a PNG.
func PosterPNG(seed int) []byte {
	const w, h = 240, 360
	hue := float64(seed%100) / 100
	skyTop := hsv(hue, 0.55, 0.32)
	skyLow := hsv(frac(hue+0.08), 0.6, 0.78)
	sunColour := hsv(frac(hue+0.5), 0.35, 1)
	seaTop := hsv(frac(hue+0.58), 0.7, 0.36)
	seaLow := hsv(frac(hue+0.62), 0.8, 0.12)
	horizon := h * 6 / 10
	sun := 54 + seed%40
	sunX := w/2 + (seed%60 - 30)
	sunY := h * 34 / 100
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	for y := 0; y < h; y++ {
		glintFrom, glintTo := -1, -1
		for i := 0; i < 6; i++ {
			if top := horizon + 22 + i*20; y >= top && y < top+3 {
				glintFrom = 20 + (seed*(i+3))%90
				glintTo = glintFrom + 70 + (seed*(i+1))%80
			}
		}
		for x := 0; x < w; x++ {
			var c color.RGBA
			if y < horizon {
				dx, dy := x-sunX, y-sunY
				if dx*dx+dy*dy <= sun*sun {
					c = sunColour
				} else {
					c = mix(skyTop, skyLow, float64(y)/float64(horizon))
				}
			} else {
				c = mix(seaTop, seaLow, float64(y-horizon)/float64(h-horizon))
			}
			if x >= glintFrom && x < glintTo {
				c = mix(c, color.RGBA{255, 255, 255, 255}, 0.18)
			}
			img.SetRGBA(x, y, c)
		}
	}
	var out bytes.Buffer
	png.Encode(&out, img)
	return out.Bytes()
}

func frac(f float64) float64 { return f - float64(int(f)) }

func hsv(h, s, v float64) color.RGBA {
	i := int(h * 6)
	f := h*6 - float64(i)
	p, q, t := v*(1-s), v*(1-f*s), v*(1-(1-f)*s)
	var r, g, b float64
	switch i % 6 {
	case 0:
		r, g, b = v, t, p
	case 1:
		r, g, b = q, v, p
	case 2:
		r, g, b = p, v, t
	case 3:
		r, g, b = p, q, v
	case 4:
		r, g, b = t, p, v
	default:
		r, g, b = v, p, q
	}
	return color.RGBA{uint8(r * 255), uint8(g * 255), uint8(b * 255), 255}
}

func mix(a, b color.RGBA, t float64) color.RGBA {
	t = max(0, min(1, t))
	part := func(x, y uint8) uint8 { return uint8(float64(x) + (float64(y)-float64(x))*t) }
	return color.RGBA{part(a.R, b.R), part(a.G, b.G), part(a.B, b.B), 255}
}
