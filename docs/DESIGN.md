# Cobalt — Design

A native Android TV / Fire TV IPTV client for Stalker Middleware portals.
The user experience mirrors STB Emulator: enter a portal URL and a MAC address,
and the app logs in as a MAG set-top box and streams live channels.

Status: v1 built to this design (milestones 1–5). Where the code differs from the draft,
§15 says so.

## 1. Goals and non-goals

### Goals

- Set up a profile with a **portal URL and a MAC address** (plus optional serial
  number, device ID and STB model) and start watching live TV.
- Run well on **Fire TV (Fire OS)** and other Android TV devices, driven
  entirely by a D-pad remote.
- Multiple profiles (portals), switchable from a profile screen.
- Live TV: genres → channels → fullscreen playback, channel up/down, last-channel recall.
- Short EPG (now / next) per channel.
- A protocol layer that is a **small, well-tested component with a clear API**,
  independent of Android.

### Non-goals (v1)

- **Not a true MAG emulator.** We do not load the portal's own HTML/JS UI in a
  WebView or implement the MAG JavaScript API (`gSTB`, `stbStorage`,
  `stbWindowMgr`, player objects). That approach reproduces the provider's menus
  exactly but needs hundreds of API shims and old-WebKit quirks. Instead we call
  the portal's JSON API directly and draw our own UI.
- VOD and series catalogs (planned for v2; same API family, `type=vod` / `type=series`).
- Recording, timeshift and catch-up (since built: section 16 for recording).
- Phone or tablet layouts.
- Vega OS Fire TV devices, which cannot install third-party APKs.

## 2. Platform and stack

| Concern | Choice | Why |
|---|---|---|
| Language | Kotlin | Fire OS is Android; Kotlin is the native choice. |
| Min SDK | 25 (Fire OS 6) | Covers the 2nd-gen Fire TV Stick 4K / 4K Max and later. |
| Video | AndroidX Media3 (ExoPlayer) | HLS and MPEG-TS live streams, hardware decode, retry hooks. |
| UI | Compose for TV (`androidx.tv:tv-material`) | D-pad focus, TV components; Leanback is in maintenance mode. |
| HTTP | OkHttp | Interceptors for the MAG headers and token refresh. |
| JSON | kotlinx.serialization | No reflection; lenient parsing for messy portals. |
| Storage | DataStore (profiles), Room (channel and EPG cache) | Instant start-up from cache. |
| Concurrency | Coroutines + Flow | Watchdog loop, cancellable requests. |
| Tests | JUnit 5, OkHttp MockWebServer, Turbine | Protocol tests against recorded portal responses. |

## 3. Module layout

```
cobalt/
├── stalker-client/   # pure Kotlin/JVM: portal protocol, no Android deps
├── catalog/          # Android library: repository, Room cache, sync policy
├── profiles/         # Android library: profile model + DataStore persistence
├── player/           # Android library: Media3 wrapper, header injection, retry
├── webdav/           # pure Kotlin/JVM: a WebDAV share, a file in parts (SAND Harbor's) or whole
├── webdav-fake/      # that share on MockWebServer, for tests
├── vps/              # pure Kotlin/JVM: the one way out to the portals, and going by a VPS (§18)
├── vps-fake/         # a VPS to test against
├── transfers/        # pure Kotlin/JVM: files and recordings on their way to the share
└── app/              # Compose for TV screens, navigation, DI wiring
```

Dependency direction: `app → {catalog, profiles, player, transfers} → stalker-client`;
`transfers → webdav`.
`stalker-client` depends on nothing Android, so its tests run on the plain JVM.

## 4. Stalker protocol

All calls are HTTP GET to a single endpoint with `type` and `action` query
parameters plus `JsHttpRequest=1-xml`. Responses are JSON with the payload
wrapped as `{"js": ...}`.

### 4.1 Endpoint discovery

Users paste many URL shapes (`http://host:8080/c/`, `http://host/stalker_portal/c/`,
a bare host). Discovery:

1. Normalize: add the scheme if it is missing, strip a trailing `/c/` or `/c`, and strip trailing slashes → `base`.
2. Try, in order, until one answers a handshake with a token:
   - `{base}/portal.php`
   - `{base}/stalker_portal/server/load.php`
   - `{base}/server/load.php`
3. Persist the resolved endpoint in the profile so later launches skip discovery.

### 4.2 Device identity (sent on every request)

```
User-Agent: Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3
X-User-Agent: Model: MAG250; Link: WiFi
Cookie: mac=<MAC, URL-encoded>; stb_lang=en; timezone=<IANA tz, URL-encoded>
Authorization: Bearer <token>        # after handshake
Referer: {base}/c/
```

The model in `X-User-Agent` comes from the profile (default `MAG250`).

### 4.3 Session

1. `type=stb&action=handshake` → `js.token`. Some portals also return `js.random`; keep it for the profile call.
2. `type=stb&action=get_profile` with `hd=1&ver=...&num_banks=2&sn=<serial>&stb_type=<model>&image_version=218&device_id=<id>&device_id2=<id>&signature=<sig>&auth_second_step=1&hw_version=1.7-BD-00&not_valid_token=0&...`.
   This activates the session on most portals. Optional identity fields are sent only if the profile has them.
3. If `get_profile` reports a non-zero `js.status` or an auth error, surface a typed error (see §6), for example `MacNotRegistered`.

**Token refresh:** on HTTP 401/403, or an empty `js` on an authenticated call,
re-run handshake + get_profile once and retry the original request. Concurrent
refreshes are serialized behind a mutex.

