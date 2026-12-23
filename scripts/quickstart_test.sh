#!/usr/bin/env bash
# Tests for scripts/quickstart.sh: the script itself, run for real, into a
# directory standing in for / (COBALT_ROOT), with systemctl and useradd
# replaced by stand-ins. The stand-in systemctl starts the installed binary
# as the unit would, so "it answers" means a real Cobalt server answered.
#
# Needs Go, git, curl and make, as a source install does; not root.
# Run: scripts/quickstart_test.sh
set -u
here="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "$here/.." && pwd)"
work="$(mktemp -d)"
root="$work/root"
stubs="$work/stubs"
failures=0
mkdir -p "$root" "$stubs"

# --- the stand-ins ----------------------------------------------------------
# systemctl: start runs the binary as cobalt.service would (its settings file,
# COBALT_DATA=/var/lib/cobalt), in the background; stop stops it.
cat > "$stubs/systemctl" <<'STUB'
#!/usr/bin/env bash
r="$COBALT_ROOT"
echo "$*" >> "$r/systemctl.log"
stop() {
  [ -f "$r/service.pid" ] || return 0
  pid="$(cat "$r/service.pid")"
  kill "$pid" 2>/dev/null
  for _ in $(seq 1 50); do kill -0 "$pid" 2>/dev/null || break; sleep 0.1; done
  rm -f "$r/service.pid"
}
start() {
  mkdir -p "$r/var/lib/cobalt"
  (
    set -a
    . "$r/etc/cobalt/cobalt.env"
    set +a
    export COBALT_DATA="$r/var/lib/cobalt"
    exec "$r/usr/local/bin/cobalt" serve
  ) >> "$r/service.log" 2>&1 < /dev/null &
  echo $! > "$r/service.pid"
}
case "$1" in
  start) start ;;
  restart) stop; start ;;
  stop) stop ;;
  disable) [ "${2:-}" = --now ] && stop ;;
esac
exit 0
STUB
cat > "$stubs/useradd" <<'STUB'
#!/bin/sh
echo "$*" >> "$COBALT_ROOT/useradd.log"
STUB
chmod +x "$stubs/systemctl" "$stubs/useradd"

cleanup() {
  COBALT_ROOT="$root" "$stubs/systemctl" stop
  rm -rf "$work"
}
trap cleanup EXIT

# --- helpers ----------------------------------------------------------------
check() { # name want got
  if [ "$2" = "$3" ]; then
    echo "ok   $1"
  else
    echo "FAIL $1: want '$2', got '$3'"
    failures=$((failures + 1))
  fi
}
yes_() { # name command…: passes if the command does
  local name="$1"
  shift
  if "$@" >/dev/null 2>&1; then check "$name" yes yes; else check "$name" yes no; fi
}
no_() { # name command…: passes if the command does not
  local name="$1"
  shift
  if "$@" >/dev/null 2>&1; then check "$name" no yes; else check "$name" no no; fi
}

