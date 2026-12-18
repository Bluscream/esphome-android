#!/usr/bin/env bash
# Fills Suitcase Guard's settings dialog over ADB for on-device testing.
# Re-reads the layout before every field (the keyboard shifts it), clears the field, then types.
# Secrets come from the HA ESPHome secrets file and are never printed.
# Usage: scripts/adb-fill-settings.sh <adb-serial> <ssid> <manual-address|"">
set -euo pipefail

dev=$1 ssid=$2 address=$3
secrets=/var/mnt/hass/esphome/secrets.yaml
password=$(grep -oP '^wifi_pw2: &wifi_pw2 "\K[^"]+' "$secrets")
key=$(grep -oP '^api_key: &api_key "\K[^"]+' "$secrets")

adb_() { adb -s "$dev" shell "$@"; }

# Prints "x y" for the centre of the n-th (0-based) EditText, or of the node whose text equals $2.
center() {
    adb_ uiautomator dump /sdcard/sg-ui.xml >/dev/null
    adb_ cat /sdcard/sg-ui.xml | python3 -c '
import re, sys
xml = sys.stdin.read()
nodes = re.findall(r"<node [^>]*>", xml)
want = sys.argv[1]
if want.isdigit():
    nodes = [n for n in nodes if "android.widget.EditText" in n]
    node = nodes[int(want)]
else:
    node = next(n for n in nodes if f"text=\"{want}\"" in n)
x1, y1, x2, y2 = map(int, re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", node).groups())
print((x1 + x2) // 2, (y1 + y2) // 2)
' "$1"
}

fill() {
    local idx=$1 value=$2
    read -r x y < <(center "$idx")
    adb_ input tap "$x" "$y"
    sleep 1
    # A password manager overlay (Bitwarden "Vault is locked") covers secure fields; Back closes only the overlay.
    if overlay_shown; then
        adb_ input keyevent KEYCODE_BACK
        sleep 0.6
        read -r x y < <(center "$idx")
        adb_ input tap "$x" "$y"
        sleep 0.6
        if overlay_shown; then adb_ input keyevent KEYCODE_BACK; sleep 0.6; fi
    fi
    adb_ input keyevent KEYCODE_MOVE_END
    # shellcheck disable=SC2046 # one KEYCODE_DEL word per deleted character is intended
    adb_ input keyevent $(printf 'KEYCODE_DEL %.0s' $(seq 1 80))
    [[ -n "$value" ]] && adb_ input text "$(printf '%q' "$value")"
    sleep 0.8
}

overlay_shown() {
    adb_ uiautomator dump /sdcard/sg-ui.xml >/dev/null
    adb_ cat /sdcard/sg-ui.xml | grep -q 'package="com.x8bit.bitwarden"'
}

dialog_open() {
    adb_ uiautomator dump /sdcard/sg-ui.xml >/dev/null
    adb_ cat /sdcard/sg-ui.xml | grep -q 'text="Hotspot SSID"'
}

if ! dialog_open; then
    read -r x y < <(center "Settings")
    adb_ input tap "$x" "$y"
    for _ in 1 2 3 4 5 6; do sleep 1; dialog_open && break; done
fi
fill 0 "$ssid"
fill 1 "$password"
fill 3 "$key"
fill 4 "$address"
read -r x y < <(center "Save")
adb_ input tap "$x" "$y"
echo "saved"