**Keepalive:** while the app is in the foreground, call
`type=watchdog&action=get_events&cur_play_type=1&event_active_id=0&init=0` every
`watchdog_timeout` seconds from the profile response (default 60). Stop it
when the app moves to the background.

### 4.4 Live TV calls

| Purpose | Call |
|---|---|
| Genres | `type=itv&action=get_genres` |
| All channels | `type=itv&action=get_all_channels` (fallback: paged `get_ordered_list&genre=*&p=N`) |
| Stream URL | `type=itv&action=create_link&cmd=<channel cmd, URL-encoded>&forced_storage=0&disable_ad=0` |
| Short EPG | `type=itv&action=get_short_epg&ch_id=<id>&size=2` |

`create_link` returns `js.cmd`, usually `ffmpeg http://...`. Strip the
`ffmpeg ` (or `auto `) prefix to get the playable URL. Some portals return a
usable URL directly in the channel's `cmd`; we still call `create_link`
because it is the only call that returns a fresh per-session token.

Stream URLs are short-lived. Always call `create_link` right before playback;
never cache the result.

## 5. `stalker-client` API (contract)

```kotlin
data class DeviceIdentity(
    val mac: String,                 // "00:1A:79:12:34:56", validated
    val model: String = "MAG250",
    val serial: String? = null,
    val deviceId: String? = null,
    val deviceId2: String? = null,
    val signature: String? = null,
    val timezone: String,            // IANA, e.g. "America/Los_Angeles"
    val language: String = "en",
)

data class PortalConfig(val url: String, val identity: DeviceIdentity)

interface PortalResolver {
    /** Normalizes the user's URL and finds the API endpoint. */
    suspend fun resolve(config: PortalConfig): Result<ResolvedPortal>
}

interface StalkerSession {
    val state: StateFlow<SessionState>   // Idle, Authenticating, Ready, Failed(error)
    suspend fun open(): Result<AccountInfo>
    suspend fun close()
}

interface LiveTv {
    suspend fun genres(): Result<List<Genre>>
    suspend fun channels(): Result<List<Channel>>
    suspend fun streamUrl(channel: Channel): Result<Stream>   // url + required headers
    suspend fun shortEpg(channelId: String): Result<List<Programme>>
}

data class Stream(val url: String, val headers: Map<String, String>)
```

Contract rules:

- No method throws for portal or network failures; they return `Result` with a `PortalError` (§6). Only programmer errors throw (for example, calling `LiveTv` before `open()`).
- Every method is main-safe and cancellable.
- `streamUrl` never returns a cached value.
- `StalkerSession` owns token refresh and the watchdog. Callers never see tokens.
- The protocol code receives a clock and a `HttpClient` abstraction so tests can control time and the network.

## 6. Errors

```kotlin
sealed interface PortalError {
    data object PortalNotFound      : PortalError   // no endpoint answered the handshake
    data object MacNotRegistered    : PortalError   // profile rejected / blocked
    data object AccountExpired      : PortalError
    data object TooManyConnections  : PortalError   // concurrent-stream limit
    data class  Http(val code: Int) : PortalError
    data class  Network(val cause: Throwable) : PortalError
    data class  Malformed(val detail: String) : PortalError
}
```

Each maps to a specific message in the UI. "MAC not registered" is the most
common setup failure, so it gets a clear screen that shows the MAC being sent.

## 7. Profiles

```kotlin
data class Profile(
    val id: String,
    val name: String,
    val portalUrl: String,
    val resolvedEndpoint: String?,   // filled after first successful login
    val identity: DeviceIdentity,
    val lastChannelId: String?,
)
```

Stored in Proto DataStore. A MAC is validated as six hex octets. The UI offers
the common `00:1A:79` MAG prefix as a default but never generates a MAC
silently, because the provider has to register it.

## 8. Catalog and caching

- `ChannelRepository` exposes `Flow<List<Channel>>` per genre from Room and
  refreshes from the network on profile open, and again if the cache is older than 12 h.
- Short EPG is fetched lazily for visible channels, cached for 15 min, and rate-limited
  to avoid hammering the portal while the user scrolls.
- The cache is keyed by profile ID, and switching profiles never mixes catalogs.

## 9. Player

- One `ExoPlayer` instance lives in a `PlayerController` scoped to the app.
- `DefaultHttpDataSource` gets the `Stream.headers` (User-Agent, cookie) for each play.
- Media type comes from the URL (`.m3u8` → HLS, otherwise progressive / TS).
- **Retry:** on `BehindLiveWindow` or source errors, call `streamUrl()` again
  (the link may have expired) and retry up to 3 times with backoff, then show an error overlay.
- Channel up/down calls `streamUrl` for the next channel; we don't preload,
  because many portals allow only one active stream.
- Hardware decoding is on by default. A setting can force the software decoder for problem streams.

## 10. UI (Compose for TV)

```
Profiles ──► Genres + Channels (two-pane) ──► Fullscreen player
   ▲              │                               │
   └── Settings ◄─┘                    OK: channel info / EPG overlay
                                       Up/Down: channel change
                                       Back: return to list (stream keeps playing in preview)
```

As built, the two-pane list is one of four destinations on a shared bar (Live TV, Guide,
Library, Search): see section 15.

- The profile editor works with on-screen keyboard entry. URL and MAC fields have
  inline validation.
- The channel list shows the number, name, logo (Coil) and now-playing title.
- Number keys on remotes that have them jump to a channel number.
- Focus rules: the last focused channel is restored when the user returns from the player.

## 11. Testing strategy

- **stalker-client:** MockWebServer fixtures recorded from real portals
  (sanitized: MACs, tokens and hostnames replaced). Cases cover each discovery path,
  handshake/profile success, MAC rejection, token expiry mid-session (refresh +
  retry exactly once), concurrent refresh coalescing, `ffmpeg ` prefix stripping,
  paged channel fallback, and watchdog cadence with a fake clock.