# --- waiting for apt-get ----------------------------------------------------
# The function itself, with an apt-get that is busy $BUSY times and then says $SAY.
apt="$work/apt"
mkdir -p "$apt"
cat > "$apt/apt-get" <<'STUB'
#!/bin/sh
n="$(cat "$APT_DIR/n" 2>/dev/null || echo 0)"
echo $((n + 1)) > "$APT_DIR/n"
if [ "$n" -lt "$BUSY" ]; then echo "E: Could not get lock /var/lib/apt/lists/lock. It is held by process 1 (apt-get)" >&2; exit 100; fi
if [ -n "$SAY" ]; then echo "$SAY" >&2; exit 100; fi
STUB
chmod +x "$apt/apt-get"
apt_get_with() { # busy say: how it ended, and how often apt-get was asked
  rm -f "$apt/n"
  APT_DIR="$apt" BUSY="$1" SAY="$2" APT_WAIT=0 PATH="$apt:$PATH" bash -c "
    log() { echo \"\$*\"; }
    $(sed -n '/^APT_WAIT=/p; /^apt_get()/,/^}/p' "$here/quickstart.sh")
    apt_get install -y make" > "$apt/out" 2>&1
  echo "$? $(cat "$apt/n")"
}
check "a busy apt-get is waited for" "0 4" "$(apt_get_with 3 "")"
check "which is said once" 1 "$(grep -c 'waiting for it to finish' "$apt/out")"
check "but not for ever" "1 61" "$(apt_get_with 99 "")"
check "no root is not waited for" "1 1" "$(apt_get_with 0 "E: Could not open lock file /var/lib/dpkg/lock-frontend - open (13: Permission denied)
E: Unable to acquire the dpkg frontend lock (/var/lib/dpkg/lock-frontend), are you root?")"
check "nor is any other failure" "1 1" "$(apt_get_with 0 "E: Unable to locate package make")"

port=$((20000 + RANDOM % 20000))
base="http://127.0.0.1:$port"
# Runs the quick start into the stand-in root; its output is in $work/out.
quickstart() { # env assignments… -- arguments…
  local envs=()
  while [ $# -gt 0 ] && [ "$1" != -- ]; do envs+=("$1"); shift; done
  [ "${1:-}" != -- ] || shift
  env PATH="$stubs:$PATH" COBALT_ROOT="$root" INSTALL_GO=never "${envs[@]}" \
    bash "$here/quickstart.sh" "$@" > "$work/out" 2>&1
}
version_answered() { curl -fsS --max-time 2 "$base/api/info" 2>/dev/null | sed -n 's/.*"version" *: *"\([^"]*\)".*/\1/p'; }
profiles() { curl -fsS --max-time 2 "$base/api/profiles" 2>/dev/null | grep -o '"name":"[^"]*"' | tr '\n' ' '; }
show_output() { sed 's/^/     | /' "$work/out"; }

# --- a first install --------------------------------------------------------
quickstart COBALT_PORT="$port" COBALT_BIND=127.0.0.1 -- || { echo "FAIL the first install:"; show_output; exit 1; }
installed="$("$root/usr/local/bin/cobalt" version)"
check "a first install builds the checkout it is in, and starts it" "$installed" "$(version_answered)"
yes_ "the unit is server/deploy/cobalt.service" cmp "$repo/server/deploy/cobalt.service" "$root/etc/systemd/system/cobalt.service"
check "the port asked for is in the settings" "COBALT_PORT=$port" "$(grep '^COBALT_PORT=' "$root/etc/cobalt/cobalt.env")"
check "and the address" "COBALT_BIND=127.0.0.1" "$(grep '^COBALT_BIND=' "$root/etc/cobalt/cobalt.env")"
check "the settings are for root alone" "600" "$(stat -c %a "$root/etc/cobalt/cobalt.env")"
yes_ "a user of its own is made" grep -q -- '--system .*cobalt$' "$root/useradd.log"
no_ "a first install has no data to copy" test -d "$root/var/backups/cobalt"

curl -fsS -o /dev/null -X POST "$base/api/profiles" -H 'Content-Type: application/json' -H "Origin: $base" \
  -d '{"name":"Living room","portalUrl":"http://portal.invalid/stalker_portal/c/","mac":"00:1A:79:00:00:01"}'
check "a portal is added" '"name":"Living room" ' "$(profiles)"

# --- run again --------------------------------------------------------------
printf '# mine\n' >> "$root/etc/cobalt/cobalt.env"
quickstart COBALT_TIMEZONE=Europe/London -- || { echo "FAIL the second run:"; show_output; failures=$((failures + 1)); }
check "a second run starts it again" "$installed" "$(version_answered)"
check "the portal is still there" '"name":"Living room" ' "$(profiles)"
yes_ "the settings are kept as they were" grep -q '^# mine$' "$root/etc/cobalt/cobalt.env"
check "with what was asked for this time" "COBALT_TIMEZONE=Europe/London" "$(grep '^COBALT_TIMEZONE=' "$root/etc/cobalt/cobalt.env")"
check "the port is not lost" "COBALT_PORT=$port" "$(grep '^COBALT_PORT=' "$root/etc/cobalt/cobalt.env")"
check "the setting is in the file once" "1" "$(grep -c 'COBALT_TIMEZONE=' "$root/etc/cobalt/cobalt.env")"
snap="$(find "$root/var/backups/cobalt" -name 'cobalt-*.tar.gz' 2>/dev/null | head -n 1)"
yes_ "the data was copied before the swap" tar -tzf "$snap" ./profiles.json

# --- a release --------------------------------------------------------------
case "$(uname -m)" in
  aarch64 | arm64) arch=linux-arm64 ;;
  armv6l | armv7l) arch=linux-armv6 ;;
  *) arch=linux-amd64 ;;
