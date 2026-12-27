# Changelog

Releases are `vYEAR.MONTH.PATCH`, the calendar version SAND Harbor's apps use:
the year and month of the commit, and a patch number that is the repository's
commit count, so `v2026.12.17` is the 17th commit, made in December 2026.
Nobody picks the number: [`scripts/version.sh`](scripts/version.sh) works it
out, the same way for the APK and for the release. Releases before
`v2026.12` used `vMAJOR.MINOR.PATCH` and are listed under their original
numbers.

Each section below is the body of the GitHub release its heading names. A push
to `main` publishes a release only when this file has a section named exactly
the version that commit builds; any other push is an ordinary commit. So a
release commit adds its own section, with the number that commit will have on
`main` (merge it as it is, without squashing, or the count changes).

## v2026.12.73

### A phone, in tiles

Both apps set a phone out in tiles now; a television keeps its lists.

- **Live TV opens on a wall of categories**, a tile to each, two across, each
  in a colour of its own with how many channels it holds. A tap opens one, a
  long-press pins it, and its channels have the way back to the wall. A
  portal reopens on the channels it was left on.
- **Channels are tiles too**: logo, number, a star to tap, and what is on
  now. One button shows them as a list instead, and the choice is kept.
- **A still of what was watched last.** A channel's tile shows what it was
  showing when it was last watched, in place of its logo, and a category's
  tile shows the still of the channel watched last in it. A still is taken a
  few seconds after the picture comes and every half minute while it plays.
  Stills stay on the device or in the browser that took them, the newest 40
  to a portal. A picture that cannot be copied leaves the logo.
- **The library opens on its categories as tiles**, Continue watching first;
  a tap opens one as posters or a list.

### The only portal opens by itself

With one portal, both apps go straight into it. *Other portals* in the web
app's Settings, and *Switch portal* in the Android app's, are the way to the
list.

### Save to a place: SAND, any WebDAV share, or a folder

Saving went only to SAND Harbor's share. Both apps now save films, folders
and recordings to any of:

- **SAND Harbor's share**, as before;
- **any other WebDAV share** (a NAS, Nextcloud, rclone). Such a server cannot
  say how far a file got, so a file that was interrupted or paused begins
  again there; Settings says so when it tries one;
- **a folder**: on the device for Android (Downloads, or the app's folder on
  a USB drive or SD card), on the server for the web app (a disk, a mounted
  NAS). The server's service can write under `/mnt`, `/media` and `/srv`.

What was set up before is kept as it was: a share.

Each release so far is signed with a key of its own, so take the old Android
app off the device before putting this one on.

## v2026.12.68

### Clients of one VPS

Every Android device, and every Cobalt server with all its screens, that goes
by the same VPS is now a client the VPS's Cobalt TV knows by name. Both apps
have all of what follows, under *Clients and restrictions* in Settings and on
the VPS screen.

- **Until a client is the primary, every client is in charge**: each can
  write and give out policies, read what was watched, and switch the proxy
  off. Once one becomes the primary, only it can.
- **A primary client.** Any client can become the primary while nobody is, or
  once the one who is has accessed nothing for a week. The week is counted
  from when the primary last played something by the VPS, and from nothing
  else: a primary that has played nothing yet can be replaced at once.
- **Policies.** The primary writes policies that narrow live TV and each
  section of the library to the categories it chooses, portal by portal, and
  puts any client under one, itself included. A policy narrows what is listed
  and what a search finds. Playing is never refused.
- **Going without the proxy.** Only the primary, or a client the primary
  allows, can switch the VPS proxy off or forget the VPS.
- **What was watched.** Each client tells the VPS what it plays. It is kept
  for a year, and the primary reads it newest first, a page at a time, for
  every client or for one.
- **Client metrics.** The primary sees when each client last accessed
  something, was last seen and was first seen.

### To have it

- **Set the VPS up again** from one client, so that the Cobalt TV on the VPS
  is this version. Until then the apps say the VPS has no clients yet, and
  work as before.
- Nothing is held until a client becomes the primary. From then on, **the
  other clients cannot switch the proxy off unless the primary allows it**,
  so become the primary on the device that is to be in charge.
- A policy is kept by the app it applies to: the VPS carries connections and
  cannot see what is in them. What was left part-way, favourites and recent
  channels are not narrowed; downloads and recordings are not noted.

### From here on

- Clients and the VPS's Cobalt TV work across versions from this release
  onwards: a newer client with an older VPS, and the other way about.

Each release so far is signed with a key of its own, so take the old Android
app off the device before putting this one on.

## v2026.12.61

### Fixes

