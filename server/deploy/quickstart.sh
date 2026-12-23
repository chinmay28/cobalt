#!/usr/bin/env bash
#
# Cobalt TV: quick start on Linux (Raspberry Pi OS, Debian, Ubuntu).
#
# One command, run as root, installs the Cobalt TV server as a hardened systemd
# service that starts with the machine:
#
#   curl -fsSL https://raw.githubusercontent.com/chinmay28/cobalt/main/scripts/quickstart.sh | sudo bash
#
# The same command again upgrades it in place. With a flag it takes it away,
# keeping the portals and settings:
#
#   curl -fsSL …/quickstart.sh | sudo bash -s -- --uninstall
#
# and with another it also makes the Pi's desktop open Cobalt TV full screen,
# for a Pi plugged into the television:
#
#   curl -fsSL …/quickstart.sh | sudo bash -s -- --kiosk
#
# Two ways to get the binary; COBALT_INSTALL picks one:
#
#   source   (the default) clone the repository and build it here. Needs Go
#            (installed if missing; there is no Node and no npm: the web app
#            is plain files, embedded as they are). Works on any machine and
#            can follow any branch, tag or commit.
#   release  download the binary a GitHub release publishes, and check it
#            against the release's SHA256SUMS. No toolchain, no source tree:
#            seconds instead of minutes on a Raspberry Pi.
#
#            curl -fsSL …/quickstart.sh | sudo COBALT_INSTALL=release bash
#
# Both install the same thing: one static binary with the web app inside it,
# /usr/local/bin/cobalt, run by the same unit, with the same data. Re-run with
# the other COBALT_INSTALL to switch.
#
# Run it as often as you like:
#
#   * Nothing it does loses data. The portals, what their screens remember and
#     the SAND share's settings are in /var/lib/cobalt, and /etc/cobalt holds
#     the service's settings; neither is ever replaced.
#   * The new binary is built (or downloaded and checked) while the old one
#     goes on serving. If that fails, the running service is not touched.
#   * Before the swap the service is stopped and /var/lib/cobalt is copied to
#     /var/backups/cobalt; the last BACKUP_KEEP copies are kept.
#   * After the swap it asks the server what it is. If the new one does not
#     answer as itself, the old binary and the copy of the data go back, and
#     the old version is started again.
#
# Settings, all optional:
#
#   COBALT_INSTALL    source | release         where the binary comes from (source)
#   COBALT_REPO       a git URL                what to clone (https://github.com/chinmay28/cobalt.git)
#   COBALT_REF        a branch, tag or commit  what to build (main)
#   COBALT_RELEASE    latest | a tag           which release (latest)
#   COBALT_RELEASE_BASE  a URL                 where cobalt-linux-<arch> and SHA256SUMS are, in
#                                              place of the release on GitHub (a mirror)
#   COBALT_BINARY     a file                   a binary already on this machine, in place of a
#                                              download (release mode; not checked against anything)
#   INSTALL_GO        auto | never             install Go if missing or too old (auto)
#   BACKUP_KEEP       a number                 copies of the data kept (10)
#
# and, written into /etc/cobalt/cobalt.env when given (see that file):
#
#   COBALT_PORT  COBALT_BIND  COBALT_TIMEZONE  COBALT_PASSWORD
#
# COBALT_ROOT installs under a directory in place of / and starts nothing
# itself (systemctl is asked to). It is for scripts/quickstart_test.sh.
set -euo pipefail

# ---------------------------------------------------------------------------
# Saying things
# ---------------------------------------------------------------------------
if [ -t 1 ]; then
  C_BLUE=$'\033[1;34m'; C_GREEN=$'\033[1;32m'; C_YELLOW=$'\033[1;33m'
  C_RED=$'\033[1;31m'; C_DIM=$'\033[2m'; C_OFF=$'\033[0m'
else
  C_BLUE=''; C_GREEN=''; C_YELLOW=''; C_RED=''; C_DIM=''; C_OFF=''
