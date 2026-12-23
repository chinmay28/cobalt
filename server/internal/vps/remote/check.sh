# Run on the VPS, as root, to see whether Cobalt TV can go there.
# Every line that matters is name=value; "problem" ends it.
set -u
echo "arch=$(uname -m)"
if [ ! -d /run/systemd/system ]; then echo "problem=no-systemd"; exit 0; fi
if ! command -v apt-get >/dev/null 2>&1; then
  # What the quick start needs and could not install.
  for tool in curl tar; do
    command -v "$tool" >/dev/null 2>&1 || { echo "problem=no-curl"; exit 0; }
  done
fi
echo "ready=yes"
