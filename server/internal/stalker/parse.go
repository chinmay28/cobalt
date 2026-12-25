package stalker

import (
	"bytes"
	"encoding/json"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"unicode"
)

// Payloads into models. Each function is pure and tested against fixtures.

type handshake struct{ token, random string }

func parseHandshake(js any) (handshake, error) {
	o := obj(js)
	if o == nil {
		return handshake{}, malformed("handshake: no object")
	}
	token := text(o, "token")
	if token == "" {
		return handshake{}, malformed("handshake: no token")
	}
	return handshake{token: token, random: text(o, "random")}, nil
}

const (
	defaultWatchdogSeconds = 60
	// defaultCatchupDays is the portal's own default for a kept channel that
	// does not say for how long.
	defaultCatchupDays = 7
)

// How portals word "this MAC belongs to another box": a device id, serial or
// signature that does not match.
var deviceMismatch = regexp.MustCompile(`(device|serial|signature|\bsn\b)[^.]*(mismatch|conflict|not match|invalid)|device conflict`)

// parseProfile reads the box's profile. A non-zero status means the portal
// turned the box away; why is in a message whose wording is each portal's own.
func parseProfile(js any, endpoint string) (Account, error) {
	o := obj(js)
	if o == nil {
		return Account{}, fail(MacNotRegistered)
	}
	if status, _ := integer(o, "status"); status != 0 {
		msg := text(o, "msg")
		var parts []string
		for _, k := range []string{"block_msg", "msg", "status_msg"} {
			if t := text(o, k); t != "" {
				parts = append(parts, t)
			}
		}
		message := strings.ToLower(strings.Join(parts, " "))
		switch {
		case strings.Contains(message, "expir"):
			return Account{}, fail(AccountExpired)
		case deviceMismatch.MatchString(message):
			detail := msg
			if detail == "" {
				detail = orDefault(text(o, "status_msg"), "device mismatch")
			}
			return Account{}, failDetail(DeviceMismatch, detail)
		}
		return Account{}, fail(MacNotRegistered)
	}
	timeout, _ := integer(o, "watchdog_timeout")
	if timeout <= 0 {
		timeout = defaultWatchdogSeconds
	}
	return Account{Endpoint: endpoint, ID: text(o, "id"), WatchdogSeconds: timeout}, nil
}

func parseGenres(js any) ([]Genre, error) {
	items, ok := arr(js)
	if !ok {
		return nil, malformed("genres: no list")
	}
	out := make([]Genre, 0, len(items))
	for _, item := range items {
		o := obj(item)
		id := text(o, "id")
		if o == nil || id == "" {
			continue
		}
		n, _ := integer(o, "number")
		out = append(out, Genre{ID: id, Title: orDefault(text(o, "title"), id), Number: n})
	}
	return out, nil
}

type channelPage struct {
	channels []Channel
	total    int
	hasTotal bool
}

// parseChannelPage reads get_all_channels and each page of get_ordered_list:
// {data: [...]}.
func parseChannelPage(js any) (channelPage, error) {
	o := obj(js)
	if o == nil {
		return channelPage{}, malformed("channels: no object")
	}
	data, ok := arr(o["data"])
	if !ok {
		return channelPage{}, malformed("channels: no data")
	}
	page := channelPage{channels: make([]Channel, 0, len(data))}
	for _, item := range data {
		if c, ok := parseChannel(obj(item)); ok {
			page.channels = append(page.channels, c)
		}
	}
	page.total, page.hasTotal = integer(o, "total_items")
	return page, nil
}

func parseChannel(o map[string]any) (Channel, bool) {
	id, cmd := text(o, "id"), text(o, "cmd")
	if o == nil || id == "" || cmd == "" {
		return Channel{}, false
	}
	n, _ := integer(o, "number")
	logo := text(o, "logo")
	if !isHTTP(logo) {
		logo = ""
	}
	return Channel{
		ID:          id,
		Number:      n,
		Name:        orDefault(text(o, "name"), id),
		Cmd:         cmd,
		Logo:        logo,
		GenreID:     text(o, "tv_genre_id"),
		CatchupDays: catchupDays(o),
	}, true
}

// catchupDays: tv_archive says a channel is kept, tv_archive_duration for how
// many hours.
func catchupDays(o map[string]any) int {
	if !flag(o, "tv_archive") {
		return 0
	}
	hours, _ := integer(o, "tv_archive_duration")
	if hours <= 0 {
		return defaultCatchupDays
	}
	return (hours + 23) / 24
}