fi
log()  { printf '%s==>%s %s\n' "$C_BLUE" "$C_OFF" "$*"; }
ok()   { printf '%s ok %s %s\n' "$C_GREEN" "$C_OFF" "$*"; }
warn() { printf '%swarn%s %s\n' "$C_YELLOW" "$C_OFF" "$*" >&2; }
die()  { printf '%serr %s %s\n' "$C_RED" "$C_OFF" "$*" >&2; exit 1; }
step() { printf '\n%s%s%s\n' "$C_DIM" "$*" "$C_OFF"; }

# ---------------------------------------------------------------------------
# What was asked
# ---------------------------------------------------------------------------
UNINSTALL=0
KIOSK=0
for arg in "$@"; do
  case "$arg" in
    --uninstall) UNINSTALL=1 ;;
    --kiosk)     KIOSK=1 ;;
    -h | --help)
      if [ -f "${BASH_SOURCE[0]:-}" ]; then sed -n '2,/^set -euo/p' "${BASH_SOURCE[0]}" | sed '$d; s/^# \{0,1\}//'
      else echo "Cobalt TV quick start: see the head of https://github.com/chinmay28/cobalt/blob/main/scripts/quickstart.sh"; fi
      exit 0 ;;
    *)           die "no such option: $arg (there are --uninstall and --kiosk)" ;;
  esac
done

ROOT="${COBALT_ROOT:-}"
if [ -z "$ROOT" ] && [ "$(id -u)" -ne 0 ]; then
  die "run it as root: curl -fsSL …/quickstart.sh | sudo bash   (or: sudo ./scripts/quickstart.sh)"
fi
command -v systemctl >/dev/null 2>&1 || die "this machine has no systemd; run 'cobalt serve' some other way (see server/README.md)"

INSTALL_MODE="${COBALT_INSTALL:-source}"
case "$INSTALL_MODE" in
  source | release) ;;
  *) die "COBALT_INSTALL is 'source' or 'release', not '$INSTALL_MODE'" ;;
esac
REPO_URL="${COBALT_REPO:-https://github.com/chinmay28/cobalt.git}"
REF="${COBALT_REF:-main}"
# COBALT_VERSION is what server/deploy/install.sh called it.
RELEASE="${COBALT_RELEASE:-${COBALT_VERSION:-latest}}"
INSTALL_GO="${INSTALL_GO:-auto}"
BACKUP_KEEP="${BACKUP_KEEP:-10}"

SVC=cobalt
SVC_USER=cobalt
BIN="$ROOT/usr/local/bin/cobalt"
STAGED="$BIN.new"
PREV="$BIN.prev"
UNIT="$ROOT/etc/systemd/system/$SVC.service"
ETC="$ROOT/etc/cobalt"
ENV_FILE="$ETC/cobalt.env"
DATA="$ROOT/var/lib/cobalt"
BACKUPS="$ROOT/var/backups/cobalt"
PREFIX="$ROOT/opt/cobalt"
SRC="$PREFIX/src"
GO_MIN_MINOR=24           # server/go.mod's go line; newer toolchains are fetched by go itself
GO_INSTALL_VERSION=1.24.7 # what is installed when there is no Go, or too old a one

# The repository on GitHub, from the URL, so that a fork finds its own releases.
SLUG="$(printf '%s' "$REPO_URL" | sed -E 's#^.*github\.com[:/]+##; s#\.git$##; s#/+$##')"

# The desktop's user, for --kiosk: whoever ran sudo.
DESKTOP_USER="${SUDO_USER:-}"
[ "$DESKTOP_USER" != root ] || DESKTOP_USER=""
kiosk_entry() { # the autostart file kiosk.sh writes for DESKTOP_USER
  local home
  home="$(getent passwd "$DESKTOP_USER" | cut -d: -f6)"
  [ -n "$home" ] && printf '%s/.config/autostart/cobalt-kiosk.desktop' "$home"
}