- **The app opens on a Fire TV again.** From v2026.12.44 on, the Android app
  closed as soon as it was opened on a Fire TV, and on any Android TV older
  than Android 13: it followed the list of what was left part-way before the
  library was there to read. Phones and tablets were not affected. Each
  release so far is signed with a key of its own, so take the old app off
  the device before putting this one on.

## v2026.12.59

### Search

- **A search in the library looks through the category you are in.** Searching
  from inside a category of the video club or the series used to look through
  the whole section. It now finds only what that category holds, from the
  category or from a series opened out of it. *All* is still every category,
  and the Search tab still looks through everything.
- *Continue watching* is searched too, by title, on the device.

### Downloads

- **Clear failed** takes every failed download off the list, including the
  ones that could be tried again, which *Clear finished* leaves.

## v2026.12.56

### Fixes

- **The episode you pick is the one that plays, and the one that is saved.**
  On some portals every episode of a series came out as the same one, to
  watch and to download: the portal chooses the episode by its number, and
  the apps asked for an episode's file without it. Both apps send the number
  now.
- Episodes saved before this are probably all the same video, and are worth
  deleting and saving again. A title in *Continue watching* from before it is
  asked for as it was until it is chosen from its series again.

This is what v2026.12.49 and v2026.12.53 wrongly put down first to kept
connections and then to the provider.

To install it over an earlier version, that has to be uninstalled first, and
its portals set up again. A Cobalt server is brought up to date by running
the quick start again.

## v2026.12.53

### Downloads

- **Pause all, Resume all and Cancel all** on the Downloads screen, in the
  Android app and the web app. They act on every file at once; a recording is
  left alone. A paused file carries on from what the share holds, and stays
  paused over a restart.

### A correction

v2026.12.49 said it had fixed every film playing as the same video. It had
not: that came from the provider's video server, on one account, and is
there in every version and in other apps too. The change itself does no harm
and stays.

To install it over v2026.12.49, that has to be uninstalled first, and its
portals set up again.

## v2026.12.49

### Fixes

- **The film you pick is the one that plays.** In v2026.12.44, on some
  providers, every film and episode came out as the first one played: the app
  reused the last film's connection, and some stream servers answer all that
  is asked on one with the same video. Downloads made with v2026.12.44 may
  hold the wrong film too, and are worth a look.
- **Switching the VPS proxy off** asks a plain question. The first press only
  changed the button before, and left there, the proxy was still on.
- Setting up a VPS waits for another program that is installing software on
  it, up to ten minutes, rather than stopping on *Could not get lock*.
- By the VPS, what is for one `https` server can no longer go down a
  connection to another.

To install it over v2026.12.44, that has to be uninstalled first, and its
portals set up again.

## v2026.12.44

### VPS proxy

**Settings → Set up VPS proxy**, in the Android app and the web app, sends
everything Cobalt TV fetches from your portals through a server of your own,
over SSH.

- Say which VPS, add the key you are shown to it (a TV shows it as a QR code
  too), and the app does the rest with a bar to watch: it checks that your
  portal answers from there, installs Cobalt TV, copies your portals, starts
  the tunnel and checks it. Debian or Ubuntu, with root or `sudo`.
- Nothing goes round the tunnel: when it is down, things stop. *Diagnostics*
  counts what went by the VPS and what went straight.
- Casting is off while it is on: a Chromecast fetches the video itself.
- Between the VPS and a portal that speaks `http` it is still `http`.
- New, and not yet tried with every VPS or provider: some providers turn away
  the addresses of hosting companies, which setup finds out before it installs
  anything.

### Cobalt TV in a browser

A server for a Raspberry Pi, and the page it serves to a television's
browser, a laptop or an iPhone: live TV, guide, library, search and saving to
SAND, as in the Android app. See `server/README.md`.

### Getting around

- Live TV, Guide, Library and Search are one step from anywhere: along the top
  on a TV, along the bottom on a phone.
- **Categories** can be pinned, put in order, hidden and found by name, and
  **Recent** lists the channels watched last.
- **Continue watching**: films and episodes left part-way start where they
  were left, and the episodes either side are offered, by name.
- The guide is a **grid** on a TV, and the library a **wall of posters** where
  the portal has them.

### Fixes

- The episode that was picked is the one that plays, on portals that give
  every episode of a season the same command.
- Episodes the portal cannot be asked for are no longer queued to fail.

## v2026.12.30

### Save to SAND

Save what the portal plays straight to a SAND Harbor WebDAV share on your
network, with nothing kept on the TV stick or phone on the way.

- **Settings → Save to SAND**: the share's address and password, with *Save
  and test*. Needs a SAND Harbor that takes files in parts; against an older
  one, *Save and test* says so.