// parseCategories reads get_categories (VOD, series, audio club): [{id, title}].
func parseCategories(js any) ([]Category, error) {
	items, ok := arr(js)
	if !ok {
		return nil, malformed("categories: no list")
	}
	out := make([]Category, 0, len(items))
	for _, item := range items {
		o := obj(item)
		id := text(o, "id")
		if o == nil || id == "" {
			continue
		}
		out = append(out, Category{ID: id, Title: firstText(o, "title", "name", "")})
	}
	for i := range out {
		if out[i].Title == "" {
			out[i].Title = out[i].ID
		}
	}
	return out, nil
}

// firstText is the first of keys that o has text for; "" if none. An empty key
// is skipped.
func firstText(o map[string]any, keys ...string) string {
	for _, k := range keys {
		if k == "" {
			continue
		}
		if t := text(o, k); t != "" {
			return t
		}
	}
	return ""
}

type numbered struct {
	item   Item
	number int // the portal's own number for an episode; 0 if it gives none
}

// parseMediaPage reads a page of a media list: {data: [...]}, each entry read
// for what it is.
func parseMediaPage(js any, q Query, base string, page int) (Page, error) {
	read := func(list []any) []numbered {
		out := make([]numbered, 0, len(list))
		for _, e := range list {
			o := obj(e)
			if o == nil {
				continue
			}
			if it, ok := parseMediaItem(o, q, base); ok {
				out = append(out, numbered{numberEpisodeFiles(it, episodeNumber(o)), episodeNumber(o)})
			}
		}
		return out
	}
	// Most send {data: [...]}; a few send the list bare.
	if list, ok := arr(js); ok {
		return Page{Items: numberSharedEpisodes(read(list), 1), Total: len(list), TotalKnown: true}, nil
	}
	o := obj(js)
	if o == nil {
		return Page{}, malformed(string(q.Section) + ": no object")
	}
	data, ok := arr(o["data"])
	if !ok {
		return Page{}, malformed(string(q.Section) + ": no data")
	}
	pageSize, sized := integer(o, "max_page_items")
	items := read(data)
	// Where the portal does not say how long a page is, this page's length
	// is the best there is to count by.
	per := pageSize
	if !sized {
		per = len(items)
	}
	total, known := integer(o, "total_items")
	return Page{
		Items:      numberSharedEpisodes(items, (page-1)*per+1),
		Total:      total,
		TotalKnown: known,
		PageSize:   pageSize,
	}, nil
}

// episodeNumber is the number a portal gives an episode it lists, under
// whichever name it uses; 0 if it gives none.
func episodeNumber(o map[string]any) int {
	for _, k := range []string{"series_number", "episode_number", "episode_num", "episode"} {
		if n, ok := integer(o, k); ok {
			if n > 0 {
				return n
			}
			return 0
		}
	}
	return 0
}

// numberEpisodeFiles: some portals list an episode's files, each with a cmd
// of its own, and still play by number: create_link asked with a file's cmd
// alone plays the same episode, whichever file was chosen. So an episode that
// opens into its files keeps the portal's number for it (number), its list is
// asked for with that number, and each file of that list is asked for by it.
func numberEpisodeFiles(it Item, number int) Item {
	switch {
	case it.Kind == KindEpisode && !it.Playable():
		it.Number = number
	case it.Parent.EpisodeID != "" && it.Playable() && it.Episode == 0:
		it.Episode = it.Parent.EpisodeNumber
	}
	return it
}

// numberSharedEpisodes: some portals list a season's episodes one by one and
// give every one of them the same cmd, the season's: the cmd cannot say which
// episode is meant, and create_link asked with it alone plays the first,
// whichever was chosen. Such episodes are told apart by number, as an older
// portal's numbered episodes are: the one the portal gives, or failing that
// the episode's place in the list, counted from firstPlace.
//
// Episodes with a cmd of their own, and everything that is not an episode,
// are returned as they are.
func numberSharedEpisodes(items []numbered, firstPlace int) []Item {
	count := map[string]int{}
	for _, n := range items {
		if it := n.item; it.Kind == KindEpisode && it.Playable() && it.Episode == 0 {
			count[it.Cmd]++
		}
	}
	out := make([]Item, len(items))
	for i, n := range items {
		it := n.item
		if it.Kind == KindEpisode && it.Episode == 0 && count[it.Cmd] > 1 {
			it.Episode = n.number
			if it.Episode == 0 {
				it.Episode = firstPlace + i
			}
		}
		out[i] = it
	}
	return out
}

