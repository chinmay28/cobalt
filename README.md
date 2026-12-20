# Cobalt

A native Android TV / Fire TV IPTV client for Stalker Middleware portals, which works on an
Android phone or tablet too.
Enter a portal URL and your registered MAC address, and it streams live TV, the video club,
series, radio, karaoke and the audio club like a MAG set-top box. Built with Kotlin, Media3
(ExoPlayer) and Compose for TV for the Fire TV remote, in cobalt: the icon's deep navy, cobalt
blue `#0047AB`, and a bright cobalt focus ring you can see from the sofa.

Use only with an IPTV provider you are subscribed to.

| | |
|---|---|
| ![Channels](docs/screenshots/4-browse.png) | ![Player](docs/screenshots/6-player.png) |
| ![MAC keypad](docs/screenshots/3-mac-keypad.png) | ![MAC not registered](docs/screenshots/9-mac-not-registered.png) |

On a phone, the same app lays itself out for a finger:

| | | | |
|---|---|---|---|
| ![Channels on a phone](docs/screenshots/p2-browse.png) | ![Guide on a phone](docs/screenshots/p3-guide.png) | ![Video club on a phone](docs/screenshots/p4-video-club.png) | ![Search on a phone](docs/screenshots/p5-search.png) |

The screenshots are drawn by the app's own walkthrough tests (`app/src/test/.../ui`),
which run the real app under Robolectric against a fake portal.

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

Cobalt works out what it is running on when it starts. A Fire TV, an Android TV or Google TV
box, or anything without a touchscreen gets the TV layout, driven by the remote. A phone or tablet
gets touch:

- **On a phone** every screen is one column: the genres, a video club section's categories, the
  guide's channels and days are chips to swipe through; the channel playing sits above the list
  as a mini-player to tap for full screen. A tablet held sideways keeps the TV's side-by-side
  layout, driven by touch.
- **Tap** where the remote presses OK, and **long-press** where it holds OK (a favourite, a
  programme from the start). Back is the phone's Back.
- **Live TV full screen** turns sideways and hides the system bars. Tap for the banner, with
  buttons for the next, previous and last channel, the guide and the channel list; swipe up or
  down for the next or previous channel.
- **A film or episode**: tap for the bar; tap or drag along it to seek, or use ⟲ 10 s and 30 s ⟳.
- **Pause and stop live TV** from the banner; the mini-player has a stop button too.
- **Cast** to a Chromecast or Google TV with the floating cast button (phones and tablets with Google
  Play services). What is playing moves to the TV, and channels and films you choose then play there;
  Stop casting brings it back to the phone. The TV fetches the stream itself, without the MAG headers
  Cobalt sends, and plays HLS and MP4 best: a stream server that insists on the headers, or a plain
  MPEG-TS channel, may not cast.

## Using it

Add a portal: a name, the portal address (`http://host:port/c/` and the other usual shapes
all work) and the MAC address, keyed in on a hex keypad. Cobalt finds the portal's API, logs
in as a MAG box, and opens the channel list. It opens straight into the last portal next time,
with the channel you watched last playing in the preview.

**Video club** (top of the channel list) opens the portal's other sections: Video club, Series,
Radio, Karaoke and Audio club, whichever the portal offers. Categories down the left, titles in
the middle (more load as you scroll), the focused title's poster and details on the right. OK plays
a film or opens a series into its seasons and episodes; Back goes up a level, then to live TV. A
film left part-way starts where you left it next time.

**Guide** shows a channel's whole day, back as far as the portal keeps it for catch-up (⟲) and on
to tomorrow. OK on a programme on now watches the channel; on one that has ended, plays it back from
the portal's archive; hold OK on the one on now to start it from the beginning.

Hold OK on a channel to make it a **favourite** (★). Favourites are kept on the portal, so every box
on the account shares them; **★ Favourites** under *All* lists them.

**Search** finds channels by name or number, and the video club's films and series by title.

The version (`v2026.12.17`: the commit's year and month, then the commit count) is on the portal list
beside the developer badge; OK on the badge shows it large.

On the Fire TV remote:

| Key | Channel list | Live, full screen | Film or episode |
|---|---|---|---|
| D-pad | Genres (left), channels | ▲▼ next / previous channel | ◀ back 10 s, ▶ on 30 s, ▲▼ show the bar |
| Select | Watch full screen | Show or hide the channel banner | Pause / play |
| Hold Select | Favourite, or not | | |
| ▶❚❚ | Last channel | Last channel | Pause / play |
| ◀◀ ▶▶ | Previous / next channel | Previous / next channel | Back 10 s / on 30 s |
| Channel ▲▼ | Next / previous channel | Next / previous channel | |
| ≡ Menu | Settings | Settings | Show the bar |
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
app/             Compose for TV screens, navigation, wiring
```

Dependencies point one way: `app → {catalog, profiles, player} → stalker-client`.
The design is in [docs/DESIGN.md](docs/DESIGN.md).
