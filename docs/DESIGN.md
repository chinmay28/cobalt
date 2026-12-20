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
- Recording, timeshift and catch-up.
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
└── app/              # Compose for TV screens, navigation, DI wiring
```

Dependency direction: `app → {catalog, profiles, player} → stalker-client`.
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
- Nothing is sent anywhere except the configured portal. No analytics.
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
- **App tests.** Robolectric walkthroughs run the real app against a fake portal
  on MockWebServer: profile validation, the MAC keypad, login, browsing by genre,
  watching, channel up, and focus returning to the playing channel. They also draw
  `docs/screenshots`.