# ---------------------------------------------------------------------------
# --uninstall: take away what an install put there, and nothing else
# ---------------------------------------------------------------------------
# The data, the settings and the user stay: losing someone's portals should
# take a command typed on purpose. Go stays too; something else may use it.
if [ "$UNINSTALL" -eq 1 ]; then
  log "Removing Cobalt TV (the portals and settings are kept)"
  systemctl disable --now "$SVC.service" >/dev/null 2>&1 || true
  rm -f "$UNIT"
  systemctl daemon-reload >/dev/null 2>&1 || true
  systemctl reset-failed "$SVC.service" >/dev/null 2>&1 || true
  rm -f "$BIN" "$STAGED" "$PREV"
  # Only the clone, so that a prefix holding anything else survives.
  rm -rf "${SRC:?}"
  rmdir "$PREFIX" 2>/dev/null || true
  ok "service stopped; its unit, /usr/local/bin/cobalt and /opt/cobalt/src removed"
  if [ -n "$DESKTOP_USER" ]; then
    entry="$(kiosk_entry || true)"
    if [ -n "$entry" ] && [ -f "$entry" ]; then
      rm -f "$entry"
      ok "the desktop no longer opens Cobalt TV ($entry removed)"
    fi
  fi
  echo
  log "Kept: the portals and what they remember in /var/lib/cobalt, the settings in /etc/cobalt,"
  log "copies of the data in /var/backups/cobalt, and the user '$SVC_USER'. To remove those too:"
  log "  sudo rm -rf /var/lib/cobalt /etc/cobalt /var/backups/cobalt && sudo userdel $SVC_USER"
  exit 0
fi

# ---------------------------------------------------------------------------
# Where this script is: in a checkout, it builds that checkout as it stands
# ---------------------------------------------------------------------------
SELF_DIR=""
if [ -n "${BASH_SOURCE[0]:-}" ] && [ -f "${BASH_SOURCE[0]}" ]; then
  SELF_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
fi
CHECKOUT=""
if [ -n "$SELF_DIR" ] && [ -f "$SELF_DIR/../server/go.mod" ] \
  && grep -q '^module github.com/chinmay28/cobalt/server$' "$SELF_DIR/../server/go.mod"; then
  CHECKOUT="$(cd "$SELF_DIR/.." && pwd)"
fi
BUILD_DIR="$SRC"
[ "$INSTALL_MODE" = source ] && [ -n "$CHECKOUT" ] && BUILD_DIR="$CHECKOUT"

UPGRADE=0
[ -f "$UNIT" ] || [ -f "$BIN" ] && UPGRADE=1

log "Cobalt TV quick start"
printf '  %-9s %s\n' "install" "$INSTALL_MODE$([ "$INSTALL_MODE" = release ] && printf ' (%s)' "${COBALT_BINARY:-$RELEASE}")"
[ "$INSTALL_MODE" = source ] && printf '  %-9s %s\n' "source" "$BUILD_DIR$([ -z "$CHECKOUT" ] && printf ' (%s, %s)' "$REPO_URL" "$REF")"
printf '  %-9s %s\n' "binary" "/usr/local/bin/cobalt"
printf '  %-9s %s\n' "data" "/var/lib/cobalt"
printf '  %-9s %s\n' "settings" "/etc/cobalt/cobalt.env"
printf '  %-9s %s\n' "service" "$SVC.service (user: $SVC_USER)"

