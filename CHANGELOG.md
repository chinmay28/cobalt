# Changelog

Each section below is the body of a GitHub release, and the newest one is what
publishes: when a push to `main` finds a section on top whose version has no
release yet, `.github/workflows/release.yml` builds the APK and publishes that
release with it attached. To cut a release, add a section above the others.

## v0.2.0

### Cobalt

ipstb is now **Cobalt**: a new name, your icon on the home screen and a Fire TV
banner, and a cobalt theme (the icon's deep navy, cobalt blue `#0047AB`, and a
bright cobalt focus ring). It installs as a new app (`io.cobalt.tv`): uninstall
ipstb, then download
`https://github.com/chinmay28/cobalt/releases/latest/download/cobalt.apk`.

### Video club, series, radio, karaoke and audio club

**Video club** at the top of the channel list opens the portal's other
sections: categories down the left, titles with posters and details, more
loading as you scroll. OK plays a film, or opens a series into its seasons and
episodes (older portals' numbered episodes too). A film left part-way resumes
where it was. Sections the portal does not offer say so.

### The Fire TV remote

Select or ▶❚❚ pauses a film; ◀ ▶ and ◀◀ ▶▶ skip back 10 s and on 30 s. In live TV,
◀◀ ▶▶ and the channel keys step through channels and ▶❚❚ returns to the last
one. ≡ Menu opens Settings anywhere; Guide and Live go to the channel list.

### Account

Settings shows what the portal says about the account: tariff, expiry and the like.

### "Registered to another box"

A portal that knows the MAC but has it tied to another box's serial number or
device ID ("Device conflict - device_id mismatch") no longer shows as an
unregistered MAC. The app says the MAC belongs to another box, quotes the
portal, and points to the fields to fill in: the serial number, device IDs and
signature of the box or app that works (in STBEmu, *Settings → Profiles → STB
Configuration*).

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