- **catalog:** Room in-memory DB, with tests for staleness and profile isolation.
- **player:** a fake `LiveTv` to check that the retry policy re-fetches the link.
- **app:** Compose UI tests for focus restoration and profile validation.
- CI: `./gradlew check` on every push.

## 12. Security and privacy

- MAC, serial and device IDs are stored only on the device (DataStore, app-private).
- Nothing is sent anywhere except the configured portal, the SAND share the user
  sets for saving, and the VPS they set up to go by (§18). No analytics.
- The share's password is sealed with an Android Keystore key (AES-GCM) where the device
  has a Keystore that will make one, and kept in app-private storage either way.
- Logs redact MACs, tokens and stream query strings.
- Cleartext HTTP is allowed (most portals use it), scoped through a network
  security config, and the UI states that the connection is unencrypted.

## 13. Milestones

1. `stalker-client` with tests: discovery, session, live TV calls, a JVM CLI to smoke-test a real portal.
2. Profiles + catalog modules.
3. Player module, with fullscreen playback of a single channel.
4. Compose for TV UI: profiles → channels → player, plus EPG overlay.
5. Fire TV polish: sideload APK release via GitHub Actions, remote key handling.
6. v2: VOD/series, favorites, search.

## 14. Open questions

- Should a Go companion service (portal → JSON/M3U/XMLTV proxy on a home server)
  be an optional backend, so the TV client can stay thin? The `LiveTv`
  interface lets us add a second implementation later without UI changes.
  *Answered in §17: there is one now, as the backend of a web app rather than
  of the Android client.*
- Is full EPG (`get_epg_info`) worth it in v1, or is now/next enough?

## 15. As built

The modules, contracts and rules above are what the code does. Where it differs:

- **MAC as a type.** `DeviceIdentity.mac` is a `MacAddress`, which only
  `MacAddress.parse` makes, so an invalid MAC cannot reach the protocol.
- **Keepalive.** `StalkerSession.keepAlive()` is a suspending loop the app runs in
  `repeatOnLifecycle(STARTED)`: cancellation is what stops it in the background.
- **Time in tests.** The protocol's only clock is `delay`, so the watchdog is tested
  on the coroutine test scheduler's virtual time rather than through a clock object.
  The catalog takes a `Clock` for staleness.
- **Profiles on disk.** A typed DataStore holding JSON through kotlinx.serialization,
  rather than Proto DataStore: the same atomic whole-document writes, without a
  protobuf toolchain.
- **Short EPG.** Cached in memory (it lives 15 minutes at most); only the channel
  list is in Room. An entry also ends when the programme it calls "now" ends, and
  failures are remembered for a minute so a portal without a guide is not asked on
  every scroll.
- **Discovery.** A remembered endpoint that stops answering (an HTTP error or a
  non-portal reply) triggers discovery once before the login fails. A
  `stalker_portal` endpoint keeps that segment in its Referer, as a MAG does.
- **Stream limit.** `create_link` answering with a limit error is
  `TooManyConnections`, and the player does not retry it; nor a refused MAC or an
  expired account.
- **Background.** Leaving the app stops the stream (to free the account's stream
  slot) and resumes the same channel on return.
- **Look.** Cobalt, after the name and the icon: navy `#030824`, cobalt blue `#0047AB`
  for what is chosen and `#3B7CFF` for focus (the layout is SAND TV's), the focus ring and lift, `.btn` / `.tab` / pill
  controls, the code-box keypad (here for the MAC), overscan-safe padding, and the
  gradient player bar with a blue progress line.
- **The name.** The app is *Cobalt TV* wherever a person reads it (the launcher, the banner,
  the header, Settings). The project, its modules, its package (`io.cobalt.tv`) and its APK
  stay `cobalt`.
- **One way around.** Live TV, Guide, Library and Search are four destinations on one bar
  (`ui/Shell.kt`, `AppShell`): along the top on a TV, with what is being saved, Settings and the
  clock; along the bottom on a phone, with Settings. Every destination's screen is drawn inside
  it, so each is one step from any other and Back always means Live TV. On a phone the channel
  playing is a strip above that bar on all four, to open or stop. The library's sections are a
  second row under the bar.
- **Categories** (`browse/`). Three small pieces, each tested on its own:
  `CategoryPrefs` / `CategoryShelf` are pure: what is pinned and hidden, and `arrange`, which
  sets a portal's categories out as *fixed* (All, Favourites, Recent), *pinned* in the order
  they were pinned or since moved into (`CategoryPrefs.moved` swaps one past its nearest pinned
  neighbour that the portal still has), the *rest* in the portal's order, and *hidden*. `CategoryBook` keeps the
  prefs per scope (`categories/<profile>/itv`, `…/vod`, …) in a `KeyValue` store (shared
  preferences; a map in tests) and publishes each scope as a `StateFlow`. `RecentChannels`
  keeps the last twenty channels watched, newest first, and the list the portal was left on.
  A hidden live category's channels leave *All*; search and channel numbers still reach them.
  Deleting a profile forgets its pins, hidden categories and recents.
- **Moving between panes.** `Landing` and `Modifier.landsOn` (`ui/CategoryUi.kt`) send Left
  from the channels to the category that is chosen, and Right from the categories to the
  channel last focused or playing, rather than to whatever is level with the focus. A new
  category starts its list at the top.
- **Search in a section.** `LibraryBrowser.find(text)` lists what the portal finds anywhere in
  the open section above wherever the user is (a category, a series), so Back returns there;
  asked again from the results, the new answer takes their place.
- **Which episode.** Some portals list a season's episodes one by one and give every one the
  season's `cmd`. `Parse.numberSharedEpisodes` gives such episodes a number (the portal's own
  where it sends one, otherwise their place in the list across pages), and `create_link` is
  asked with `series=<number>`; without it those portals play the first episode whichever was
  picked. The fallbacks that ask for a link by film id or by file are for films only: an
  episode whose link is refused says so rather than being asked for as a film.
