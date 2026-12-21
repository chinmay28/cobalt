#!/bin/sh
# Installs a released Cobalt TV server. Kept so that the address it was given
# out at goes on working: what it did is now scripts/quickstart.sh with
# COBALT_INSTALL=release, which also builds from source, upgrades with a copy
# of the data and a way back, and uninstalls. See that script's head.
#
#   curl -fsSL https://raw.githubusercontent.com/chinmay28/cobalt/main/server/deploy/install.sh | sudo sh
#
# COBALT_VERSION, COBALT_BINARY and COBALT_RELEASE_BASE mean what they did.
set -eu

QUICKSTART=https://raw.githubusercontent.com/chinmay28/cobalt/main/scripts/quickstart.sh
COBALT_INSTALL=${COBALT_INSTALL:-release}
export COBALT_INSTALL

command -v bash >/dev/null 2>&1 || { echo "install.sh: bash is needed" >&2; exit 1; }
here=$(dirname "$0")
if [ -f "$here/../../scripts/quickstart.sh" ]; then
    exec bash "$here/../../scripts/quickstart.sh" "$@"
fi
command -v curl >/dev/null 2>&1 || { echo "install.sh: curl is needed: sudo apt install curl" >&2; exit 1; }
script=$(mktemp)
trap 'rm -f "$script"' EXIT
curl -fsSL --retry 3 -o "$script" "$QUICKSTART" || { echo "install.sh: could not download $QUICKSTART" >&2; exit 1; }
bash "$script" "$@"