# ---------------------------------------------------------------------------
# 1. What it needs
# ---------------------------------------------------------------------------
step "[1/7] What it needs"
APT=0
command -v apt-get >/dev/null 2>&1 && APT=1
APT_UPDATED=0
# apt-get lets one program in at a time, and a machine that updates itself
# often has one in there: this waits its turn, ten minutes at most.
APT_WAIT="${APT_WAIT:-10}" # seconds between tries
apt_get() { # arguments…
  local said tries=0
  said="$(mktemp)"
  while ! LC_ALL=C DEBIAN_FRONTEND=noninteractive NEEDRESTART_MODE=a apt-get "$@" >/dev/null 2>"$said"; do
    # "Permission denied" is about a lock too, and no waiting helps that.
    if [ "$tries" -ge 60 ] || grep -qi 'permission denied' "$said" || ! grep -qiE 'could not get lock|unable to (lock|acquire)' "$said"; then
      cat "$said" >&2
      rm -f "$said"
      return 1
    fi
    [ "$tries" -gt 0 ] || log "another program is installing software on this machine; waiting for it to finish…"
    tries=$((tries + 1))
    sleep "$APT_WAIT"
  done
  rm -f "$said"
}
ensure_cmd() { # command [package]
  command -v "$1" >/dev/null 2>&1 && return 0
  [ "$APT" -eq 1 ] || die "'$1' is missing, and there is no apt-get to install it with. Install it and run this again."
  log "installing ${2:-$1}…"
  # A list that will not refresh (some other repository is down) need not matter.
  [ "$APT_UPDATED" -eq 1 ] || { apt_get update || warn "the package lists did not all refresh; going on with what there is"; APT_UPDATED=1; }
  apt_get install -y "${2:-$1}" || die "apt-get could not install ${2:-$1}"
}
ensure_cmd curl
ensure_cmd sha256sum coreutils
GO=""
if [ "$INSTALL_MODE" = release ]; then
  ok "curl and sha256sum: a release needs nothing else"
else
  ensure_cmd git
  ensure_cmd make
  GO="$(command -v go || true)"
  [ -n "$GO" ] || [ ! -x /usr/local/go/bin/go ] || GO=/usr/local/go/bin/go
  go_minor=0
  [ -z "$GO" ] || go_minor="$("$GO" env GOVERSION 2>/dev/null | sed -nE 's/^go1\.([0-9]+).*/\1/p')"
  if [ "${go_minor:-0}" -ge "$GO_MIN_MINOR" ]; then
    ok "$("$GO" env GOVERSION) (a newer one is fetched by go itself if server/go.mod asks for it)"
  else
    if [ -n "$GO" ]; then warn "$("$GO" env GOVERSION) is too old: the server needs Go 1.$GO_MIN_MINOR or later."
    else warn "there is no Go here, and the server is built with it."; fi
    [ "$INSTALL_GO" != never ] || die "install Go 1.$GO_MIN_MINOR or later (https://go.dev/dl) and run this again, or leave INSTALL_GO unset."
    case "$(uname -m)" in
      aarch64 | arm64)  go_arch=arm64 ;;
      armv6l | armv7l)  go_arch=armv6l ;;
      x86_64 | amd64)   go_arch=amd64 ;;
      *) die "there is no Go to download for $(uname -m): install it by hand, or use COBALT_INSTALL=release" ;;
    esac
    log "installing Go $GO_INSTALL_VERSION ($go_arch) in /usr/local/go…"
    tgz="$(mktemp)"
    curl -fsSL --retry 3 -o "$tgz" "https://go.dev/dl/go${GO_INSTALL_VERSION}.linux-${go_arch}.tar.gz" \
      || die "could not download Go from go.dev"
    rm -rf /usr/local/go
    tar -C /usr/local -xzf "$tgz"
    rm -f "$tgz"
    GO=/usr/local/go/bin/go
    ok "$("$GO" env GOVERSION) installed"
  fi
fi

# ---------------------------------------------------------------------------
# 2. A user of its own
# ---------------------------------------------------------------------------
step "[2/7] The user '$SVC_USER'"
if id "$SVC_USER" >/dev/null 2>&1; then
  ok "'$SVC_USER' is there already"