- **Continue watching** (`browse/ResumeBook.kt`). `Left.of(position, length)` is the one rule
  for what leaving a title means: barely started (the first ten seconds), part-way, or finished
  (within the last minute, or the last thirtieth of a long one). `ResumeBook` keeps what was
  left part-way per profile in the `KeyValue` store as JSON, newest first, thirty at most, with
  the item itself (so it can be played again without the list it came from) and what it was
  opened from ("Harbour Lights · Season 1"). Only films and episodes are kept on the device;
  catch-up and songs keep their place for the session, as before. The view model writes on
  leaving the player and on the app going to the background, and drops a title when the player
  reports it ended. The library shows the book as a first category of its own
  (`LibraryBrowser.showLocal`: a list given whole, never fetched), always as a list.
- **Next episode** (`browse/EpisodeOrder.kt`). `EpisodeOrder.around(item, shown, shownComplete)`
  answers `Neighbours(previous, next)`: from the list the episode was picked from when that is
  its own season and settles it, otherwise by reading the season's pages until the next turns
  up. A list of other things (a search, Continue watching) is never taken for a season, and the
  order stops at the season's end. The player offers them: buttons under the bar, Channel ▲▼,
  and *Next:* first on the panel when an episode ends. Nothing plays on by itself.
- **The grid guide** (`GuideGrid.kt`). `GridWindow` is pure: three hours from the half hour
  before now, `ticks()` for the header and `cells(programmes)`, which clips a channel's
  programmes to the window and fills what is not listed with empty cells (gaps under two
  minutes are absorbed). `GridGuide` asks `Guide.guide(hours)` (`itv/get_epg_info`) for every
  channel at once, one question at a time, again as the window moves on or after fifteen
  minutes, and not at all above 1500 channels; a row the whole guide has nothing for falls back
  to that channel's now and next. A grid on a TV, one channel's day on a phone, until chosen
  otherwise (`browse/ViewChoices`, which also keeps list or posters for the library).
- **≡ Menu** is the categories wherever there are some: on the channel list, over live TV full
  screen and in the library (`AppViewModel.menu()`); Settings elsewhere. The film player keeps
  it for showing the bar.
- **A held OK that changes the screen** leaves its release to land on whatever now has focus.
  `PressGate` / `Modifier.freshPresses` (`ui/components`) drop the repeats and the release of a
  press that began before the receiver was there; `Overlay` and the guide's one-channel view
  (reached by holding OK on the grid) use it.
- **Saving to SAND.** Recording and downloading were non-goals of v1; they are built, as
  section 16 sets out.
- **App tests.** Robolectric walkthroughs run the real app against a fake portal
  on MockWebServer: profile validation, the MAC keypad, login, browsing by genre,
  watching, channel up, focus returning to the playing channel, pinning, ordering and hiding
  categories, ≡ Menu, the poster wall, searching the library from inside a category, stepping
  between episodes, Continue watching, and the guide as a grid and as a day. They also draw
  `docs/screenshots`. The test player has no decoders, so nothing reaches a position or an
  end: what Continue watching lists is put in the book by the test, and the rules for it are
  tested in `ResumeBookTest`.



## 16. Saving films and recordings

Films, folders of them, and live recordings are saved to one place (§16.5): at first only SAND
Harbor's WebDAV share, from a
device with nowhere to keep them: a Fire TV stick has a few hundred megabytes free and a film
is several gigabytes. So nothing is stored on the way. Bytes are read from the portal's stream
server into one in-memory part, the part is sent, and the next is read.

### 16.1 The share's contract (`webdav`)

SAND Harbor's share takes a `PUT` with `Content-Range` as one part of a file, appended in order
to a spool on the server, and stores the file when the last part lands
(SandHarbor `internal/davfs/partial.go`). `WebDavClient` is that contract as a client sees it:

| Call | Request | Answer |
|---|---|---|
| `probe()` | `OPTIONS` | `ShareInfo(maxPartSize)` from `Upload-Parts: max-size=…`; `NoParts` if the header is missing |
| `mkdirs(folders)` | `MKCOL`, one level at a time | existing folders are fine |
| `putPart(path, start, bytes, length, total)` | `PUT`, `Content-Range: bytes a-b/N` (or `/*`) | `At(offset)` or `Stored` |
| `ask(path, total)` | `PUT`, `Content-Range: bytes */N`, no body | `At(offset)` or `Stored` |
| `delete(path)` | `DELETE` | gives an upload up |

The share's answer is the truth about how far a file has got. `409` with `Upload-Offset` (a part
out of place) and `400` with it (a part cut short and discarded) are both `At(offset)`: the
caller goes on from there. `At(total)` means every byte arrived and the file is being stored,
which outlives the request; the caller asks again until `Stored`. Every failure is a
`DavException` carrying a `DavError` a person can be told apart by.

### 16.2 Transfers (`transfers`)

`TransferManager` owns a list of `TransferJob`s, published as a `StateFlow` and written to a
`TransferStore` (a JSON file) as it changes, so a new process carries on where the last stopped.

