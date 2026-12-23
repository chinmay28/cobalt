# Run on the VPS, as root: a user that can open connections and do nothing
# else, for the everyday tunnel. Given: PUBLIC_KEY ("ssh-ed25519 AAAA… name").
# Another device's key stays; this one's is replaced.
set -euo pipefail
ROOT="${ROOT:-}"
NAME=cobalt-tunnel
HOME_DIR="$ROOT/var/lib/$NAME"
if ! id "$NAME" >/dev/null 2>&1; then
  useradd --system --home-dir "/var/lib/$NAME" --no-create-home --shell "$(command -v nologin || echo /usr/sbin/nologin)" "$NAME"
fi
# A locked password ("!") locks the key out too where sshd does not use PAM.
# "*" is no password anyone can type, and not a lock.
usermod -p '*' "$NAME"
# Root's own, so that the user cannot widen what its key may do.
install -d -m 0755 "$HOME_DIR" "$HOME_DIR/.ssh"
keys="$HOME_DIR/.ssh/authorized_keys"
blob="$(printf '%s\n' "$PUBLIC_KEY" | cut -d' ' -f2)"
[ -n "$blob" ] || { echo "problem=no-key"; exit 1; }
touch "$keys"
{ grep -vF -- "$blob" "$keys" || true
  printf 'restrict,port-forwarding,command="/bin/false" %s\n' "$PUBLIC_KEY"; } > "$keys.new"
chmod 0644 "$keys.new"
mv -f "$keys.new" "$keys"
echo "user=$NAME"