else
  useradd --system --home-dir /var/lib/cobalt --no-create-home --shell "$(command -v nologin || echo /usr/sbin/nologin)" "$SVC_USER"
  ok "made the system user '$SVC_USER'"
fi

# ---------------------------------------------------------------------------
# 3. The binary, staged beside the one that is running
# ---------------------------------------------------------------------------
mkdir -p "$(dirname "$BIN")"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"; rm -f "$STAGED"' EXIT

# Runs a command as whoever owns dir: git will not read a repository that
# belongs to someone else, and a checkout should not end up owned by root.
as_owner() { # dir command…
  local dir="$1" owner
  shift
  owner="$(stat -c %U "$dir")"
  if [ "$owner" = "$(id -un)" ]; then
    "$@"
  else
    sudo -u "$owner" -H env PATH="$PATH" "$@"
  fi
}

release_arch() {
  case "$(uname -m)" in
    aarch64 | arm64) echo linux-arm64 ;;
    armv6l | armv7l) echo linux-armv6 ;;
    x86_64 | amd64)  echo linux-amd64 ;;
    *) die "no release is built for $(uname -m): run this again with COBALT_INSTALL=source" ;;
  esac
}
release_base() {
  if [ -n "${COBALT_RELEASE_BASE:-}" ]; then printf '%s' "${COBALT_RELEASE_BASE%/}"
  elif [ "$RELEASE" = latest ]; then printf 'https://github.com/%s/releases/latest/download' "$SLUG"
  else printf 'https://github.com/%s/releases/download/%s' "$SLUG" "$RELEASE"; fi
}
fetch() { curl -fsSL --retry 3 --retry-delay 2 -o "$2" "$1"; }
# What a release is fetched into, SHA256SUMS first.
GOT="$WORK/release"
mkdir -p "$GOT"
# A file the release lists in SHA256SUMS: fetched into $GOT, and refused
# unless it matches.
fetch_checked() { # name
  fetch "$(release_base)/$1" "$GOT/$1" || return 1
  grep -E " \*?$1\$" "$GOT/SHA256SUMS" > "$GOT/$1.sum" || die "SHA256SUMS does not list $1: nothing was installed"
  (cd "$GOT" && sha256sum -c "$1.sum" >/dev/null 2>&1) || die "$1 does not match its checksum: nothing was installed"
}

if [ "$INSTALL_MODE" = release ]; then
  step "[3/7] The release binary"
  if [ -n "${COBALT_BINARY:-}" ]; then
    [ -f "$COBALT_BINARY" ] || die "COBALT_BINARY=$COBALT_BINARY is not a file"
    cp "$COBALT_BINARY" "$STAGED"
    ok "took $COBALT_BINARY"
  else
    arch="$(release_arch)"
    log "downloading cobalt-$arch ($RELEASE) from $(release_base)…"
    fetch "$(release_base)/SHA256SUMS" "$GOT/SHA256SUMS" \
      || die "could not download $(release_base)/SHA256SUMS: is there a release '$RELEASE'? COBALT_INSTALL=source builds one instead."
    fetch_checked "cobalt-$arch" \
      || die "release '$RELEASE' has no cobalt-$arch: it may be older than the server. COBALT_INSTALL=source builds one instead."
    mv "$GOT/cobalt-$arch" "$STAGED"
    ok "sha256 checked against the release's SHA256SUMS"
  fi
