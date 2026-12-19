# Changelog

Each section below is the body of a GitHub release, and the newest one is what
publishes: when a push to `main` finds a section on top whose version has no
release yet, `.github/workflows/release.yml` builds the APK and publishes that
release with it attached. To cut a release, add a section above the others.

## v0.1.9

The first release with an APK to sideload: **`ipstb.apk`**. On the Fire TV, open
`https://github.com/chinmay28/ipstb/releases/latest/download/ipstb.apk` in the
Downloader app, or `adb install -r ipstb.apk`.

- Profiles: a portal URL and MAC per profile, entered on the TV with a keypad.
- Browse live channels by genre and watch them, with channel up/down.
- AC-3 and other audio the stick cannot decode is played through FFmpeg.
