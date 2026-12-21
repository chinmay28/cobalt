# Cobalt TV for a Raspberry Pi

Cobalt TV as a web app, with the small Go server it needs behind it, in one binary. Put it on
a Raspberry Pi and the Pi is two things at once:

- **the television's box**: plug the Pi into the TV, and its browser opens Cobalt TV full
  screen, driven by a remote;
- **the house's server**: any phone, tablet or laptop on the network opens
  `http://<the pi>:8027` and gets the same app, laid out for a finger.

It plays what the Android app plays (live TV, the video club, series, radio, the guide,
catch-up), from the same kind of portal, with the same look.

| | |
|---|---|
| ![Channels, with what is on each now](../docs/screenshots/web-1-live-tv.png) | ![A channel, playing](../docs/screenshots/web-2-player.png) |
| ![A channel's day in the guide](../docs/screenshots/web-3-guide.png) | ![The video club](../docs/screenshots/web-4-library.png) |
| ![A film, with where it is](../docs/screenshots/web-5-film.png) | ![A box the portal turned away](../docs/screenshots/web-8-refused.png) |

<img src="../docs/screenshots/web-p1-live-tv.png" width="240" alt="Channels on a phone"> <img src="../docs/screenshots/web-p2-player.png" width="240" alt="A channel on a phone">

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

On the Pi (Raspberry Pi OS, or any Linux with systemd):

```sh
curl -fsSL https://raw.githubusercontent.com/chinmay28/cobalt/main/server/deploy/install.sh | sudo sh
```

That downloads the latest release's binary for the Pi (`cobalt-linux-arm64`, or
`cobalt-linux-armv6` on the 32-bit OS), checks it against the release's `SHA256SUMS`, and
installs it as a service, under a user of its own, that starts with the Pi. It ends by
printing the address to open. Run it again to upgrade; settings and portals are kept.