- **Films, episodes and whole folders**: hold OK (long-press on a phone) on a
  film, series, season or album, or **↓ Download all** for the list on show.
  A preview counts the files and adds up their sizes before anything is sent.
- **Record live TV**: hold OK while watching a channel (● Record on a phone),
  for 30 minutes to 12 hours or to the end of the programme. A recording can
  be stopped early and kept. It is a second stream on the account.
- **In the background**: saving carries on with the app closed, with progress
  in a notification.
- **Picks up where it stopped**: after a dropped link, a closed app or a
  restart, a transfer asks SAND how far the file got and carries on from
  there.
- **Downloads** lists what is under way, waiting and done, with each one's
  speed.

## v2026.12.27

### Films: the video file, as a MAG picks it

A film kept as files now plays its first *video* file, skipping subtitle and
other files, the way Infomir's own video club chooses one.

## v2026.12.25

### Films kept as files play

Some portals keep a film as one or more files rather than under the film
itself: asked for the film, they answer "nothing_to_play". Cobalt now does as
a MAG box does and plays the film's first file. It takes only real file links
from the portal's answer, so a portal that answers with some other list cannot
start the wrong title.

## v2026.12.23

### Cast

A floating cast button on a phone or tablet with Google Play services: pick a
Chromecast or Google TV on the Wi-Fi and what is playing moves there; channels,
films and catch-up you choose then play there, from fresh links. Stop casting
brings playback back to the phone, a film from where it had got to. The TV
fetches streams itself, without the MAG headers, so a stream server that
insists on them, or a plain MPEG-TS channel, may not cast.

### Fixes

- Video club categories list their titles. Cobalt asked for the category
  and also a genre with the category's id, which most portals read as "this
  genre only": most categories came back empty.
- A portal that does not run a series section no longer says the MAC isn't
  registered. It says the section isn't there, and that many portals keep
  series in the video club.
- Films the portal answers "nothing_to_play" for are asked for again as a
  MAG asks, by the film's id, and then by the link the list gave. When it
  still has nothing, Cobalt says so plainly ("Nothing to play here right
  now"), not that the portal's answer could not be read; and a film that
  will not play is no longer called a channel.
- On a phone, live TV pauses and stops: Pause/Play and Stop on the banner,
  Stop on the mini-player.

## v2026.12.19

### Fixes on a phone

- Tapping a text box (the portal's name and address, search) now opens the
  keyboard. The box ignored a finger, because on a TV it waits for OK.
- The version on the portal list sits under the Cobalt name instead of
  hanging below the Settings button.

## v2026.12.17

### Cobalt on a phone

The same APK now runs on an Android phone or tablet, and works out at start
which it is on: a Fire TV, an Android TV box or anything without a touchscreen
gets the TV layout and the remote; a phone or tablet gets touch.

- On a phone every screen is one column. The genres, the video club's
  categories and the guide's channels and days are chips to swipe; the
  channel playing sits above the list as a mini-player to tap for full screen.
  A tablet held sideways keeps the TV's layout, driven by touch.
- Tap where the remote presses OK; long-press where it holds OK. The remote
  key hints are hidden.
- Full screen turns sideways and hides the system bars. Live: tap for the
  banner, with buttons for next, previous and last channel, the guide and the
  list; swipe up or down to change channel. A film: tap for the bar, tap or
  drag along it to seek.
- The video club loads more titles as you scroll, without a remote's focus.

Install it on the phone from
`https://github.com/chinmay28/cobalt/releases/latest/download/cobalt.apk`.

## v2026.12.15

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
one. ≡ Menu opens Settings anywhere; Guide opens the guide and Live goes to the
channel list.

### The full guide, and catch-up

**Guide** (on the channel list, or the remote's Guide key) shows a channel's
whole day, programme by programme, with what is on now marked and its
progress. The days run back as far as the portal keeps the channel — three
days, a week — and on to tomorrow. On a channel with catch-up (⟲), OK on a
programme that has ended plays it back from the archive, with pause and
skipping; hold OK on the one on now to start it from the beginning.

### Favourites, kept on the portal

Hold OK on a channel to make it a favourite (★), or to take it out. Favourites
are the portal's own list, so every box on the account has the same ones, and
**★ Favourites** under *All* lists them.

### Search

**Search** finds channels by name or number at once, and films and series in
the portal's video club as you type. OK watches a channel, plays a film, or
opens a series at its seasons.

### Version numbers, and who made it

Versions are now calendar versions, `v2026.12.N`, as in SAND Harbor's apps (see
the top of this file). The version shows on the portal list, beside the
developer badge; OK on the badge shows it full screen, and *Settings → About*
says who built the app.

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
