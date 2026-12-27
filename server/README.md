# Cobalt TV for a Raspberry Pi

Cobalt TV as a web app, with the small Go server it needs behind it, in one binary. Put it on
a Raspberry Pi and the Pi is two things at once:

- **the television's box**: plug the Pi into the TV, and its browser opens Cobalt TV full
  screen, driven by a remote;
- **the house's server**: any phone, tablet or laptop on the network opens
  `http://<the pi>:8027` and gets the same app, laid out for a finger.

It does what the Android app does, from the same kind of portal, with the same look: live TV
with a preview beside the list, categories to pin and hide, the guide as a grid or a channel's
day, catch-up, the video club and series with where each was left, search, and saving films
and recordings to SAND. [`docs/FEATURES.md`](../docs/FEATURES.md) lists it all, app by app,
and CI keeps the two from drifting apart.

**It is built to be used from an iPhone.** Add it to the home screen and it is an app: one
column, the sections along the bottom, what is playing in a strip above them, everything
within a thumb's reach and big enough to hit. See [On an iPhone](#on-an-iphone).

<img src="../docs/screenshots/web-p1-live-tv.png" width="200" alt="Channels on a phone"> <img src="../docs/screenshots/web-p2-player.png" width="200" alt="A channel on a phone, with its controls"> <img src="../docs/screenshots/web-p3-strip.png" width="200" alt="The channel playing on in a strip above the sections"> <img src="../docs/screenshots/web-p4-categories.png" width="200" alt="All the categories, to find, pin or hide"> <img src="../docs/screenshots/web-p6-save.png" width="200" alt="A film, long-pressed, about to be saved to SAND">

