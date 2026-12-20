# Changelog

Each section below is the body of a GitHub release, and the newest one is what
publishes: when a push to `main` finds a section on top whose version has no
release yet, `.github/workflows/release.yml` builds the APK and publishes that
release with it attached. To cut a release, add a section above the others.

## v0.1.10

### Diagnostics on the TV

When a portal turns the app away, **Details** on that screen (or *Settings →
Show diagnostics*) lists every request the app sent the portal and the answer
it got back: the call, the HTTP status, the answer, the query and the headers,
newest first. Up and Down on the remote scroll through them. Nothing needs a
computer or `adb`.

## v0.1.9

The first release with an APK to sideload: **`ipstb.apk`**. On the Fire TV, open
`https://github.com/chinmay28/ipstb/releases/latest/download/ipstb.apk` in the
Downloader app, or `adb install -r ipstb.apk`.

- Profiles: a portal URL and MAC per profile, entered on the TV with a keypad.
- Browse live channels by genre and watch them, with channel up/down.
- AC-3 and other audio the stick cannot decode is played through FFmpeg.