esac
dist="$work/dist"
mkdir -p "$dist"
cp "$root/usr/local/bin/cobalt" "$dist/cobalt-$arch"
cp "$repo/server/deploy/cobalt.service" "$repo/server/deploy/cobalt.env" "$dist/"
(cd "$dist" && sha256sum "cobalt-$arch" cobalt.service cobalt.env > SHA256SUMS)
good_sums="$(cat "$dist/SHA256SUMS")"

sed -i "s/^[0-9a-f]\{64\}  cobalt-$arch\$/$(printf '0%.0s' $(seq 1 64))  cobalt-$arch/" "$dist/SHA256SUMS"
cp "$root/usr/local/bin/cobalt" "$work/before"
if quickstart COBALT_INSTALL=release COBALT_RELEASE_BASE="file://$dist" --; then
  check "a binary that does not match SHA256SUMS is refused" refused installed
else
  yes_ "a binary that does not match SHA256SUMS is refused" grep -q 'does not match its checksum' "$work/out"
fi
yes_ "and nothing was swapped" cmp "$work/before" "$root/usr/local/bin/cobalt"
check "and the old one goes on serving" "$installed" "$(version_answered)"

printf '%s\n' "$good_sums" > "$dist/SHA256SUMS"
if quickstart COBALT_INSTALL=release COBALT_RELEASE_BASE="file://$dist" --; then
  check "a release is installed from its SHA256SUMS" "$installed" "$(version_answered)"
else
  check "a release is installed from its SHA256SUMS" installed failed
  show_output
fi
yes_ "it says it checked it" grep -q 'sha256 checked' "$work/out"

# --- an upgrade that will not start -----------------------------------------
# Says it is a newer version, spoils the data, and dies.
cat > "$work/bad" <<'BAD'
#!/bin/sh
case "$1" in
  version) echo v2099.1.1 ;;
  *) echo spoiled > "$COBALT_DATA/profiles.json"; exit 1 ;;
esac
BAD
chmod +x "$work/bad"
if quickstart COBALT_INSTALL=release COBALT_BINARY="$work/bad" --; then
  check "an upgrade that will not start fails" failed succeeded
else
  yes_ "an upgrade that will not start fails, and says the old one is back" grep -q 'is running again' "$work/out"
fi
check "the old version answers again" "$installed" "$(version_answered)"
yes_ "the old binary is back" cmp "$work/before" "$root/usr/local/bin/cobalt"
check "with the data it had" '"name":"Living room" ' "$(profiles)"
no_ "and no old binary is left lying about" test -e "$root/usr/local/bin/cobalt.prev"

# --- piped from the web: a clone ----------------------------------------------
git clone -q "$repo" "$work/origin"
ref="$(git -C "$work/origin" rev-parse --abbrev-ref HEAD)"
if env PATH="$stubs:$PATH" COBALT_ROOT="$root" INSTALL_GO=never COBALT_REPO="$work/origin" COBALT_REF="$ref" \
  bash < "$here/quickstart.sh" > "$work/out" 2>&1; then
  check "piped in, it clones the repository and builds that" "$("$root/usr/local/bin/cobalt" version)" "$(version_answered)"
else
  check "piped in, it clones the repository and builds that" installed failed
  show_output
fi
yes_ "the clone is in /opt/cobalt/src" git -C "$root/opt/cobalt/src" rev-parse HEAD
check "at the commit asked for" "$(git -C "$work/origin" rev-parse HEAD)" "$(git -C "$root/opt/cobalt/src" rev-parse HEAD 2>/dev/null)"

# --- what it will not do ----------------------------------------------------
no_ "an option it does not know is refused" quickstart -- --frobnicate
yes_ "--help says how to use it" quickstart -- --help
yes_ "--help tells of --uninstall" grep -q -- '--uninstall' "$work/out"

# --- taking it away ---------------------------------------------------------
quickstart -- --uninstall || { echo "FAIL --uninstall:"; show_output; failures=$((failures + 1)); }
check "--uninstall stops it" "" "$(version_answered)"
no_ "the unit is gone" test -e "$root/etc/systemd/system/cobalt.service"
no_ "the binary is gone" test -e "$root/usr/local/bin/cobalt"
no_ "the clone is gone" test -e "$root/opt/cobalt"
yes_ "the portals are kept" test -s "$root/var/lib/cobalt/profiles.json"
yes_ "the settings are kept" grep -q '^# mine$' "$root/etc/cobalt/cobalt.env"
yes_ "the copies of the data are kept" test -f "$snap"

echo
if [ "$failures" -ne 0 ]; then
  echo "$failures failed"
  exit 1
fi
echo "all passed"
