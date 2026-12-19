# Changelog

Releases are `v0.1.PATCH`, where the patch number is the repository's commit
count: the same number the app is stamped with as its `versionCode`.

Each section below is the body of the corresponding GitHub release, and is what
publishes it: when a push to `main` builds a version that has a section here,
`.github/workflows/release.yml` builds the APK and publishes the release with it
attached. A heading must name the version exactly.

## v0.1.9

The first release with an APK to sideload: **`ipstb.apk`**. On the Fire TV, open
`https://github.com/chinmay28/ipstb/releases/latest/download/ipstb.apk` in the
Downloader app, or `adb install -r ipstb.apk`.

- Profiles: a portal URL and MAC per profile, entered on the TV with a keypad.
- Browse live channels by genre and watch them, with channel up/down.
- AC-3 and other audio the stick cannot decode is played through FFmpeg.
