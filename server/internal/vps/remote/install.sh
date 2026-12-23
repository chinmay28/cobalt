# Run on the VPS, as root: installs Cobalt TV with its own quick start, or
# upgrades the one that is there, and has it answer this machine alone.
#
# Given: DIR, the source as receive.sh unpacked it, with the program itself at
# $DIR/cobalt when home has one that runs on this kind of machine; VERSION,
# what it is; NEW_PASSWORD, for a Cobalt that has none yet; ZONE, the time zone
# the box is in at home. Says how it is getting on in the quick start's own
# words, and at the end where the server answers and its password.
#
# Nothing is asked of GitHub: the repository may not be public.
set -euo pipefail
ROOT="${ROOT:-}"
ENV_FILE="$ROOT/etc/cobalt/cobalt.env"
setting() { [ ! -f "$ENV_FILE" ] || sed -n "s/^$1=//p" "$ENV_FILE" | tail -n 1; }
swap=""
tidy() {
  if [ -n "$swap" ]; then swapoff "$swap" 2>/dev/null || true; rm -f "$swap"; fi
  rm -rf "$DIR"
}
trap tidy EXIT

password="$(setting COBALT_PASSWORD)"
[ -n "$password" ] || password="$NEW_PASSWORD"
export COBALT_BIND=127.0.0.1 COBALT_PASSWORD="$password" COBALT_TIMEZONE="$ZONE" VERSION TERM=dumb

if [ -f "$DIR/cobalt" ] && chmod 0755 "$DIR/cobalt" && "$DIR/cobalt" version >/dev/null 2>&1; then
  COBALT_INSTALL=release COBALT_BINARY="$DIR/cobalt" bash "$DIR/scripts/quickstart.sh"
else
  # Building wants a gigabyte or so; the smallest VPSs have half of one.
  have="$(awk '/^(MemTotal|SwapTotal):/ { kb += $2 } END { print int(kb / 1024) }' /proc/meminfo)"
  if [ "$have" -lt 1400 ]; then
    swap="$ROOT/var/cobalt-build.swap"
    if ! { (umask 077; dd if=/dev/zero of="$swap" bs=1M count=1024 status=none) && mkswap "$swap" >/dev/null && swapon "$swap"; } 2>/dev/null; then
      rm -f "$swap"
      swap=""
    fi
  fi
  COBALT_INSTALL=source bash "$DIR/scripts/quickstart.sh"
fi
port="$(setting COBALT_PORT)"
echo "port=${port:-8027}"
echo "password=$password"
echo "installed=$("$ROOT/usr/local/bin/cobalt" version)"