| | |
|---|---|
| ![A channel playing beside the list](../docs/screenshots/web-10-preview.png) | ![A channel, the whole screen](../docs/screenshots/web-2-player.png) |
| ![The guide as a grid](../docs/screenshots/web-11-guide-grid.png) | ![A channel's day in the guide](../docs/screenshots/web-3-guide.png) |
| ![The video club](../docs/screenshots/web-4-library.png) | ![The next episode, offered](../docs/screenshots/web-13-next-episode.png) |
| ![Categories, pinned and hidden](../docs/screenshots/web-12-categories.png) | ![A box the portal turned away](../docs/screenshots/web-8-refused.png) |

The pictures are taken by the browser tests (`e2e/`), which drive the real app against the
server's own demo portal.

Use only with an IPTV provider you are subscribed to.

## Why there is a server at all

A web page cannot talk to a Stalker portal. The portal wants to be asked the way a MAG box
asks (its own `User-Agent`, a `Cookie` carrying the MAC address), and a browser lets a page
set neither; the portal sends no CORS headers, so the page could not read the answers; and
most portals and stream servers are plain `http`, which an `https` page may not fetch from.

So the Pi does the asking. `cobalt serve`:

- speaks the portal protocol (a Go port of this repository's `stalker-client`, checked
  against the same recorded portal answers);
- relays each stream to the browser from its own address, so the page only ever talks to
  the server it came from;
- keeps the portals (address, MAC address) in one file on the Pi, so a portal typed in on a
  phone is there on the television;
- serves the web app, which is inside the binary.

This is the "Go companion service" that [`docs/DESIGN.md`](../docs/DESIGN.md) §14 left as an
open question. §17 there has the design.

## Install on a Raspberry Pi

On the Pi (Raspberry Pi OS, or any Debian or Ubuntu with systemd), one command:

```sh
curl -fsSL https://raw.githubusercontent.com/chinmay28/cobalt/main/scripts/quickstart.sh | sudo bash
```

It installs Go if there is none, clones this repository, builds the server (one static binary
with the web app inside it), and runs it as a hardened systemd service, under a user of its
own, that starts with the Pi. It ends by printing the address to open. Node is not needed,
since the web app has no build step; the Go build takes a few minutes on a small Pi.

**Or skip the build** and install the binary a release publishes, checked against the
release's `SHA256SUMS` before anything is swapped in: seconds instead of minutes.

```sh
curl -fsSL https://raw.githubusercontent.com/chinmay28/cobalt/main/scripts/quickstart.sh | sudo COBALT_INSTALL=release bash
```

Releases carry `cobalt-linux-arm64` (a Pi 3, 4, 5 or Zero 2 on the 64-bit OS), `cobalt-linux-armv6`
(the 32-bit OS, the first Pi and the Zero) and `cobalt-linux-amd64`, from the first release
cut after the server was added; until then, build from source. `COBALT_RELEASE=v2026.12.40`
installs a particular one. Both ways install the same thing, so re-running with the other
switches between them.

**For the Pi plugged into the television**, add `--kiosk`, run with `sudo` from the account
that logs in to the desktop: the desktop then opens Cobalt TV full screen (see
[The Pi as the television's box](#the-pi-as-the-televisions-box)).

```sh
curl -fsSL https://raw.githubusercontent.com/chinmay28/cobalt/main/scripts/quickstart.sh | sudo bash -s -- --kiosk
```

**Run it again to upgrade.** Nothing it does loses data:

- The portals, what their screens remember and the SAND share's settings are in
  `/var/lib/cobalt`, and the service's settings in `/etc/cobalt/cobalt.env`; neither is ever
  replaced.
- The new binary is built (or downloaded and checked) while the old one goes on serving. If
  that fails, nothing changes.
- The service is then stopped and `/var/lib/cobalt` copied to `/var/backups/cobalt` (the last
  ten are kept) before the new binary goes in.
- It then asks the server what version it is. If the new one does not answer as itself, the
  old binary and the copy of the data go back, and the old version is started again.

**To remove it**, the same command with `--uninstall`. That stops the service and removes its
unit, `/usr/local/bin/cobalt`, the clone in `/opt/cobalt/src` and the kiosk entry. The portals,
settings and copies stay, as does the `cobalt` user; it prints the command that removes those.

```sh
curl -fsSL https://raw.githubusercontent.com/chinmay28/cobalt/main/scripts/quickstart.sh | sudo bash -s -- --uninstall
```

From a checkout, `sudo ./scripts/quickstart.sh` builds that checkout as it stands. Settings
can be given on the way in, and are written into `/etc/cobalt/cobalt.env`:
`sudo COBALT_PORT=8080 COBALT_TIMEZONE=Europe/London bash quickstart.sh`. The rest
(`COBALT_REF` for a branch or tag, `COBALT_REPO` for a fork, `COBALT_BINARY` for a binary of
your own) are at the head of [`scripts/quickstart.sh`](../scripts/quickstart.sh), and
`scripts/quickstart_test.sh` runs it for real into a directory standing in for `/`.
The old `server/deploy/install.sh` address still works: it runs the quick start for a release.

Then, from any device on the network, open `http://<the pi's address>:8027` and add your
portal: the address your provider gave you and the MAC address registered with them.
A phone or a laptop is easier to type on than a remote, and what you add there appears on
every other screen.

To look around first without a provider, start it with a pretend portal:
`cobalt serve --demo` (test-card channels as HLS and as a raw transport stream, films, a
series, a guide, catch-up).

### Settings

`/etc/cobalt/cobalt.env`, then `sudo systemctl restart cobalt`:

| Setting | Flag | Default | |
|---|---|---|---|
| `COBALT_PORT` | `--port` | `8027` | the port to serve on |
| `COBALT_BIND` | `--bind` | `0.0.0.0` | `127.0.0.1` to serve this machine alone |
| `COBALT_DATA` | `--data` | `/var/lib/cobalt` as a service | where the portals, the share's settings and the queue of downloads are kept |
| `COBALT_TIMEZONE` | `--timezone` | the Pi's | the time zone the portal is told the box is in |
| `COBALT_PASSWORD` | | none | a password to ask for before anything is shown |
| `COBALT_PASSWORD_FILE` | `--password-file` | none | the same, read from a file |

Logs: `journalctl -u cobalt -f`. To remove it: the quick start with `--uninstall` (above).

## The Pi as the television's box

Set the Pi to log in to its desktop by itself (`sudo raspi-config` → System Options →
Boot / Auto Login → Desktop Autologin), and install with `--kiosk` (above). Or, with the
service already installed, as the desktop's user:

```sh
sh deploy/kiosk.sh
```

Either way it adds one autostart entry that opens Chromium at `http://localhost:8027`, full
screen, with sound allowed to start by itself. `sh deploy/kiosk.sh --remove`, or the quick
start's `--uninstall`, undoes it.

**The remote.** The app is driven entirely by keys, so anything that reaches the Pi as a
keyboard works: a USB or Bluetooth remote, an air-mouse dongle, a real keyboard.

| Key | Does |
|---|---|
| ← ↑ → ↓ | move; full screen ↑ ↓ change channel, ← → move through a film (−10 s, +30 s), ↓ in an episode shows the one before and after |
| OK / Enter | choose; full screen, show what is on (live) or pause (a film) |
| Hold OK | on a channel: favourite, or not. On a category: pin, or unpin. On a film, series or season: download it. On a programme on now: start it from the beginning. Full screen on a channel: record it |
| Back / Esc / Backspace | back. From a channel full screen it goes on playing beside the list; a film stops |
| 0–9 | a channel number; in a film, jump (0 the start, 5 half-way) |
| Menu / M | all the categories: find, pin, order, hide. Over the picture too |
| Channel ± / Page Up, Page Down | next and previous channel; in an episode, the next and the one before |
| L | the last channel |
| G | the guide; in the guide, the grid or one channel's day |
| I | full screen: what is on |
| Play/Pause, Rewind, Fast forward | as they say |

A mouse's right button is a held OK.

The TV's own remote, over HDMI-CEC, reaches Linux as key presses too, but which keys the
browser is handed for OK and Back depends on the TV and the Pi's setup; that path has not
been tried.

## On an iPhone

Open `http://<the pi's address>:8027` in Safari, tap Share, then **Add to Home Screen**. It
opens from there as an app of its own: full screen, no address bar, its own place in the app
switcher. Plain `http` on the home network is enough for that on an iPhone.

- **One column**, with Live TV, Guide, Library, Search and Settings along the bottom, clear of
  the home bar. Categories, sections, channels and days are chips to swipe through; the first
  chip, *Categories*, opens them all to find, pin or hide one.
- **Tap** where a remote presses OK, **long-press** where it holds OK: a channel to make it a
  favourite (or tap its ★), a category to pin it, a film to download it.
- **Downloads and recordings** are the ↓ chip at the end of the Library's sections; ● Record is
  under the banner of a channel that is playing. See [Saving films and recordings](#saving-films-and-recordings).
- **A channel plays the whole screen.** Tap for the controls: previous, pause and next in the
  middle of the picture, the way back at the top left, Favourite, Record, Last, Guide and Stop
  under the banner. Swipe up or down for the next or previous channel. Turn the phone and the
  picture fills it; ⛶ hands it to Safari's own full-screen player.
- **Back leaves it playing** in a strip above the sections while you look something up; tap
  the strip for the whole screen again, ■ to stop.
- **AirPlay**: where there is an Apple TV to send to, a ⎚ appears beside the way back.
- The lock screen and Control Centre show what is playing, with play, pause and next.
- The MAC address is typed on hex keys of its own, colons put in for you.

**How a channel reaches an iPhone.** Most portals send a channel as one endless MPEG transport
stream. Every other browser can be fed that a piece at a time; Safari on an iPhone cannot. So
when the page says it is that kind of browser, the server cuts the stream into HLS as it
arrives (`internal/tshls`): the stream's own packets, in pieces a key frame long, nothing
decoded and nothing re-encoded, so a Pi does it without noticing. The phone then plays the
channel itself, which is also what lets it go to an Apple TV, to the lock screen, and through
Safari's Dolby decoder. The price is a few seconds at the start: a player wants three pieces
before it begins.

What that cannot mend: a channel in MPEG-2 video or MP2 sound, and a film in a container
Safari does not read (MKV, AVI). Those need the Android app, or re-encoding that a Pi is too
small for.

The browser tests walk the page at an iPhone's size by touch, and again with Media Source
Extensions taken away so that channels have to arrive as HLS. They run in Chromium: no test
here has been run in Safari or on a real iPhone.

## On another phone, a tablet or a laptop

The same address. Under about 760 px wide it is the phone layout above; wider, the
television's, driven by touch, mouse or keys.

**As an installed app.** The page carries a web app manifest and icons, so a browser that
installs web apps will offer to. What each browser needs for that is the browser's rule, not
this app's:

- On the Pi itself, `http://localhost:8027` counts as a secure address, and Chromium offers
  *Install*.
- Chrome on Android and on a desktop offer a real install only over `https`. Over plain
  `http` on the home network they offer a home-screen shortcut that opens in the browser.
  To get `https`: put the Pi on [Tailscale](https://tailscale.com) and
  `tailscale serve 8027`, or put nginx or Caddy in front of it with a certificate.

There is no service worker, on purpose: an offline copy of an app that is nothing without
its server would only show stale screens. (SAND Vault makes the same choice.)

**What is kept where.** Favourites are the portal's, shared with every box on the account.
The portals themselves, where films were left, the channels watched lately and which
categories are pinned or hidden are kept by the server (under its data directory), so the
phone and the television agree. A browser keeps only which portal it had open and how it
likes its lists shown.

## Saving films and recordings

Films, whole series and recordings of live channels can be saved, as the Android app saves
them. Here it is **the server that does it**: the Pi reads the file from the portal and writes
it where it is to go, so a download carries on with the page closed and the phone in a pocket.

1. **Settings → Where to save → Choose where to save**, one of:
   - **A share on the network**: any WebDAV share.
     [SAND Harbor](https://github.com/chinmay28/SandHarbor)'s as SAND shows it
     (`http://sand.local:8080/dav/`), a NAS's, Nextcloud's, `rclone serve webdav`; with its user
     and password, and a folder to put things in. Nothing is stored on the Pi on the way.
   - **A folder on the server**: a path on the Pi, such as `/mnt/usb/films` for a USB disk or
     the place a NAS is mounted (SMB, NFS). The service's user (`cobalt`) must be able to write
     there, and as the installer sets the service up it is let write only under `/mnt`,
     `/media` and `/srv`: for a folder elsewhere, `sudo systemctl edit cobalt` and add
     `[Service]` / `ReadWritePaths=/the/folder`.

   *Save and test* writes a test file and takes it away again; the settings are kept only if
   that worked.
2. **Hold OK on a film, a series, a season or an album** (long-press on a phone). The files
   are counted and sized first; *Download* queues them. *↓ All* and *↓ Download all* do the
   same for a whole list.
3. **Hold OK on a channel that is playing** (● Record on a phone) to record it: thirty minutes
   to twelve hours, or to the end of the programme on now.
4. **Downloads** (on the rail; on a phone, the ↓ chip in the Library) shows what is under way,
   waiting and done, with *Cancel*, *Try again*, *Remove*, and *Stop and keep* for a recording.
   *Pause all*, *Resume all* and *Cancel all* do it to every download at once, and leave a
   recording alone.

One file is sent at a time, in parts of at most 16 MiB. SAND Harbor's share (and any that says
it takes a file in parts) and a folder are picked up from where the file had got to after a
dropped network or a restart of the server. Any other WebDAV server is sent a file in one
request, as `.<name>.part` until it is whole, and cannot be asked how far it got: there an
interrupted or paused file begins again and a recording that is cut off keeps nothing; *Save and
test* says when a share is of this kind. A file lands as
`<folder>/Video club/<series>/Season 1/Episode 1.mp4`, a recording as
`<folder>/Recordings/<channel> <date> <time>.ts`.

Whoever can open the page can set the folder, and so have the server write films under any
path its user can write to. As the installer sets it up that is little: its own state, and
what the `cobalt` user has been given under `/mnt`, `/media` and `/srv`.

Where to save, and a share's password, are kept on the Pi in `sand.json` beside `profiles.json`, readable by the
service's user alone, and is never sent back to a page or written to the log. The queue is in
`transfers.json`.

A recording is a stream of its own: on an account that allows one screen at a time, the
channel being watched may stop while it runs.

With `--demo` the server carries a pretend share as well as a pretend portal (*Fill in the demo
share* in Settings); what is saved to it is held in memory, up to 256 MiB, and gone when the
server stops.

| | |
|---|---|
| ![A film counted up before it is saved](../docs/screenshots/web-14-save.png) | ![Downloads](../docs/screenshots/web-15-downloads.png) |

## Going by a VPS

Most portals speak plain `http`, so an internet provider can see what is watched and copy the
MAC address that opens the account. **Settings → Set up VPS proxy** sends everything the server
fetches from the portals (their API, streams, pictures, downloads) through a machine of your own
somewhere else, over SSH. Any small Debian or Ubuntu VPS will do.

1. Say where it is: address, SSH port, and a user who is `root` or can use `sudo` without a
   password.
2. Add the public key you are shown to that user's `~/.ssh/authorized_keys`. It can be copied, as
   it is or as a command, or scanned off a television.
3. Press **I've added it**, and agree to the VPS's fingerprint. The rest happens by itself, with a
   bar to watch: the portal is tried from the VPS, Cobalt TV is installed there (or upgraded), the
   portals are copied to it, the tunnel is started, and all of it is checked.

What to know of it:

- **If your portal does not answer the VPS**, setup stops before anything is installed. Some
  providers turn away the addresses of hosting companies; another host may do.
- **Nothing goes round it.** When the tunnel is down, things stop until it is back; they never go
  straight from home unless you switch the proxy off. **Diagnostics** counts what went which way.
  Portals on your own network, and the share things are saved to, are reached at home as before.
- **It moves the trust, it does not remove it.** Between the VPS and a portal that speaks `http`
  it is `http` as before, and whoever runs the VPS could see it. The portal sees the VPS's address.
- **The key** can do anything on the VPS while it is being set up. After that it is taken out of
  `authorized_keys`, and works only for a user, `cobalt-tunnel`, who can carry connections and has
  no shell. To upgrade the VPS's Cobalt, add the key again and set up once more.
- **The Cobalt TV on the VPS** is sent there from the Pi, the same version, and answers only on the
  VPS itself (`127.0.0.1`), with a password. One that was there already is upgraded and made to
  answer there only too. It keeps a copy of your portals and what is remembered for them, and is a
  spare: with both playing, a portal that allows one screen throws one of them out.
- Built on the VPS when it is another kind of machine than the Pi, which takes some minutes and
  needs `go.dev` and `proxy.golang.org`; the same kind is sent the program itself.
- Everything watched counts twice on the VPS's traffic, in and out: 2 to 4 GB an hour each way for HD.

The settings, the private key among them, are in `vps.json` beside `profiles.json`, readable by the
service's user alone. If that file is damaged the server does not start, rather than go straight out.

| | |
|---|---|
| ![The key to add](../docs/screenshots/web-p7-vps-key.png) | ![On, and how it stands](../docs/screenshots/web-p8-vps-on.png) |

## What plays, and what does not

The stream is relayed as the portal sends it; nothing is re-encoded on the Pi. The browser
has to be able to decode it.

| The portal sends | Played by | |
|---|---|---|
| HLS (`.m3u8`) | [hls.js](https://github.com/video-dev/hls.js); Safari's own player | live and on demand |
| A raw MPEG-TS stream | [mpegts.js](https://github.com/xqq/mpegts.js), which repackages it as it arrives; in Safari, cut into HLS by the server and played by Safari | live channels; no seeking |
| A file (MP4, and MKV or WebM where the browser reads them) | the browser, with seeking | films, episodes, catch-up |

- **Video**: H.264 everywhere. HEVC (H.265) only where the browser and the device decode it,
  which on a Raspberry Pi's Chromium they generally do not.
- **Audio**: AAC and MP3 everywhere; AC-3 and E-AC-3 in Safari. **Chromium decodes neither,
  and no browser decodes MPEG Layer II**: a channel that uses them plays without sound, or
  not at all. The Android app carries its own FFmpeg decoder for these; this does not.
  Passing such audio through `ffmpeg` on the Pi, as SAND Vault does for video it cannot
  play, is the obvious next step.
- A transport-stream *file* (not a live channel) plays, but cannot be moved through.

When something will not play, the player says so, tries three more times with a fresh link
(after 1, 2 and 4 seconds, as the Android app does), and then says why.

## Who can reach it

- It listens on the whole network by default, **over plain `http`, with no password**: anyone
  on the network can watch on the account and see its MAC address. That is the usual trade
  for a box in the living room. Set `COBALT_PASSWORD` to ask for one, or `COBALT_BIND=127.0.0.1`
  for a Pi that is only ever its own screen. The server says so in its log when it starts
  open.
- Do not put it on the internet as it is. Behind a password it is still plain `http`; use
  Tailscale or a reverse proxy with a certificate.
- The page can be scripted only by this server (`Content-Security-Policy: default-src 'self'`),
  and a request that changes anything is refused unless it comes from the page itself.
- A stream is served to whoever has its address, password or no: the address is 144 random
  bits, is given only to a page that has signed in, and dies with the stream. That is what
  lets an Apple TV fetch a channel sent to it by AirPlay, which has no way to sign in.
- The server fetches only what a portal told it to: every address the page is given for a
  playlist's parts, or a picture, is signed, and an unsigned one is refused.
- `profiles.json` (the portals, with their MAC addresses) is readable by the service's user
  alone.

## Build

Go 1.24 or newer; nothing else. The web app is plain files, embedded as they stand: there is
no bundler and no `npm install` between a checkout and a binary.

```sh
cd server
make            # ./cobalt, for this machine
make run        # the same, serving the demo portal on http://localhost:8027
make dist       # dist/cobalt-linux-arm64, -armv6, -amd64 and SHA256SUMS
```

```sh
make test       # Go tests with the race detector, and the web app's own modules under node
make e2e        # the app in a real browser, by keyboard, against the demo portal
```

`make e2e` needs Node 22 and [Playwright](https://playwright.dev) (`cd e2e && npm install`),
and a browser that decodes H.264 and AAC: `COBALT_E2E_CHANNEL=chrome make e2e` uses an
installed Chrome where Playwright's own Chromium does not. `COBALT_E2E_SHOTS=<dir>` leaves
pictures of the screens there; that is where the ones above come from.

Other commands: `cobalt probe <portal url> <mac>` logs in to a portal and says what it found
(a quick check from a terminal); `cobalt version`.

## Layout

```
cmd/cobalt/           the command: serve, probe, version
cmd/parity/           the check CI runs on the list of features
internal/stalker/     the portal protocol: handshake, channels, guide, library, links
internal/relay/       a stream, passed on: what kind it is, HLS playlists rewritten, ranges
internal/route/       the one way out to the portals, straight or by a VPS, and a count of what went which way
internal/tunnel/      an SSH connection that opens connections at its far end, kept up
internal/vps/         going by a VPS: its setup, the copy of the settings on it, the scripts it is sent (remote/)
internal/vpsfake/     that VPS, pretended, for the tests (and cmd/fakevps, for the browser's)
internal/tshls/       a transport stream cut into HLS as it arrives, for Safari
internal/keep/        what a portal's screens remember, kept for all of them
internal/save/        saving: what a folder holds and how large, what each file is called, the share's settings
internal/transfers/   the queue of downloads and recordings: a part at a time, carried on after a restart
internal/webdav/      a WebDAV share: a file sent in parts (SAND Harbor's) or whole (any other)
internal/localdir/    a folder on the server, saved into
internal/sink/        the one contract those keep, and a place to save to
internal/davfake/     that share, pretended, for the tests and for --demo
internal/diag/        the last things said to a portal, for when it will not answer
internal/parity/      docs/FEATURES.md read and checked: both apps, or the reason why not
internal/hub/         one login per portal, shared by every screen, kept alive, let go when idle
internal/profiles/    the portals, in one JSON file
internal/api/         the HTTP API the page uses, the password, the page itself
internal/signed/      addresses only this server could have issued
internal/zone/        this machine's time zone
internal/fakeportal/  the demo portal: channels, films, a guide, and real streams of a test card
internal/webui/       the web app (app/), embedded, and its unit tests (test/)
deploy/               the systemd unit, its settings file, kiosk.sh, install.sh (which runs the quick start), and
                      a copy of ../scripts/quickstart.sh, for a VPS to be sent
source.go             the server's own source, embedded, to be installed on a VPS
e2e/                  the app driven in a browser
```

Each package has one job and a small surface; `internal/api/api.go` lists every route at
its head. The web app is the same in the small: `app/js/` has a module
each for the keys, moving the focus (pure geometry), the channel number, the retry rules,
where films were left, and the server's API, each tested without a browser; `app/js/screens/`
is the screens.

## How it follows SAND Vault

The brief was "find approaches similar to SAND Vault", so, deliberately:

| SAND Vault | Here |
|---|---|
| One Go binary, the web UI embedded with `go:embed` | the same: `internal/webui`, `//go:embed all:app` |
| Its TV page is plain JavaScript, no build step | the whole app is: ES modules, three vendored libraries |
| D-pad focus by geometry over `[data-focus]` elements | `app/js/spatial.js`, the same rule, as a tested pure function |
| A manifest and home-screen icons, no service worker | the same |
| Stream tickets: `/stream/<token>/<name>` | `/stream/<id>/…`, with signed addresses inside playlists |
| `Cache-Control: no-cache` with an ETag per file; a strict CSP | the same |
| Same-origin guard on anything that changes state | the same |
| Binds `0.0.0.0`, warns, leaves TLS to nginx or Tailscale | the same |
| JSON errors: `{"error": …, "code": …}` | the same |
| A `quickstart.sh`: build from source or a release checked against `SHA256SUMS`, back up, roll back, `--uninstall` | `scripts/quickstart.sh`, with `deploy/cobalt.service` |
| `vYEAR.MONTH.PATCH`, stamped at build | the repository's own `scripts/version.sh` |
| Go tests beside the code, `node --test` for pure JS, a browser run | the same three |

## What the Android app has that this does not

[`docs/FEATURES.md`](../docs/FEATURES.md) is the list, row by row, with the reason beside
every difference. In short: Chromecast (the page offers AirPlay instead), and the decoders a
browser does not have (MPEG-2 video, MP2 sound, AC-3 outside Safari, MKV in Safari). What
this has that the Android app does not: it runs on an iPhone, and every screen that opens a
portal shares what the portal's screens remember.

A change to either app has to keep that list true: see [`CLAUDE.md`](../CLAUDE.md).