else
  step "[3/7] The source, and a build of it"
  if [ -n "$CHECKOUT" ]; then
    warn "building the checkout this script is in, as it stands: $CHECKOUT (nothing is fetched)"
  elif [ -d "$SRC/.git" ]; then
    was="$(git -C "$SRC" rev-parse --short HEAD 2>/dev/null || true)"
    log "fetching $REF…"
    git -C "$SRC" fetch -q --filter=blob:none origin "$REF" 2>/dev/null || git -C "$SRC" fetch -q origin "$REF"
    git -C "$SRC" checkout -q -B deploy FETCH_HEAD
    ok "source at $(git -C "$SRC" rev-parse --short HEAD)${was:+ (was $was)}"
  else
    log "cloning $REPO_URL…"
    mkdir -p "$PREFIX"
    rm -rf "$SRC"
    # Not --depth 1: the version's last number is the commit count, and a
    # shallow clone has none. --filter=blob:none fetches the whole history but
    # only the files the checkout needs.
    git clone -q --no-checkout --filter=blob:none "$REPO_URL" "$SRC" 2>/dev/null \
      || git clone -q --no-checkout "$REPO_URL" "$SRC"
    git -C "$SRC" fetch -q origin "$REF" 2>/dev/null || die "the repository has no '$REF'"
    git -C "$SRC" checkout -q -B deploy FETCH_HEAD
    ok "cloned, at $(git -C "$SRC" rev-parse --short HEAD)"
  fi
  [ -f "$BUILD_DIR/server/Makefile" ] || die "no server/Makefile in $BUILD_DIR: is it Cobalt TV?"
  log "building (the old binary goes on serving meanwhile)…"
  as_owner "$BUILD_DIR" env PATH="$(dirname "$GO"):$PATH" CGO_ENABLED=0 make -s -C "$BUILD_DIR/server" build >/dev/null \
    || die "the build failed; nothing was changed"
  cp "$BUILD_DIR/server/cobalt" "$STAGED"
fi
chmod 0755 "$STAGED"
# The cheapest test there is, and it catches a binary for another machine
# before anything is swapped in.
NEW_VERSION="$("$STAGED" version 2>/dev/null || true)"
[ -n "$NEW_VERSION" ] || die "the new binary does not run on this machine (another architecture?): nothing was changed"
ok "Cobalt TV $NEW_VERSION, ready to go in"

# ---------------------------------------------------------------------------
# 4. The unit and the settings
# ---------------------------------------------------------------------------
step "[4/7] The service's unit and settings"
# A file from server/deploy, of the same version as the binary where it can
# be: from the source just built, or the release (checked like the binary),
# or the checkout this script is in, or GitHub as of the version installed.
deploy_file() { # name destination
  local tag
  if [ "$INSTALL_MODE" = source ] && [ -f "$BUILD_DIR/server/deploy/$1" ]; then cp "$BUILD_DIR/server/deploy/$1" "$2"; return; fi
  if [ -f "$GOT/SHA256SUMS" ] && grep -qE " \*?$1\$" "$GOT/SHA256SUMS"; then fetch_checked "$1"; cp "$GOT/$1" "$2"; return; fi
  if [ -n "$CHECKOUT" ] && [ -f "$CHECKOUT/server/deploy/$1" ]; then cp "$CHECKOUT/server/deploy/$1" "$2"; return; fi
  tag=main
  case "$NEW_VERSION" in v*.*.*) tag="$NEW_VERSION" ;; esac
  fetch "https://raw.githubusercontent.com/$SLUG/$tag/server/deploy/$1" "$2" \
    || fetch "https://raw.githubusercontent.com/$SLUG/main/server/deploy/$1" "$2" \
    || die "could not find server/deploy/$1"
}
deploy_file cobalt.service "$WORK/cobalt.service"
deploy_file cobalt.env "$WORK/cobalt.env"
grep -q '^ExecStart=/usr/local/bin/cobalt serve' "$WORK/cobalt.service" || die "the unit found is not Cobalt TV's"

mkdir -p "$(dirname "$UNIT")"
install -d -m 0755 "$ETC"
# The settings are the owner's once they are there: only what was asked for
# now is changed in them.
if [ -f "$ENV_FILE" ]; then
  ok "kept the settings in /etc/cobalt/cobalt.env"
else
  install -m 0600 "$WORK/cobalt.env" "$ENV_FILE"
  ok "wrote /etc/cobalt/cobalt.env"