// firstVideoFile reads a film's files ({data: [...]} or a bare list): the cmd
// of the first that is a file (matches fileCmd) and a video, as Infomir's
// video club picks one (a file with no type is taken as video). "" if none is.
func firstVideoFile(js any, fileCmd *regexp.Regexp) string {
	data, ok := arr(js)
	if !ok {
		if data, ok = arr(obj(js)["data"]); !ok {
			return ""
		}
	}
	for _, e := range data {
		o := obj(e)
		if o == nil {
			continue
		}
		if t := text(o, "type"); t != "" && !strings.EqualFold(t, "video") {
			continue
		}
		if cmd := text(o, "cmd"); cmd != "" && fileCmd.MatchString(cmd) {
			return cmd
		}
	}
	return ""
}

func parseMediaItem(o map[string]any, q Query, base string) (Item, bool) {
	id := text(o, "id")
	if id == "" {
		return Item{}, false
	}
	cmd := text(o, "cmd")
	var numbers []int
	if list, ok := arr(o["series"]); ok {
		for _, e := range list {
			if s, ok := primitive(e); ok {
				if n, err := strconv.Atoi(s); err == nil {
					numbers = append(numbers, n)
				}
			}
		}
	}
	// A numbered episode is asked for through its title's cmd. A title that
	// lists numbers and gives no cmd has nothing to ask through: it is what
	// its flags say, and its episodes are the portal's to list.
	var episodes []int
	if cmd != "" {
		episodes = numbers
	}
	var kind ItemKind
	switch {
	case len(episodes) > 0 || flag(o, "is_series"):
		kind = KindSeries
	case flag(o, "is_season"):
		kind = KindSeason
	case flag(o, "is_episode"):
		kind = KindEpisode
	case cmd != "":
		kind = KindPlayable
	case len(numbers) > 0:
		kind = KindSeries
	default:
		kind = KindFolder
	}
	duration := text(o, "duration")
	if m, err := strconv.Atoi(text(o, "time")); err == nil && m > 0 {
		duration = strconv.Itoa(m) + " min"
	}
	var people []string
	if d := text(o, "director"); d != "" {
		people = append(people, "Director: "+d)
	}
	if a := text(o, "actors"); a != "" {
		people = append(people, "Cast: "+a)
	}
	if p := text(o, "performer"); p != "" {
		people = append(people, p)
	}
	poster := ""
	if p := firstText(o, "screenshot_uri", "cover_big", "cover", "logo", "pic"); p != "" {
		poster = absolute(p, base)
	}
	return Item{
		Section:     q.Section,
		ID:          id,
		Name:        orDefault(firstText(o, "name", "o_name", "title"), id),
		Cmd:         cmd,
		Kind:        kind,
		Parent:      q,
		Description: firstText(o, "description", "descr"),
		Year:        unlessNone(text(o, "year")),
		Poster:      poster,
		Rating:      unlessNone(firstText(o, "rating_imdb", "rating_kinopoisk")),
		Duration:    duration,
		Genres:      text(o, "genres_str"),
		People:      strings.Join(people, "\n"),
		Episodes:    episodes,
	}, true
}

// unlessNone drops the ways portals write "no value".
func unlessNone(s string) string {
	if s == "0" || s == "N/A" {
		return ""
	}
	return s
}

// parseAccountInfo reads account_info/get_main_info: the portal's fields that
// say something, in its order.
func parseAccountInfo(raw json.RawMessage) []Field {
	d := json.NewDecoder(bytes.NewReader(raw))
	d.UseNumber()
	if t, err := d.Token(); err != nil || t != json.Delim('{') {
		return nil
	}
	var out []Field
	for d.More() {
		k, err := d.Token()
		if err != nil {
			return out
		}
		key, _ := k.(string)
		var v any
		if err := d.Decode(&v); err != nil {
			return out
		}
		s, ok := primitive(v)
		s = strings.TrimSpace(s)
		if !ok || s == "" || s == "0000-00-00 00:00:00" {
			continue
		}
		name := []rune(strings.ReplaceAll(key, "_", " "))
		if len(name) > 0 {
			name[0] = unicode.ToUpper(name[0])
		}
		out = append(out, Field{Name: string(name), Value: s})
	}
	return out
}

func isHTTP(u string) bool {
	return strings.HasPrefix(u, "http://") || strings.HasPrefix(u, "https://")
}

// absolute makes a URL the portal gave relative to itself absolute. "" if it
// is neither.
func absolute(u, base string) string {
	switch {
	case isHTTP(u):
		return u
	case strings.HasPrefix(u, "/"):
		scheme, rest, _ := strings.Cut(base, "://")
		host, _, _ := strings.Cut(rest, "/")
		return scheme + "://" + host + u
	}
	return ""
}

