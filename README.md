# ipstb

A native Android TV / Fire TV IPTV client for Stalker Middleware portals.
Enter a portal URL and your registered MAC address, and it streams live TV like a MAG set-top box.
Built with Kotlin, Media3 (ExoPlayer) and Compose for TV, and dressed in SAND TV's look:
a navy ground, one amber accent, and focus you can see from the sofa.

Use only with an IPTV provider you are subscribed to.

| | |
|---|---|
| ![Channels](docs/screenshots/4-browse.png) | ![Player](docs/screenshots/6-player.png) |
| ![MAC keypad](docs/screenshots/3-mac-keypad.png) | ![MAC not registered](docs/screenshots/9-mac-not-registered.png) |

The screenshots are drawn by the app's own walkthrough tests (`app/src/test/.../ui`),
which run the real app under Robolectric against a fake portal.

## Install on a Fire TV

1. On the Fire TV: *Settings → My Fire TV → Developer options*, and allow apps from
   unknown sources (for the Downloader app, or ADB debugging for `adb`).
2. Download the APK from the [latest release](https://github.com/chinmay28/ipstb/releases/latest)
   (`https://github.com/chinmay28/ipstb/releases/latest/download/ipstb.apk`), or build it (below).
3. `adb connect <fire-tv-ip> && adb install -r app/build/outputs/apk/release/app-release.apk`,
   or serve the APK on your network and open it in Downloader.

Fire OS 6 and later (2nd-gen Fire TV Stick 4K / 4K Max and newer). Vega OS devices cannot
install third-party apps.

## Using it

Add a portal: a name, the portal address (`http://host:port/c/` and the other usual shapes
all work) and the MAC address, keyed in on a hex keypad. ipstb finds the portal's API, logs
in as a MAG box, and opens the channel list. It opens straight into the last portal next time,
with the channel you watched last playing in the preview.

| Key | Channel list | Full screen |
|---|---|---|
| D-pad | Genres (left), channels | ▲▼ next / previous channel |
| OK | Watch full screen | Show or hide the channel banner |
| 0–9 | Jump to that channel number | Jump to that channel number |
| ◀◀ (or Last / Previous) | Last channel | Last channel |
| Back | Portals | Banner off, then back to the list (still playing) |

## Build

JDK 17+ and the Android SDK (`ANDROID_HOME` or `local.properties`).

```bash
./gradlew check            # unit tests in every module, the app walkthroughs, lint
./gradlew assembleRelease  # app/build/outputs/apk/release/app-release.apk
./gradlew :stalker-cli:run --args="http://portal.example/c/ 00:1A:79:12:34:56"
```

`stalker-cli` logs in to a real portal from a terminal and prints genres, channels and a
stream link: the protocol end to end with no TV in the way.

Releases are cut by `.github/workflows/release.yml`: when a push to `main` finds a new
section on top of [`CHANGELOG.md`](CHANGELOG.md) (`## v0.1.9`, say) that has no release yet,
it builds the APK and publishes that release with it attached as `ipstb.apk`. Any other
push is skipped.
A release is signed with the key in `ANDROID_KEYSTORE` / `ANDROID_KEYSTORE_PASSWORD`
(alias `ipstb`, or `ANDROID_KEY_ALIAS`) when set, and with the debug key otherwise.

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