- **A job keeps what it takes to ask again, never a link.** Links last minutes; `LinkSource`
  is asked for a fresh one every time a stream is opened. A failure to give one is taken for
  the portal's and tried again, ten times with a longer wait each time; `Unobtainable` says
  there is no asking at all: the job fails at once in the words it carries, is no longer
  `retryable`, and goes with *Clear finished*, where other failures stay to be tried again
  or taken off together with *Clear failed*.
- **Files go one at a time**, oldest first; a recording starts at once, alongside.
- **Pause all, Resume all and Cancel all** are for files. `pauseAll` sets every file waiting or
  under way aside as `PAUSED`: the one under way stops where it is, the share keeps what it
  holds, and nothing stays alive for a paused job. `resumeAll` has them wait their turn again,
  each carrying on from what the share holds. `cancelAll` cancels every file waiting, under way
  or paused in one step, so none of those waiting is started on the way. A recording is left
  alone by all three: a channel does not wait, and one is cancelled, or stopped and kept, by name.
- **Resume is the share's to say.** A job starts by asking the share how far the file has got
  (`ask`) and reads the source from there: a `Range` request for a file, the segment after the
  last whole one for HLS. A file the share already holds at that path and size is `Stored`
  without a byte sent.
- **Part size** (`PartSize.choose`): about eight seconds of the measured throughput, 4 MiB
  before there is a measurement, never fewer bytes than a two-thousandth of the file, between
  1 MiB and the smaller of the share's limit and 16 MiB. A part is the unit of loss: on a slow
  link a small part repeats little, on a fast one a large part saves round trips.
- **A recording** (`Kind.LIVE`) reads the channel's MPEG-TS, or its HLS segments as they are
  published, until `endsAt`; a stream that ends early is reopened with a fresh link. Its length
  is not known, so parts go as `bytes a-b/*` and the file is closed with `ask(path, sent)`.
  `stop(id)` ends one early and keeps it; `cancel(id)` throws it away.

### 16.3 In the app

- **`PortalHub`.** A portal gives a MAC one token, so two logins as one box throw each other
  out. The view model lends the hub the session on screen; transfers for that portal use it.
  With none lent (the app closed, or on another portal) the hub logs in itself, and lets its
  session go when one is lent.
