# Working in this repository

Cobalt TV is two apps that do the same things over the same portal protocol:

- the **Android** app: `app/` and the Kotlin modules beside it (`stalker-client/`, `transfers/`,
  `webdav/`, …), for a Fire TV, an Android TV or a phone;
- the **web** app: `server/`, a Go server for a Raspberry Pi and the page it serves
  (`server/internal/webui/app/`), for a television's browser, a laptop or an iPhone.

## A feature is not done until both apps have it

`docs/FEATURES.md` is the one list of what Cobalt TV does, with a column for each app. When you
add or change something a person using Cobalt TV would notice:

1. Build it in **both** apps, in the same change where you can. The rule it follows (what is
   pinned, which episode is next, what a search matches) is usually a small pure piece with its
   own tests on each side: Kotlin under `app/src/main/kotlin/io/cobalt/tv/browse/` and friends, JavaScript
   under `server/internal/webui/app/js/` with tests in `server/internal/webui/test/`, Go under
   `server/internal/`. Port the rule and its tests, not just the screen.
2. Add or update its row in `docs/FEATURES.md`: `yes`, `partly` or `no` for each app.
3. If one app cannot have it (a browser has no decoder for it, Android has no AirPlay), say why
   in the row's Notes. A gap with a reason is fine. A gap without one fails CI.

`.github/workflows/parity.yml` runs `go run ./cmd/parity --base <the pull request's base>` from
`server/`. It fails when:

- a row of `docs/FEATURES.md` is not `yes` in both columns and has no note, or
- the pull request changes `app/src/main/` or `server/internal/webui/app/` and neither changes
  `docs/FEATURES.md` nor has a commit message with a `Parity:` line.

So a change to either app that is **not** a feature (a fix, a tidy-up, a layout tweak) says so in
its commit message, on a line of its own:

```
Parity: none, a fix to the guide's layout
```

Do not reach for that line to skip the other app. If the work is a feature and you are leaving one
app for later, the row says `no` with the reason, and the person you are working for hears about
it in so many words.

## The web app is used most on an iPhone

Safari on an iPhone, opened from the home screen, is the web app's main client. Whatever you add
to the page:

- must work with a finger: nothing to hit smaller than 44 px, nothing that needs hover, a
  long-press wherever a remote holds OK;
- must not make Safari zoom: text that is typed into is 16 px or more;
- must clear the notch and the home bar (`env(safe-area-inset-*)`);
- must play there: Safari has no Media Source Extensions on an iPhone, so anything that streams
  has to be something Safari plays itself (HLS, MP4). The server cuts transport streams into HLS
  for it (`server/internal/tshls`, `server/internal/relay/cut.go`).

`server/e2e/` drives the page in a real browser at a phone's size, by touch, and once more with
Media Source Extensions taken away, as on an iPhone. Add to those walks when you add to the page.

## Checks before you push

```bash
make -C server test     # gofmt, go vet, go test -race, and the page's modules under node
make -C server e2e      # the page in a real browser against the demo portal
./gradlew test          # the Android modules (needs the Android SDK)
scripts/quickstart_test.sh   # the installer, run for real into a stand-in for / (when scripts/ or server/deploy/ change)
```

## Releases

`CHANGELOG.md` is the release gate: a `## vX` section named for the version a commit builds on
`main` publishes a release. Do not add one unless you are asked to cut a release.
