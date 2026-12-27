# Cobalt TV

A native Android TV / Fire TV IPTV client for Stalker Middleware portals, which works on an
Android phone or tablet too.
Enter a portal URL and your registered MAC address, and it streams live TV, the video club,
series, radio, karaoke and the audio club like a MAG set-top box. Built with Kotlin, Media3
(ExoPlayer) and Compose for TV for the Fire TV remote, in cobalt: the icon's deep navy, cobalt
blue `#0047AB`, and a bright cobalt focus ring you can see from the sofa.

Use only with an IPTV provider you are subscribed to.

| | |
|---|---|
| ![Channels](docs/screenshots/7-browse-playing.png) | ![Player](docs/screenshots/6-player.png) |
| ![The guide, every channel against the clock](docs/screenshots/26-guide-grid.png) | ![Categories: pinned, put in order, hidden](docs/screenshots/24-category-sheet.png) |
| ![The library as a wall of posters](docs/screenshots/11-video-club.png) | ![Continue watching](docs/screenshots/27-continue-watching.png) |
| ![An episode, with the ones either side of it](docs/screenshots/28-next-episode.png) | ![The library, searched from inside a category](docs/screenshots/25-video-club-search.png) |
| ![MAC keypad](docs/screenshots/3-mac-keypad.png) | ![MAC not registered](docs/screenshots/9-mac-not-registered.png) |

On a phone, the same app lays itself out for a finger:

| | | | |
|---|---|---|---|
| ![Channels on a phone](docs/screenshots/p2-browse.png) | ![Categories on a phone](docs/screenshots/p11-categories.png) | ![Guide on a phone](docs/screenshots/p3-guide.png) | ![The library on a phone](docs/screenshots/p4-video-club.png) |
| ![Live TV full screen on a phone](docs/screenshots/p12-player.png) | ![A film on a phone](docs/screenshots/p14-film-player.png) | ![The grid guide on a phone](docs/screenshots/p13-guide-grid.png) | ![Search on a phone](docs/screenshots/p5-search.png) |