- **`DownloadPlanner`.** Walks what was chosen (a category's pages, a series' seasons and
  episodes, an older portal's numbered episodes), then asks each file's link for its length,
  two at a time. The plan is published as it fills: file count, bytes so far, how many are
  sized. It stops at 500 files and says so. Paths are `<Section>/<folders opened>/<Title>
  (<Year>).<ext>`, without the category or a search (`LibraryUi.opened`), so a title lands in
  one place however it was reached. Only what `create_link` can be asked about is queued: a
  title that lists episode numbers and gives no `cmd` has nothing to ask for them through, so
  it is opened like any season (`Parse.mediaItem`), and a job with no `cmd` is `Unobtainable`.
- **`TransferService`.** A foreground service (`dataSync`) that exists only to hold the process,
  a partial wake lock and a Wi-Fi lock while something is active, show progress, and run the
  portals' keepalive, which the activity runs only while on screen. It stops itself when
  nothing is active. `START_STICKY`: killed for memory, it comes back and the manager resumes
  from the store and the share.
- **Dialogs** are drawn in the app's window (`Overlay`), not a `Dialog`'s: focus is held inside
  with `focusProperties { exit = Cancel }`, and the release of the held OK that opened one is
  not taken as a press of what it focused (`freshPresses`).

### 16.4 Limits

- One place at a time; there is no choosing per download.
- A plain WebDAV server, told apart by `probe()`, has no way to be asked how far a file got: an
  interrupted or paused file begins again, and a recording cut off keeps nothing (§16.5).
- SMB and NFS are not spoken. A NAS is a WebDAV share, or on the server a mounted folder.
- A recording is a second stream on the account.
- On Android 12 and later a foreground service cannot be started from the background, so after
  the system kills the process the restarted service may run without its notification.
- HTTPS to a share with a self-signed certificate is not trusted; use http on the LAN, or a
  certificate the device trusts.


### 16.5 Places

What the transfer loop needs of a place is five calls, `probe`, `mkdirs`, `putPart`, `ask` and
`delete` (§16.1), and it never knew they were WebDAV. So a place is anything that keeps them
(`Sink`), and the loop, the queue and the part sizes are the same for all three:

| Place | `putPart` | `ask` | When cut off |
|---|---|---|---|
| A share that takes parts (`WebDavClient`) | a `PUT` with `Content-Range` | the share's count | carries on from the last whole part |
| Any other WebDAV share (`WholeDavClient`) | the next piece of the body of one `PUT` to `.<name>.part`, kept open across parts; `MOVE` to the name after the last | `HEAD`: `Stored` if the file is there at that length, else `At(0)` | begins again |
| A folder (`FolderSink`) | appended to `.<name>.part`; synced and renamed after the last | the part file's length | carries on from what is on disk |

- **Which kind a share is, is asked, not set.** `DavSink` probes: `Upload-Parts` in the answer to
  `OPTIONS` means parts, its absence means whole. `ShareInfo.whole` carries that to Settings, which
  says what it costs.
- **A file is never under its own name until it is whole.** A server that keeps what it got of a
  `PUT` that was cut off would otherwise leave a short film that a later `ask` could only tell
  from a whole one by its length, and a person not at all.
- **A part out of place is answered, not obeyed.** Both new sinks answer `At(where they are)`, as
  the share does with `409`, and the loop reads the source again from there.
- **A recording** has no length, so the one `PUT` has none either and goes chunked; a server that
  wants a `Content-Length` (`411`) is told apart and the failure says so.
- **Android's folders** (`LocalPlaces.offered`): `Download/Cobalt TV`, which needs
  `WRITE_EXTERNAL_STORAGE` asked for before Android 11 and nothing after, and the app's own folder
  on each further volume, which is all an app may write to on a USB drive or SD card without the
  system's folder picker; a picker's folder is not a path, and would need a fourth sink.
- **The server's folder** is any absolute path. The page can set it, so the page can have the
  server write under whatever its user can write to. The unit keeps that small: the disk is
  read-only to the service but for its state and `/mnt`, `/media` and `/srv` (`ReadWritePaths`).
- **What is kept** adds and renames nothing: Android's `save_to_kind` and `save_to_dir` beside the
  address and password, the server's `kind` and `path` in `sand.json` and on `/api/sand`. Without a
  kind it is a share, as it was.

## 17. In a browser, on a Raspberry Pi (`server/`)

A second way to run Cobalt TV: a web app, and the Go server it cannot do
without, in one binary. A Raspberry Pi runs the binary; the Pi's own Chromium,
full screen, is the television's client, and every other browser on the network
is another. Installing and using it is in [`server/README.md`](../server/README.md).
This section is why it is built the way it is.

### 17.1 Why a server

A page cannot be a Stalker client: it may not set `User-Agent` or `Cookie`, the
portal sends no CORS headers, and an `https` page may not fetch the `http`
addresses portals and stream servers have. So everything that touches the
portal happens on the server, and the page talks only to the server it came
from. That one rule gives the page a strict content security policy
(`default-src 'self'`) and no mixed content.

The shape is SAND Vault's (SandHarbor `sandvault/`), on purpose: one Go binary
on plain `net/http`, the UI embedded and build-free, D-pad focus by geometry,
stream tickets, a hardened systemd unit, an install script that checks
checksums. `server/README.md` has the correspondences side by side.

### 17.2 Packages and their contracts

Each is small, has one job, and is tested by itself.

- **`stalker`**: the protocol, ported from `stalker-client` module for module:
  `New(cfg, doer)` gives a `Portal` with `Open`, `Channels`, `Genres`,
  `StreamURL`, `ShortEPG`, `Guide`, `Day`, `CatchupStream`, `Items`,
  `MediaStream`, `FavouriteIDs`, `SetFavourites`, `AccountInfo`, `KeepAlive`.
  Failures are an `*Error` with a `Kind` (the Kotlin `PortalError` cases). The
  transport is a one-method interface (`Doer`), so tests hand it recorded
  answers. Its tests are the Kotlin suite's, ported, reading the same fixture
  files in place, so the two implementations cannot drift apart unnoticed.
- **`relay`**: `Open(ctx, Source{URL, Headers})` fetches a link once, tells
  what it is from its first kilobyte (HLS by `#EXTM3U`, a transport stream by
  three sync bytes 188 apart, anything else a file), and returns a `Ticket`
  `{id, kind, url, seekable, type}`. Links are often good for one connection,
  so the response that was sniffed is the one handed to the player's first
  request. HLS playlists are rewritten so every address in them is a token
  signed for that stream; files pass `Range` through. Streams end after 12
  idle hours or when the page says so; at most 64 at once.
  Asked to (`Source.CutToHLS`), it hands a transport stream out as HLS
  instead: read from `Open` on, cut by `tshls`, the last eight pieces held,
  the first playlist kept back until there are three (a player starts three
  from the end, and Chromium's own will not start on fewer), and hung up on
  after thirty seconds with nobody asking. A stream is served by its address
  alone, with no login: the address is the key, and a television sent it by
  AirPlay has no cookie.
- **`tshls`**: a `Segmenter` is written a transport stream in chunks of any
  size and emits `Segment`s: the stream's own packets from one random access
  point to the next, a copy of the PAT and PMT in front, the duration by the
  stream's clocks, a discontinuity marked where they jump. A `Live` holds
  the last few and writes the playlist. Nothing is decoded; no goroutines,
  no clock. Tested against real clips (H.264, HEVC, MPEG-2, B-frames, long
  groups, sound alone) for byte-for-byte preservation and for the same
  output however the input is chunked.
- **`keep`**: what a portal's screens remember (where films were left, what
  was watched, which categories are pinned), as named JSON values per
  portal, in a file each, bounded in size and number. The page reads them
  with the login and writes them one at a time.
- **`webdav`**, **`localdir`**, **`sink`**, **`transfers`**, **`save`**: saving,
  ported from the Kotlin modules with their tests (§12–§13, §16.5). `sink.Sink` is
  the contract a place keeps and `sink.Place` opens one: `webdav.Open` for a
  share (`Client` sends a file to SAND Harbor's in parts, `Whole` sends it in one
  request to any other, `Either` asks which), `localdir.Folder` for a folder on
  the server; `transfers` is the queue (`Manager`:
  one file at a time, a part of at most 16 MiB in memory, picked up from the
  share's own count after a dropped network or a restart, kept in
  `transfers.json`); `save` works out what a folder holds and how large
  (`Planner`, at most 500 files), what each file is called, and keeps the
  settings (`sand.json`, mode 0600: a share's as they always were, a folder's
  as `kind: "folder"` and `path`, which a version from before reads as no share). `api.Saving` puts them behind
  the routes listed at `Saving.Routes`: a share is tried (a test file written
  and removed) before it is kept, a kept password is only ever sent to the
  server it was given for, and neither it nor a portal's link reaches a page
  or the log. Where the Android app saves from the device, here the server
  does: the page only asks.
- **`davfake`**: SAND Harbor's part-upload contract in memory, with switches
  for what goes wrong on a real one. The tests save to it, and so does
  `--demo`.
- **`diag`**: the last two hundred things asked of a portal and what came
  back, the token cut short and bodies cut off, behind the `stalker` `Doer`.
- **`parity`**: reads `docs/FEATURES.md` and says what is wrong with it
  (§17.6).
- **`hub`**: one login per portal, however many screens are watching: a MAC
  address logged in twice logs the first out. Kept alive on the portal's
  watchdog period; dropped after five minutes with nobody asking.
- **`profiles`**: the portals, in one JSON file written atomically, mode 0600.
  Validation mirrors `ProfileDraft`: the same fields, the same reasons.
- **`api`**: the routes, listed at the head of `api.go`. Errors are
  `{error, code, detail?, status?, fields?}`; a portal's failure is 502 with
  the kind as the code (`PORTAL_MAC_NOT_REGISTERED`), so the page can word it
  as `Messages.kt` does. Optional password (a cookie session), a same-origin
  guard on everything but GET, pictures fetched only from signed addresses.
- **`fakeportal`**: `FakePortalServer` in Go, with real streams: a test card as
  a live HLS playlist, as an endless transport stream whose link opens once
  (clocks and continuity counters restamped each round), and as an MP4. It is
  what `--demo` serves and what the API and browser tests run against.

### 17.3 The page

Plain ES modules, embedded as they stand; nothing is built. Three vendored
libraries: Preact with htm for the views, hls.js and mpegts.js for the two
kinds of stream a browser does not play by itself (each fetched only when a
stream of its kind is first played).

The rules that were pure Kotlin are pure JavaScript, each a module with no
DOM in it, tested under `node --test`: `keys.js` (`RemoteAction`),
`number.js` (`ChannelNumberEntry`), `supervisor.js` (`RetryPolicy` and
`PlaybackSupervisor`: a fresh link every start, three retries at 1, 2 and 4 s,
the count reset once the picture moves, a live stream that ends is a drop),
`resume.js` (`Left` and `ResumeBook`), `messages.js` (`Messages.kt`).
`spatial.js` moves the focus: from what has it to the nearest thing in the
direction pressed, by rectangles alone, with one addition (coming into a group,
the focus lands on the group's chosen member).

So are the rules the Android app grew since: `categories.js`
(`CategoryShelf`: pinned in pin order, hidden, the lists that are always
there), `episodes.js` (`EpisodeOrder`), `guidegrid.js` (`GuideGrid`),
`find.js` (`SearchModel`), `mac.js`, `sizes.js`, and three that are the
page's own: `deck.js` (what is playing and how large), `hold.js` (a held
key, a long press and a right click are one thing), `engine.js` (which way a
stream is played in the browser in hand, and whether to ask for HLS).

Screens stack; the browser's own Back pops one. There is one `<video>`, at
the root, that outlives them (`deck.js`, `screens/player.js`): it fills the
screen, taking the keys and one step of history, or sits over whatever
element a screen marks `data-deck-slot` (the pane beside the channel list,
the corner of the bar, the strip above a phone's sections). Leaving the
whole screen keeps a channel playing small and stops anything else. It is
unlocked for sound by the first key or touch and never recreated, which is
what an iPhone needs to let a second channel start without a second tap.

What is remembered goes through `kept.js`, which looks like `localStorage`
to its users and writes through to the server (`keep`); only the portal last
open and the choice of view stay in the browser.

### 17.4 Testing

Three layers, as SAND Vault has: Go tests beside the code (the protocol
against the recorded fixtures, the relay against local upstreams, the API
against `fakeportal` over real HTTP); the page's modules under node; and
`server/e2e`, which starts the binary with `--demo` and drives the app in
Chromium: once at a television's size by keyboard alone, once at a phone's
by touch, and once with Media Source Extensions taken away and Safari's name
put on, so that channels must arrive as HLS and be played by the browser
itself. It asserts that frames were decoded and the clock moved for HLS, a
transport stream (both ways) and an MP4, that focus lands where a remote
user expects, that what a finger hits is 44 px and what it types into is
16 px, and that nothing was logged or blocked by the page's own security
policy. `scripts/quickstart_test.sh` runs the installer for real into a
directory standing in for `/`, with a stand-in `systemctl` that starts the
installed binary: a first install, a re-run that keeps the settings and
copies the data, a release refused for a bad checksum and then installed, an
upgrade that will not start being undone with its data, a clone, and an
uninstall that keeps the portals. Saving is walked too: a share set up and a wrong password turned
away, a film and a series saved at a held OK and at a long press and then
read back from the share whole, a channel recorded, stopped and kept. It has
not been run in Safari, and saving has not been run against a real SAND
Harbor.

### 17.5 Limits

- Nothing is re-encoded. A browser with no decoder for what a channel sends
  (MPEG-2 video, MPEG Layer II sound, AC-3 outside Safari, HEVC where the
  device lacks it) plays it silent or not at all, and Safari reads no MKV.
  The remedy is the one SAND Vault uses, `ffmpeg` on the server when it is
  installed; it is not built.
- A channel cut into HLS starts a few seconds later than one fed straight
  to the browser: three key frames' worth.
- No Chromecast: its sender script must come from Google at every start,
  which the page's content policy and a home network both rule out. AirPlay
  is offered where Safari has somewhere to send to.
- Plain `http` and, by default, no password: a box for a home network.
- Not run on a Raspberry Pi or an iPhone yet: the binary is cross-compiled
  and the page is tested in desktop Chromium. HDMI-CEC remotes, the kiosk
  autostart on Raspberry Pi OS and Safari itself are untried.

### 17.6 Keeping the two apps in step

`docs/FEATURES.md` lists what Cobalt TV does, a row a feature, a column an
app. `parity.Parse` reads it; `parity.Gaps` reports a row that is not `yes`
twice and gives no reason; `parity.Unaccounted` reports a change that
touches `app/src/main/` or `server/internal/webui/app/` and neither changes
the list nor says `Parity:` in a commit message. `cmd/parity` hands them the
file and git's answers, and `.github/workflows/parity.yml` runs it on every
pull request. `CLAUDE.md` states the rule for whoever makes the next change.

## 18. Going by a VPS

Portals and stream servers mostly speak `http`, often at a bare address with no certificate to be
had, so encrypting to them is not on offer. What is: a machine of the user's own elsewhere, reached
over SSH, that opens the connections. Both apps do it by the same rules, Go in `server/internal/`
(`route`, `tunnel`, `vps`) and Kotlin in `vps/`, and run the same scripts on the VPS
(`server/internal/vps/remote/`, packed into both).

- **One way out.** Everything fetched for a portal is dialled by a `Router`, and nothing else is.
  Turning it closes what is open and fails what is being opened. When the way it is told to go does
  not work, the connection fails; it is never tried straight. Hosts are passed on by name, never
  looked up at home. That is what makes the count on the diagnostics screen evidence: it is made
  where the connections are. The share is dialled apart from it, as it is at home.
- **A tunnel and not a relay.** The VPS opens connections (`direct-tcpip`) and knows nothing of
  portals, so live TV, films and downloads all work and nothing is stored there. The Cobalt that is
  installed on it is a spare with a copy of the settings, not part of the path.
- **Setup changes nothing at home until all of it has worked**, and goes back if the last check
  fails. The portals are tried first, from the VPS and, when that fails, from home, to tell a VPS
  that is turned away from a portal that is down.
- **Failing closed.** The proxy is on before anything can be fetched. The server will not start with
  a `vps.json` it cannot read; the Android app keeps "on" apart from the sealed rest, and lets
  nothing out if the seal cannot be opened.
- **Two rights, one key.** The key is the user's admin's while setting up; then it is taken out, and
  is `cobalt-tunnel`'s, `restrict,port-forwarding,command="/bin/false"`.
- **Nothing is asked of GitHub** for the installing, as the repository may be private: the source
  goes over SSH, laid out as a checkout, and the quick start builds that.
- **sshj on Android**, for its windows (ConnectBot's library allows 30 KB in flight, 2.4 Mbit/s over
  100 ms) and because one slow connection holds up no other. BouncyCastle is left out; `Curves`
  names the two things a device may lack. TLS over it needs a real socket on older Androids, so each
  connection goes through a loopback pair of its own.

### 18.1 Clients, a primary, policies and what was watched

Several clients can go by one VPS: an Android device is one, and so is a Cobalt server with all its
screens. The Cobalt on the VPS is what they have in common, each reaching it down its own tunnel, so
it keeps what is shared: `server/internal/control` (clients, the primary, policies) and
`server/internal/audit` (what was played), served under `/api/control/` (`server/internal/api/control.go`).
The clients' side is `server/internal/vps/control.go` and, in Kotlin, `vps/…/Control.kt` and `VpsProxy`.

- **A client is an id and a token**, given once when it first asks; the VPS keeps only a hash.
  One the VPS no longer knows is made known again, as a new client under no policy.
- **In charge.** While nobody is the primary, every client has the primary's rights (`InCharge`),
  leaving the proxy among them; once one client takes the part, only it has. The VPS says which in
  each client's standing, so clients do not work it out for themselves.
- **The primary** writes policies, assigns them, and reads what was watched. `CanClaim` is the whole
  rule: nobody is, or the claimant is, or the primary's last-accessed time is more than a week ago
  (or it has none). Last accessed is when a client last played something by the VPS; it is set when
  the client tells the VPS what it played, and is shown to the primary for every client.
- **A policy** is rules, each narrowing one section (`live`, `vod`, `series`, …) of one portal to
  some categories. A portal is known by its address without the scheme (`PortalKey`), so the same
  portal is the same on every client. A section with no rule is as the portal has it.
- **Enforcement is in the clients**, because the VPS is a tunnel and sees nothing: the Go server
  narrows `/live`, the library's categories and its lists (`api/restrict.go`, `api/narrowed.go`);
  the Android app does the same in `browse/Restriction.kt`. Only lists and searches are narrowed.
  "All" of a narrowed section is its categories laid end to end, never the portal's own "all".
- **What was last heard holds.** A client keeps its standing and policy with what it knows of the
  VPS, so a tunnel that is down, or a restart, does not lift a policy.
- **Leaving the proxy** (switching it off, forgetting the VPS) is for the primary and for clients it
  allows (`direct`). A client that has never been told how it stands may leave: nothing has said
  otherwise, and an install from before there were clients must not be locked in.
- **What was played** waits in an outbox on the client until the VPS takes it, is kept a year in a
  file a month, and is read a page at a time, newest first, by a sequence number.
- **Versions cross.** A client asks an older Cobalt on the VPS and gets a 404: it then does without
  (`Unsupported`), and is not held. An older client is simply one the VPS never hears from. See
  "Clients and the VPS must work across versions" in `CLAUDE.md`.

Limits: a policy is kept by the app it applies to, so someone who can install another app, or reach
the portal some other way, is not bound by it. A client whose proxy is off hears nothing new from
the VPS. A client that is not allowed to leave and whose VPS is gone for good has to be set up
again, or forgotten by reinstalling. Clients are named for their device and cannot be renamed.

### 18.2 Limits

The last stretch is as it was, and the VPS's host can see it. A Chromecast fetches for
itself, so casting is off while the proxy is on. An Android older than 13 cannot check an Ed25519
host key, and says so if a VPS has no other. What the screens remember is copied from the web app only.
