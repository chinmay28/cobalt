#!/bin/sh
# Makes this Raspberry Pi's desktop start straight into Cobalt TV, full
# screen, for a Pi plugged into the television.
#
#   sh kiosk.sh            start Cobalt TV when the desktop does
#   sh kiosk.sh --remove   stop doing so
#
# Run it as the user who logs in to the desktop (not with sudo). It adds one
# file, an autostart entry that opens Chromium in kiosk mode at the Cobalt
# server on this machine; it changes nothing else. The Pi must be set to log
# in to the desktop by itself: sudo raspi-config, System Options, Boot / Auto
# Login, Desktop Autologin.
set -eu

URL=${COBALT_URL:-http://localhost:8027}
ENTRY="${XDG_CONFIG_HOME:-$HOME/.config}/autostart/cobalt-kiosk.desktop"

if [ "${1:-}" = "--remove" ]; then
    rm -f "$ENTRY"
    echo "Removed $ENTRY. The desktop will start as it used to."
    exit 0
fi
[ "$(id -u)" -ne 0 ] || { echo "kiosk.sh: run it as the desktop's user, not as root" >&2; exit 1; }

BROWSER=
for name in chromium chromium-browser; do
    if command -v "$name" >/dev/null 2>&1; then BROWSER=$(command -v "$name"); break; fi
done
[ -n "$BROWSER" ] || { echo "kiosk.sh: Chromium is not installed: sudo apt install chromium" >&2; exit 1; }

mkdir -p "$(dirname "$ENTRY")"
# --kiosk: full screen, no bars. --autoplay-policy: sound starts without a
# click, as a television's does. The rest keep dialogs off a screen that has
# no mouse to dismiss them with.
cat > "$ENTRY" <<ENTRY_END
[Desktop Entry]
Type=Application
Name=Cobalt TV
Comment=Cobalt TV, full screen
Exec=$BROWSER --kiosk --app=$URL --autoplay-policy=no-user-gesture-required --noerrdialogs --disable-infobars --disable-session-crashed-bubble --no-first-run --disable-features=Translate --check-for-update-interval=31536000
X-GNOME-Autostart-enabled=true
ENTRY_END

echo "Wrote $ENTRY"
echo "Cobalt TV ($URL) will open full screen the next time the desktop starts."
echo "To leave it: Alt+F4 on a keyboard. To undo this: sh kiosk.sh --remove"