fi
# Sets NAME=value in the settings: the line for it, commented out or not,
# becomes that, and any later one for it goes.
set_setting() { # name value
  NAME="$1" VALUE="$2" awk '
    BEGIN { name = ENVIRON["NAME"]; line = name "=" ENVIRON["VALUE"] }
    $0 ~ "^#?[ \t]*" name "=" { if (!done) { print line; done = 1 }; next }
    { print }
    END { if (!done) print line }
  ' "$ENV_FILE" > "$ENV_FILE.new"
  chmod 0600 "$ENV_FILE.new"
  mv -f "$ENV_FILE.new" "$ENV_FILE"
}
for name in COBALT_PORT COBALT_BIND COBALT_TIMEZONE COBALT_PASSWORD; do
  if [ -n "${!name:-}" ]; then
    set_setting "$name" "${!name}"
    if [ "$name" = COBALT_PASSWORD ]; then ok "set $name"; else ok "set $name=${!name}"; fi
  fi
done
setting() { sed -n "s/^$1=//p" "$ENV_FILE" | tail -n 1; }
PORT="$(setting COBALT_PORT)"
PORT="${PORT:-8027}"
BIND="$(setting COBALT_BIND)"
case "${BIND:-0.0.0.0}" in
  0.0.0.0 | :: | "[::]") ASK_HOST=127.0.0.1 ;;
  *:*)                   ASK_HOST="[$BIND]" ;;
  *)                     ASK_HOST="$BIND" ;;
esac

# ---------------------------------------------------------------------------
# 5. A copy of the data, and the swap
# ---------------------------------------------------------------------------
step "[5/7] A copy of the data, then the new binary"
SNAP=""
if [ "$UPGRADE" -eq 1 ]; then
  # Stopped first, so that nothing is half-written in the copy.
  systemctl stop "$SVC.service" >/dev/null 2>&1 || true
  if [ -d "$DATA" ] && [ -n "$(ls -A "$DATA" 2>/dev/null)" ]; then
    install -d -m 0700 "$BACKUPS"
    SNAP="$BACKUPS/cobalt-$(date +%Y%m%d-%H%M%S).tar.gz"
    tar -C "$DATA" -czpf "$SNAP" .
    chmod 0600 "$SNAP"
    ok "copied /var/lib/cobalt to ${SNAP#"$ROOT"}"
    if [ "$BACKUP_KEEP" -gt 0 ]; then
      # shellcheck disable=SC2012 # the names are ours, and have no spaces
      ls -1t "$BACKUPS"/cobalt-*.tar.gz 2>/dev/null | tail -n +"$((BACKUP_KEEP + 1))" | while read -r old; do rm -f "$old"; done
    fi
  else
    ok "no data yet: nothing to copy"
  fi
fi
[ -f "$BIN" ] && cp -f "$BIN" "$PREV"
# A rename: safe even if the old binary were still running.
mv -f "$STAGED" "$BIN"
install -m 0644 "$WORK/cobalt.service" "$UNIT"
ok "installed /usr/local/bin/cobalt and $SVC.service"

# ---------------------------------------------------------------------------
# 6. Started
# ---------------------------------------------------------------------------
step "[6/7] The service"
systemctl daemon-reload
systemctl enable "$SVC.service" >/dev/null 2>&1 || true
systemctl restart "$SVC.service"
ok "enabled and started"