Films, whole series and live recordings can be **saved** in the background: to
[SAND Harbor](https://github.com/chinmay28/SandHarbor), a NAS or any other WebDAV share on your
network, or to the device itself:

| | |
|---|---|
| ![A download's preview](docs/screenshots/18-download-preview.png) | ![Downloads](docs/screenshots/20-downloads.png) |
| ![How long to record](docs/screenshots/21-record.png) | ![Where to save, in Settings](docs/screenshots/17-save-to-sand.png) |

The screenshots are drawn by the app's own walkthrough tests (`app/src/test/.../ui`),
which run the real app under Robolectric against a fake portal.

There is also **Cobalt TV for a Raspberry Pi**: the same app as a web app, with the small
server it needs, in one Go binary. The Pi plugged into the television opens it full screen
for a remote; every phone and laptop on the network gets it in a browser, and an iPhone gets
it as a home-screen app, laid out for a thumb. See [`server/`](server/README.md).

On the Pi, one command installs it as a service, and the same command upgrades it:

```sh
curl -fsSL https://raw.githubusercontent.com/chinmay28/cobalt/main/scripts/quickstart.sh | sudo bash
```

(`… | sudo bash -s -- --kiosk` for the Pi behind the television, `--uninstall` to take it away;
[the rest](server/README.md#install-on-a-raspberry-pi).)

The two apps do the same things. [`docs/FEATURES.md`](docs/FEATURES.md) lists them side by
side, with the reason beside every difference, and CI fails a change that lets them drift.

| | |
|---|---|
| ![Channels in a browser](docs/screenshots/web-1-live-tv.png) | ![A film in a browser](docs/screenshots/web-5-film.png) |

## Install on a Fire TV

1. On the Fire TV: *Settings → My Fire TV → Developer options*, and allow apps from
   unknown sources (for the Downloader app, or ADB debugging for `adb`).
2. Download the APK from the [latest release](https://github.com/chinmay28/cobalt/releases/latest)
   (`https://github.com/chinmay28/cobalt/releases/latest/download/cobalt.apk`), or build it (below).
3. `adb connect <fire-tv-ip> && adb install -r app/build/outputs/apk/release/app-release.apk`,
   or serve the APK on your network and open it in Downloader.

Fire OS 6 and later (2nd-gen Fire TV Stick 4K / 4K Max and newer). Vega OS devices cannot
install third-party apps.

## Install on an Android phone or tablet

Download `cobalt.apk` from the [latest release](https://github.com/chinmay28/cobalt/releases/latest)
on the phone and open it; Android asks once to allow installs from the browser. Android 7.1 and
later. It is the same APK as the Fire TV's.

## TV or phone: one app

Cobalt TV works out what it is running on when it starts. A Fire TV, an Android TV or Google TV
box, or anything without a touchscreen gets the TV layout, driven by the remote. A phone or tablet
gets touch:

- **On a phone** every screen is one column, with **Live TV, Guide, Library, Search and Settings
  along the bottom**. The categories, the library's sections and the guide's channels and days are
  chips to swipe through; the first chip, *Categories*, opens the whole list. The channel playing
  sits above the bottom bar on every one of those screens, as a mini-player to tap for full screen
  or to stop. A tablet held sideways keeps the TV's side-by-side layout, driven by touch.
- **Tap** where the remote presses OK, and **long-press** where it holds OK (pin a category, a
  programme from the start, save a film). The ★ at the end of a channel's row makes it a
  favourite with a tap. Back is the phone's Back.
- **Live TV full screen** turns sideways and hides the system bars. Tap for the controls:
  previous channel, pause and next channel in the middle of the picture, the way back at the top
  left, and Favourite, Record, Last, Guide and Stop under the banner. Swipe up or down for the
  next or previous channel.
- **A film or episode**: tap for the controls, the same round ones as live TV: back 10 seconds,
  pause and on 30 seconds in the middle of the picture, the way back at the top left. Tap or drag
  along the bar to seek. An episode has the one before and the one after as buttons under the bar.
- **Cast** to a Chromecast or Google TV with the floating cast button (phones and tablets with Google
  Play services). What is playing moves to the TV, and channels and films you choose then play there;
  Stop casting brings it back to the phone. The TV fetches the stream itself, without the MAG headers
  Cobalt TV sends, and plays HLS and MP4 best: a stream server that insists on the headers, or a plain
  MPEG-TS channel, may not cast.

## Using it

Add a portal: a name, the portal address (`http://host:port/c/` and the other usual shapes
all work) and the MAC address, keyed in on a hex keypad. Cobalt TV finds the portal's API, logs
in as a MAG box, and opens the channel list. It opens straight into the last portal next time,
with the channel you watched last playing in the preview.

**Live TV, Guide, Library and Search** are along the top of every screen (along the bottom on a
phone), with Settings and what is being saved beside them, so each is one step from any other.

**Categories** can be many. Hold OK on one (long-press on a phone) to **pin** it to the top of the
list; **≡ Menu** on the remote, or *Pin & hide…* under the list (the *Categories* chip on a phone),
opens all of them, to find one by name, pin it, move a pinned one **up or down** (▲ ▼ beside it), or
**hide** it. ≡ Menu opens the same list over the picture while a channel plays full screen. A hidden live category's channels leave *All* too; search and
channel numbers still find them. Each category says how many channels it has. **Recent** lists the
channels you watched last, and the portal reopens on the list you left it on. Left from the
channels goes back to the category you chose, Right to the channel you were on. Pins and hidden
categories are kept per portal, for live TV and for each section of the library.

**Library** opens the portal's other sections: Video club, Series, Radio, Karaoke and Audio club,
whichever the portal offers. Categories down the left, titles in the middle (more load as you
scroll), the focused title's details on the right. On a TV, where the portal has posters for at
least half of what is listed, the titles are a **wall of posters**; *List* and *Posters* beside the
search switch between the two, and the choice is remembered. OK plays a film or opens a series into
its seasons and episodes; Back goes up a level, then to live TV. **Search Video club** (or whichever
section is open) is beside the list at every level, inside a category or a series: it looks through
the category you are in and no further (in *All*, the whole section), and Back returns to where you
were.

A film or episode left part-way is remembered **on the device, with the app closed too**, and starts
there next time. **Continue watching** is the first category of the Video club and of Series once
there is something in it, the last left first, each with how much is left; a title left part-way
has the same mark wherever it is listed. One watched to its end (the last minute or so) leaves the
list. The last thirty are kept per portal, and go with the portal when it is deleted.

**Episodes follow on.** While an episode plays, ▼ goes to the one before and the one after, by
name, under the bar, and Channel ▲▼ steps to them without it. When an episode ends, *Next:* and
its name is the first thing offered, one press away; nothing starts by itself. The episodes are the
season's own, in the portal's order, and stop at the season's end.

**Guide** on a TV is a **grid**: the channels of the list you were on down the side, the next three
hours across, each programme as wide as it is long and what is on now filled as far as now. OK on a
programme on now watches the channel; hold OK for that channel's whole day. *One channel* (the
default on a phone, where *All channels* is a tap away) shows a channel's day, back as far as the
portal keeps it for catch-up (⟲) and on to tomorrow: OK on a programme on now watches the channel;
on one that has ended, plays it back from the portal's archive; hold OK on the one on now to start
it from the beginning. The view last chosen is remembered. The grid asks the portal for every
channel's guide at once; where a portal does not answer that, or has more than 1500 channels, each
row shows its channel's now and next instead.

Hold OK on a channel to make it a **favourite** (★). Favourites are kept on the portal, so every box
on the account shares them; **★ Favourites** under *All* lists them.

**Search** finds channels by name or number, and the video club's films and series by title, from
any screen.

### Going by a VPS

**Settings → Set up VPS proxy** sends everything Cobalt TV fetches from your portals through a
server of your own, over SSH, so that your internet provider does not see it and your portal does
not see your home. Say which VPS, add the key you are shown to it (a television shows it as a QR
code for a phone), and the app does the rest with a bar to watch: it checks that your portal answers
from there, installs Cobalt TV on it, copies your portals, starts the tunnel and checks it. Nothing
goes round the tunnel, and **Diagnostics** counts what went which way. Each device has a key and a
tunnel of its own, and any number of them can use one VPS. While it is on, casting to a Chromecast
is off: it fetches the video itself, and would go round. What else there is to know of it is in
[server/README.md](server/README.md#going-by-a-vps).

| | |
|---|---|
| ![The key, to add to the VPS](docs/screenshots/31-vps-key.png) | ![Setting the VPS up](docs/screenshots/32-vps-setting-up.png) |

### Saving films and recordings

Cobalt TV can save what the portal plays to one place, chosen in **Settings → Where to save**:

- **A share on the network**: any WebDAV share. [SAND Harbor](https://github.com/chinmay28/SandHarbor)'s
  (`sand serve --webdav`), a NAS's (Synology, QNAP and others have WebDAV to turn on), Nextcloud,
  `rclone serve webdav`. Give its address (`http://192.168.1.20:8123/dav/`, or `…/sub/<name>/` for
  a SAND sub vault) and the password that opens it, and the user if the server has users (SAND has none). *Save and test*
  writes a small file there and removes it. Nothing is kept on the TV stick or phone on the way.
- **This device**: its Downloads folder (`Download/Cobalt TV`, where a player or a file manager
  finds what is saved), or a USB drive or SD card plugged into it. On a drive, Android lets an app
  write only to its own folder, and removes that folder if the app is uninstalled.

Then:

1. Choose the place, as above.
2. **Hold OK** (long-press on a phone) on a film, a series, a season or an album in the video club,
   or choose **↓ Download all** for the whole list on show. A preview counts the files and adds up
   their sizes, as the portal reports them, before anything is sent; *Download* queues them.
3. **Hold OK while watching a channel** (● Record on a phone) to record it: 30 minutes to 12 hours,
   or to the end of the programme on now. Recordings land in `Recordings/` as MPEG-TS.
4. **Downloads** (on the top bar on a TV, in the library and Settings on a phone; a **↓** and a
   count show beside it while something is being saved) shows what is under way, waiting and done, and how fast each active
   download is going, with Cancel, Try again and Remove; a recording can be stopped early and kept.
   Pause all, Resume all and Cancel all do it to every download at once, and leave a recording alone.

Files are read from the portal's stream server and sent on as they arrive, **in parts**: each part
is held in memory and handed on before the next is read. How a place takes them differs:

- **SAND Harbor** (and any share that says it takes a file in parts) confirms each part. If the
  network drops, the app is killed or the device restarts, the transfer asks the share how far the
  file got and carries on from the last whole part. The part size follows the link (about eight
  seconds of it, between 1 and 16 MiB).
- **A folder on the device** is appended to, as `.<name>.part` until the file is whole, and is
  carried on from what is there.
- **Any other WebDAV share** is sent each file in one request, as `.<name>.part`, and the file is
  given its name when the last byte has landed, so a half-sent film is never mistaken for a whole
  one. Such a server cannot be asked how far a file got: a file that is interrupted or paused
  **begins again**, and a recording that is cut off keeps nothing. *Save and test* says when a
  share is of this kind.

A file already there at the same path and size is not sent again, so saving a folder twice only
fetches what is new.

Saving carries on **with the app closed**: a foreground service keeps the process, the CPU and the
Wi-Fi up, shows progress in a notification, and keeps the portal session alive. Films go one at a
time; a recording runs alongside. Things to know:

- One place at a time: everything queued goes to the place set in Settings.
- A NAS is reached over WebDAV. SMB and NFS are not spoken; on the web app a NAS mounted on the
  server is a folder like any other.
- A recording's length is not known beforehand, so a plain WebDAV server must accept a `PUT`
  without a `Content-Length`. Most do; one that does not says so and the recording fails.
- A recording is a second stream. On an account that allows one stream at a time, the channel on
  screen may stop while one records, or the recording may be refused.
- Sizes come from the stream server. An HLS stream has no size until it has been read, and is saved
  as the MPEG-TS it is made of.
- The share's password is kept on the device, sealed with a key from the Android Keystore where
  the device has one.

The version (`v2026.12.17`: the commit's year and month, then the commit count) is on the portal list
beside the developer badge; OK on the badge shows it large.

On the Fire TV remote:

| Key | Channel list | Live, full screen | Film or episode |
|---|---|---|---|
| D-pad | Categories (left), channels; ▲ from the top of a list for Live TV · Guide · Library · Search | ▲▼ next / previous channel | ◀ back 10 s, ▶ on 30 s, ▲ show the bar, ▼ the episodes either side |
| Select | Watch full screen | Show or hide the channel banner | Pause / play |
| Hold Select | On a channel: favourite, or not. On a category: pin, or unpin | Record the channel | |
| ▶❚❚ | Last channel | Last channel | Pause / play |
| ◀◀ ▶▶ | Previous / next channel | Previous / next channel | Back 10 s / on 30 s |
| Channel ▲▼ | Next / previous channel | Next / previous channel | Next / previous episode |
| ≡ Menu | Categories: find, pin, order, hide (in the library too) | Categories, over the picture | Show the bar |
| Guide | The guide | The guide | |
| Live | | Back to the channel list | |
| 0–9 (Fire TV Edition) | Jump to that channel number | Jump to that channel number | |
| Back | Portals | Banner off, then the list (still playing) | Back to the list, remembering where |

## Build

JDK 17+ and the Android SDK (`ANDROID_HOME` or `local.properties`).

```bash
./gradlew check            # unit tests in every module, the app walkthroughs, lint
./gradlew assembleRelease  # app/build/outputs/apk/release/app-release.apk
./gradlew :stalker-cli:run --args="http://portal.example/c/ 00:1A:79:12:34:56"
```

`stalker-cli` logs in to a real portal from a terminal and prints genres, channels and a
stream link: the protocol end to end with no TV in the way.

Versions are `vYEAR.MONTH.PATCH`, as in SAND Harbor's apps: the commit's year and month, and the
commit count, which is also the APK's `versionCode`. [`scripts/version.sh`](scripts/version.sh)
works it out for every build (`scripts/version_test.sh` tests it); a shallow clone builds as patch
0, which is never released.

Releases are cut by `.github/workflows/release.yml`: when a push to `main` builds a version that
[`CHANGELOG.md`](CHANGELOG.md) has a section for (`## v2026.12.17`, say), it builds the APK and
publishes that release with it attached as `cobalt.apk`. Any other push is skipped. A tag `v…` or a
manual run publishes too, and fails if the changelog does not name the version.
A release is signed with the key in `ANDROID_KEYSTORE` / `ANDROID_KEYSTORE_PASSWORD`
(alias `cobalt`, or `ANDROID_KEY_ALIAS`) when set, and with the debug key otherwise.

## Layout

```
stalker-client/  pure Kotlin/JVM: the portal protocol, no Android
stalker-cli/     a terminal smoke test on top of it
profiles/        Profile model, editor validation, DataStore persistence
catalog/         channel cache in Room (12 h), now/next cache (15 min, paced)
player/          retry rules (PlaybackSupervisor) and the Media3 wrapper
webdav/          pure Kotlin/JVM: a WebDAV share, sent a file in parts (SAND Harbor's) or whole (any other)
webdav-fake/     that share on MockWebServer, to test against
vps/             pure Kotlin/JVM: the one way out to the portals, straight or by a VPS, and its setup
vps-fake/        a VPS to test against: a real SSH server, and a Cobalt for it to install
transfers/       pure Kotlin/JVM: the queue of files and recordings on their way to the share
app/             Compose for TV screens, navigation, wiring, the background service
server/          Go: the portal protocol again, a stream relay and the web app, for a Raspberry Pi
```

Dependencies point one way: `app → {catalog, profiles, player, transfers} → stalker-client`,
and `transfers → webdav`.
`server/` stands apart: a Go module of its own that shares nothing with the Gradle build but
the portal's recorded answers (`stalker-client/src/test/resources/fixtures`), which both
implementations of the protocol are tested against.
The design is in [docs/DESIGN.md](docs/DESIGN.md).
