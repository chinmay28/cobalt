package stalker

// Identity is who the server claims to be: the set-top box the provider
// registered. Sent on every request (see Headers).
type Identity struct {
	MAC       MAC
	Model     string // "MAG250" when empty
	Serial    string
	DeviceID  string
	DeviceID2 string
	Signature string
	// Timezone is an IANA time zone, e.g. "America/Los_Angeles"; "UTC" when empty.
	Timezone string
	Language string // "en" when empty
}

// DefaultModel is the box a profile claims to be unless it says otherwise.
const DefaultModel = "MAG250"

func (id Identity) model() string    { return orDefault(id.Model, DefaultModel) }
func (id Identity) language() string { return orDefault(id.Language, "en") }
func (id Identity) timezone() string { return orDefault(id.Timezone, "UTC") }

func orDefault(v, d string) string {
	if v == "" {
		return d
	}
	return v
}

// Config is a portal to log in to.
type Config struct {
	// URL is what the user typed; see NormalizeURL.
	URL      string
	Identity Identity
	// Endpoint is the API endpoint found on an earlier login, if any. With it,
	// discovery is skipped.
	Endpoint string
}

// Genre is a channel category. The portal's "All" genre has id "*".
type Genre struct {
	ID     string `json:"id"`
	Title  string `json:"title"`
	Number int    `json:"number,omitempty"`
}

// All is the id of the category that holds everything.
const All = "*"

// Channel is one live channel.
type Channel struct {
	ID     string `json:"id"`
	Number int    `json:"number"`
	Name   string `json:"name"`
	// Cmd is what create_link is asked about; never played as it stands.
	Cmd string `json:"-"`
	// Logo is an absolute logo URL, if the portal gave one.
	Logo    string `json:"logo,omitempty"`
	GenreID string `json:"genreId,omitempty"`
	// CatchupDays is how many days back the portal keeps the channel; 0 for none.
	CatchupDays int `json:"catchupDays,omitempty"`
}

// Programme is one programme in the guide. Times are epoch milliseconds.
type Programme struct {
	Title       string `json:"title"`
	StartMillis int64  `json:"start"`
	EndMillis   int64  `json:"end"`
	Description string `json:"description,omitempty"`
	// ID is the portal's id for it: what catch-up asks for.
	ID string `json:"id,omitempty"`
	// Archived says the portal has kept a recording of it to play back.
	Archived bool `json:"archived,omitempty"`
}

// Stream is a playable link, with the headers the stream server wants.
type Stream struct {
	URL     string
	Headers map[string]string
}

// Resolved is where a portal's API lives.
type Resolved struct{ Base, Endpoint string }

// Account is what a successful login tells us.
type Account struct {
	// Endpoint is the one that answered: keep it to skip discovery next time.
	Endpoint        string
	ID              string
	WatchdogSeconds int
}

// Field is one line of the account as the portal describes it.
type Field struct {
	Name  string `json:"name"`
	Value string `json:"value"`
}
