#!/bin/sh
# Installs Cobalt TV on a Raspberry Pi (or any Linux with systemd) as a
# service that starts with the machine.
#
#   curl -fsSL https://raw.githubusercontent.com/chinmay28/cobalt/main/server/deploy/install.sh | sudo sh
#
# It downloads the latest release's binary for this machine, checks it against
# the release's SHA256SUMS, and installs it with a hardened systemd unit under
# a user of its own. Run it again to upgrade: settings and portals are kept.
#
#   COBALT_VERSION=v2026.12.34   a particular release, in place of the latest
#   COBALT_BINARY=./cobalt       a binary already on this machine, in place of
#                                a download (one you built: see the README)
#   COBALT_RELEASE_BASE=https://mirror.example/cobalt
#                                where cobalt-<platform> and SHA256SUMS are
#                                fetched from, in place of GitHub
set -eu

REPO=chinmay28/cobalt
RAW="https://raw.githubusercontent.com/$REPO/main/server/deploy"

say() { printf '%s\n' "$*"; }
die() { printf 'install.sh: %s\n' "$*" >&2; exit 1; }

[ "$(id -u)" -eq 0 ] || die "run it as root: sudo sh install.sh"
command -v systemctl >/dev/null 2>&1 || die "this machine has no systemd; run 'cobalt serve' some other way"

case "$(uname -m)" in
    aarch64 | arm64) ARCH=linux-arm64 ;;
    armv6l | armv7l) ARCH=linux-armv6 ;;
    x86_64 | amd64) ARCH=linux-amd64 ;;
    *) die "no release is built for $(uname -m); build one from source (see server/README.md)" ;;
esac

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

fetch() { # url file
    if command -v curl >/dev/null 2>&1; then
        curl -fsSL --retry 3 -o "$2" "$1"
    elif command -v wget >/dev/null 2>&1; then
        wget -q -O "$2" "$1"
    else
        die "neither curl nor wget is installed"
    fi
}

if [ -n "${COBALT_BINARY:-}" ]; then
    [ -f "$COBALT_BINARY" ] || die "COBALT_BINARY=$COBALT_BINARY is not a file"
    cp "$COBALT_BINARY" "$WORK/cobalt"
else
    if [ -n "${COBALT_RELEASE_BASE:-}" ]; then
        BASE=$COBALT_RELEASE_BASE
    elif [ -n "${COBALT_VERSION:-}" ]; then
        BASE="https://github.com/$REPO/releases/download/$COBALT_VERSION"
    else
        BASE="https://github.com/$REPO/releases/latest/download"
    fi
    say "Downloading cobalt-$ARCH..."
    fetch "$BASE/cobalt-$ARCH" "$WORK/cobalt-$ARCH" || die "could not download $BASE/cobalt-$ARCH"
    fetch "$BASE/SHA256SUMS" "$WORK/SHA256SUMS" || die "could not download $BASE/SHA256SUMS"
    # Only the line for this file, and it must be there: a list that does not
    # name the binary vouches for nothing.
    grep " cobalt-$ARCH\$" "$WORK/SHA256SUMS" > "$WORK/sum" || die "SHA256SUMS does not list cobalt-$ARCH"
    (cd "$WORK" && sha256sum -c sum >/dev/null) || die "cobalt-$ARCH does not match its checksum; nothing was installed"
    mv "$WORK/cobalt-$ARCH" "$WORK/cobalt"
fi
chmod 0755 "$WORK/cobalt"
VERSION=$("$WORK/cobalt" version) || die "the binary does not run on this machine"

# The unit and the settings file: beside this script when it is run from a
# checkout, fetched when it is piped from the web.
HERE=$(dirname "$0")
take() { # name
    if [ -f "$HERE/$1" ]; then cp "$HERE/$1" "$WORK/$1"; else fetch "$RAW/$1" "$WORK/$1" || die "could not fetch $1"; fi
}
take cobalt.service
take cobalt.env

if ! id cobalt >/dev/null 2>&1; then
    useradd --system --home-dir /var/lib/cobalt --shell /usr/sbin/nologin cobalt
fi
install -m 0755 "$WORK/cobalt" /usr/local/bin/cobalt
install -m 0644 "$WORK/cobalt.service" /etc/systemd/system/cobalt.service
install -d -m 0755 /etc/cobalt
# Settings already there are the owner's: they are left alone.
[ -f /etc/cobalt/cobalt.env ] || install -m 0600 "$WORK/cobalt.env" /etc/cobalt/cobalt.env

systemctl daemon-reload
systemctl enable cobalt >/dev/null 2>&1
systemctl restart cobalt

PORT=$(sed -n 's/^COBALT_PORT=\([0-9][0-9]*\).*/\1/p' /etc/cobalt/cobalt.env | tail -n 1)
PORT=${PORT:-8027}
ADDR=$(hostname -I 2>/dev/null | awk '{print $1}')
say ""
say "Cobalt TV $VERSION is installed and running."
say ""
say "  On this machine:      http://localhost:$PORT"
[ -z "$ADDR" ] || say "  From the network:     http://$ADDR:$PORT"
say ""
say "  Settings:             /etc/cobalt/cobalt.env   (then: sudo systemctl restart cobalt)"
say "  Logs:                 journalctl -u cobalt -f"
say "  As the TV's screen:   see server/README.md, 'The Pi as the television's box'"