# ---------------------------------------------------------------------------
# 7. Is it the new one, and does it answer?
# ---------------------------------------------------------------------------
step "[7/7] Is it running?"
INFO_URL="http://$ASK_HOST:$PORT/api/info"
answers_as() { # version: the server answers, and says it is that version
  local got
  for _ in $(seq 1 40); do
    got="$(curl -fsS --max-time 2 "$INFO_URL" 2>/dev/null | sed -n 's/.*"version" *: *"\([^"]*\)".*/\1/p' || true)"
    [ "$got" = "$1" ] && return 0
    sleep 0.5
  done
  return 1
}
restore_data() {
  [ -n "$SNAP" ] && [ -f "$SNAP" ] || return 0
  find "$DATA" -mindepth 1 -delete
  tar -C "$DATA" -xzpf "$SNAP"
}

if answers_as "$NEW_VERSION"; then
  ok "it answers at $INFO_URL as $NEW_VERSION"
  rm -f "$PREV"
elif [ -f "$PREV" ]; then
  OLD_VERSION="$("$PREV" version 2>/dev/null || echo 'the old version')"
  warn "$NEW_VERSION did not answer. Putting $OLD_VERSION and its data back…"
  systemctl stop "$SVC.service" >/dev/null 2>&1 || true
  restore_data
  mv -f "$PREV" "$BIN"
  systemctl restart "$SVC.service"
  if answers_as "$OLD_VERSION"; then
    die "$NEW_VERSION would not start, so $OLD_VERSION is running again with the data it had. Why: journalctl -u $SVC -n 80 --no-pager"
  fi
  die "neither $NEW_VERSION nor $OLD_VERSION answers. The data from before is in ${SNAP:-/var/lib/cobalt}. Why: journalctl -u $SVC -n 80 --no-pager"
else
  die "Cobalt TV did not start. Why: journalctl -u $SVC -n 80 --no-pager"
fi

# ---------------------------------------------------------------------------
# --kiosk: the desktop opens it, full screen
# ---------------------------------------------------------------------------
KIOSK_LINE=""
if [ "$KIOSK" -eq 1 ]; then
  step "The desktop, full screen"
  if [ -z "$DESKTOP_USER" ]; then
    warn "--kiosk is for the desktop's user: run this with sudo from their account. Skipped."
  elif ! command -v chromium >/dev/null 2>&1 && ! command -v chromium-browser >/dev/null 2>&1; then
    warn "--kiosk needs Chromium: sudo apt install chromium, then run this again. Skipped."
  else
    deploy_file kiosk.sh "$WORK/kiosk.sh"
    sudo -u "$DESKTOP_USER" -H env COBALT_URL="http://localhost:$PORT" sh "$WORK/kiosk.sh" >/dev/null
    ok "$DESKTOP_USER's desktop will open Cobalt TV full screen when it starts"
    KIOSK_LINE="Television:  the desktop opens it full screen (sudo bash quickstart.sh --uninstall undoes it)"
  fi
fi

# ---------------------------------------------------------------------------
# Done
# ---------------------------------------------------------------------------
[ -n "$KIOSK_LINE" ] || KIOSK_LINE="Television:  run this with --kiosk to have the Pi's desktop open it full screen"
lan="$(hostname -I 2>/dev/null | awk '{print $1}')"
verb=installed
[ "$UPGRADE" -eq 0 ] || verb=upgraded
if [ "$INSTALL_MODE" = release ]; then
  again="run it again with COBALT_INSTALL=release for the next release"
else
  again="run it again: it builds the latest $REF, keeps a copy of the data, and puts the old one back if the new one fails"
fi
cat <<DONE

${C_GREEN}Cobalt TV $NEW_VERSION is $verb and running.${C_OFF}

  Open it:     http://${lan:-<this machine>}:$PORT   from a phone, a laptop or the television
               http://localhost:$PORT           on this machine
  Settings:    /etc/cobalt/cobalt.env   (port, address, time zone, password; then: sudo systemctl restart $SVC)
  Data:        /var/lib/cobalt          (copies before each upgrade: /var/backups/cobalt)
  Upgrade:     $again
  Logs:        journalctl -u $SVC -f
  $KIOSK_LINE

  On an iPhone: open the address in Safari, tap Share, then Add to Home Screen.
${C_DIM}
  Anyone who can reach the port can watch on the account: keep it on the home network,
  or set COBALT_PASSWORD. See server/README.md, 'Who can reach it'.${C_OFF}
DONE