func parseShortEPG(js any) []Programme {
	items, _ := arr(js)
	return programmes(items)
}

// parseProgramme reads one guide entry; false when it lacks a title or times.
func parseProgramme(o map[string]any) (Programme, bool) {
	start, ok1 := long(o, "start_timestamp")
	stop, ok2 := long(o, "stop_timestamp")
	title := text(o, "name")
	if !ok1 || !ok2 || stop <= start || title == "" {
		return Programme{}, false
	}
	return Programme{
		Title:       title,
		StartMillis: start * 1000,
		EndMillis:   stop * 1000,
		Description: text(o, "descr"),
		ID:          text(o, "id"),
		Archived:    flag(o, "mark_archive"),
	}, true
}

func programmes(items []any) []Programme {
	out := make([]Programme, 0, len(items))
	for _, e := range items {
		if o := obj(e); o != nil {
			if p, ok := parseProgramme(o); ok {
				out = append(out, p)
			}
		}
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].StartMillis < out[j].StartMillis })
	return out
}

// parseEPGInfo reads itv/get_epg_info: {data: {channelId: [programme]}}.
func parseEPGInfo(js any) (map[string][]Programme, error) {
	o := obj(js)
	if o == nil {
		return nil, malformed("epg info: no object")
	}
	data := obj(o["data"])
	if data == nil {
		// A portal with no guide at all answers an empty list, not an object.
		if list, ok := arr(o["data"]); ok && len(list) == 0 {
			return map[string][]Programme{}, nil
		}
		return nil, malformed("epg info: no data")
	}
	out := make(map[string][]Programme, len(data))
	for id, list := range data {
		if items, ok := arr(list); ok {
			if ps := programmes(items); len(ps) > 0 {
				out[id] = ps
			}
		}
	}
	return out, nil
}

type programmePage struct {
	programmes        []Programme
	total, pageSize   int
	hasTotal, hasSize bool
}

// parseProgrammePage reads a page of epg/get_simple_data_table.
func parseProgrammePage(js any) (programmePage, error) {
	o := obj(js)
	if o == nil {
		return programmePage{}, malformed("programmes: no object")
	}
	data, ok := arr(o["data"])
	if !ok {
		return programmePage{}, malformed("programmes: no data")
	}
	p := programmePage{programmes: programmes(data)}
	p.total, p.hasTotal = integer(o, "total_items")
	p.pageSize, p.hasSize = integer(o, "max_page_items")
	return p, nil
}

// parseFavouriteIDs reads itv/get_fav_ids: a list of ids, numbers or strings;
// or {data: [...]}.
func parseFavouriteIDs(js any) []string {
	list, ok := arr(js)
	if !ok {
		if list, ok = arr(obj(js)["data"]); !ok {
			return nil
		}
	}
	seen := map[string]bool{}
	var out []string
	for _, e := range list {
		s, ok := primitive(e)
		s = strings.TrimSpace(s)
		if !ok || s == "" || s == "null" || seen[s] {
			continue
		}
		seen[s] = true
		out = append(out, s)
	}
	return out
}

// parseLink reads create_link: the playable URL, or why there is none.
func parseLink(js any) (string, error) {
	o := obj(js)
	if o == nil {
		return "", malformed("create_link: no object")
	}
	if e := text(o, "error"); e != "" {
		low := strings.ToLower(e)
		if strings.Contains(low, "limit") || strings.Contains(low, "max") || strings.Contains(low, "connections") {
			return "", fail(TooManyConnections)
		}
		return "", failDetail(NoStream, e)
	}
	cmd := text(o, "cmd")
	if cmd == "" {
		return "", malformed("create_link: no cmd")
	}
	u := PlayableURL(cmd)
	if u == "" {
		return "", malformed("create_link: no URL in cmd")
	}
	return u, nil
}

var (
	playerPrefix = regexp.MustCompile(`(?i)^(ffmpeg|ffrt\d*|auto)\s+`)
	hasScheme    = regexp.MustCompile(`^[a-zA-Z][a-zA-Z0-9+.-]*://\S+$`)
)

// PlayableURL is a cmd with the player prefix a MAG uses to pick its player
// ("ffmpeg ", "auto ", "ffrt2 ") taken off. "" if what is left is no URL.
func PlayableURL(cmd string) string {
	u := strings.TrimSpace(playerPrefix.ReplaceAllString(strings.TrimSpace(cmd), ""))
	if hasScheme.MatchString(u) {
		return u
	}
	return ""
}