No release carries the server until one is cut from a commit that has it. Until then, or to
run your own build, see [Build](#build) and hand the script the binary:
`sudo COBALT_BINARY=./cobalt sh deploy/install.sh`.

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
| `COBALT_DATA` | `--data` | `/var/lib/cobalt` as a service | where `profiles.json` is kept |
| `COBALT_TIMEZONE` | `--timezone` | the Pi's | the time zone the portal is told the box is in |
| `COBALT_PASSWORD` | | none | a password to ask for before anything is shown |
| `COBALT_PASSWORD_FILE` | `--password-file` | none | the same, read from a file |

Logs: `journalctl -u cobalt -f`. To remove it:
`sudo systemctl disable --now cobalt && sudo rm /usr/local/bin/cobalt /etc/systemd/system/cobalt.service`
(and `/etc/cobalt`, `/var/lib/cobalt` for the settings and the portals).

## The Pi as the television's box

With the service installed and the Pi set to log in to its desktop by itself
(`sudo raspi-config` → System Options → Boot / Auto Login → Desktop Autologin):

```sh
sh deploy/kiosk.sh
```

It adds one autostart entry that opens Chromium at `http://localhost:8027`, full screen, with
sound allowed to start by itself. `sh deploy/kiosk.sh --remove` undoes it.

**The remote.** The app is driven entirely by keys, so anything that reaches the Pi as a
keyboard works: a USB or Bluetooth remote, an air-mouse dongle, a real keyboard.

| Key | Does |
|---|---|
| ← ↑ → ↓ | move; in the player ↑ ↓ change channel, ← → move through a film (−10 s, +30 s) |
| OK / Enter | choose; in the player, show what is on (live) or pause (a film) |
| Back / Esc / Backspace | back; from a section, to the bar of sections |
| 0–9 | a channel number; in a film, jump (0 the start, 5 half-way) |
| Menu / M | favourite the channel |
| Channel ± / Page Up, Page Down | next and previous channel |
| L | the last channel |
| G | in the channel list: the guide for the channel in hand |
| I | in the player: what is on |
| Play/Pause, Rewind, Fast forward | as they say |

The TV's own remote, over HDMI-CEC, reaches Linux as key presses too, but which keys the
browser is handed for OK and Back depends on the TV and the Pi's setup; that path has not
been tried.

## On a phone, tablet or laptop

Open `http://<the pi's address>:8027`. Under about 760 px wide the sections move to a bar
along the bottom and the player grows buttons to touch.

**As an installed app.** The page carries a web app manifest and icons, so a browser that
installs web apps will offer to. What each browser needs for that is the browser's rule, not
this app's:

- On the Pi itself, `http://localhost:8027` counts as a secure address, and Chromium offers
  *Install*.
- iPhone and iPad: Safari → Share → *Add to Home Screen* opens it full screen, over plain
  `http` too.
- Chrome on Android and on a desktop offer a real install only over `https`. Over plain
  `http` on the home network they offer a home-screen shortcut that opens in the browser.
  To get `https`: put the Pi on [Tailscale](https://tailscale.com) and
  `tailscale serve 8027`, or put nginx or Caddy in front of it with a certificate.

There is no service worker, on purpose: an offline copy of an app that is nothing without
its server would only show stale screens. (SAND Vault makes the same choice.) These install
paths follow the browsers' documented rules; they have not been tried on real devices here.

## What plays, and what does not

The stream is relayed as the portal sends it; nothing is re-encoded on the Pi. The browser
has to be able to decode it.

| The portal sends | Played by | |
|---|---|---|
| HLS (`.m3u8`) | [hls.js](https://github.com/video-dev/hls.js); Safari's own player on an iPhone | live and on demand |
| A raw MPEG-TS stream | [mpegts.js](https://github.com/xqq/mpegts.js), which repackages it as it arrives | live channels; no seeking |
| A file (MP4, and MKV or WebM where the browser reads them) | the browser, with seeking | films, episodes, catch-up |

- **Video**: H.264 everywhere. HEVC (H.265) only where the browser and the device decode it,
  which on a Raspberry Pi's Chromium they generally do not.
- **Audio**: AAC and MP3. **AC-3, E-AC-3 and MPEG Layer II audio are not decoded by
  browsers**: a channel that uses them plays without sound, or not at all. The Android app
  carries its own FFmpeg decoder for these; this does not, yet. Passing such audio through
  `ffmpeg` on the Pi, as SAND Vault does for video it cannot play, is the obvious next step.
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
- The server fetches only what a portal told it to: every address the page is given for a
  playlist's parts, or a picture, is signed, and an unsigned one is refused.
- `profiles.json` (the portals, with their MAC addresses) is readable by the service's user
  alone.

## Build

Go 1.22 or newer; nothing else. The web app is plain files, embedded as they stand: there is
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
internal/stalker/     the portal protocol: handshake, channels, guide, library, links
internal/relay/       a stream, passed on: what kind it is, HLS playlists rewritten, ranges
internal/hub/         one login per portal, shared by every screen, kept alive, let go when idle
internal/profiles/    the portals, in one JSON file
internal/api/         the HTTP API the page uses, the password, the page itself
internal/signed/      addresses only this server could have issued
internal/zone/        this machine's time zone
internal/fakeportal/  the demo portal: channels, films, a guide, and real streams of a test card
internal/webui/       the web app (app/), embedded, and its unit tests (test/)
deploy/               the systemd unit, its settings file, install.sh, kiosk.sh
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
| A hardened systemd unit and a `quickstart.sh` that checks `SHA256SUMS` | `deploy/cobalt.service`, `deploy/install.sh` |
| `vYEAR.MONTH.PATCH`, stamped at build | the repository's own `scripts/version.sh` |
| Go tests beside the code, `node --test` for pure JS, a browser run | the same three |

## What the Android app has that this does not

Saving to SAND and recording; the grid guide across every channel (the guide here is one
channel's day); pinning, ordering and hiding categories; casting; the on-screen MAC keypad
and diagnostics; its own audio decoder (see above). Favourites are the portal's, so they are
shared with the Android app; where films were left, and the channels watched lately, are
kept by each browser for itself.
