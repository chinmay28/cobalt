# Run on the VPS, as root, with a .tar.gz of Cobalt TV's source on its input:
# unpacks it where only root can read, and says where.
set -euo pipefail
dir="$(mktemp -d)"
tar -xzf - -C "$dir" --no-same-owner
echo "dir=$dir"
