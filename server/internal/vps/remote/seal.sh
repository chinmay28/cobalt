# Run on the VPS, as whoever the key was added for: takes the key out of
# their authorized_keys, now that the tunnel has a user of its own.
# Given: PUBLIC_KEY. Everything else in the file stays as it is.
set -euo pipefail
keys="$HOME/.ssh/authorized_keys"
blob="$(printf '%s\n' "$PUBLIC_KEY" | cut -d' ' -f2)"
[ -n "$blob" ] || exit 1
if [ -f "$keys" ] && grep -qF -- "$blob" "$keys"; then
  rest="$(mktemp)"
  trap 'rm -f "$rest"' EXIT
  grep -vF -- "$blob" "$keys" > "$rest" || true
  # Written into the file, not over it: its owner and mode stay.
  cat "$rest" > "$keys"
fi
if [ -f "$keys" ] && grep -qF -- "$blob" "$keys"; then exit 1; fi
echo "sealed=yes"
