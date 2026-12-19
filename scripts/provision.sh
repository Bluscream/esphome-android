#!/usr/bin/env bash
# Pushes ESPHome for Android settings to a device over ADB (no UI). Secrets come from the HA ESPHome secrets file
# and travel as JSON over stdin (`content write`), which adbd does not log; nothing secret is printed or put on a
# command line. Result: `adb logcat -s ESPHomeProvision`.
# Usage: scripts/provision.sh <adb-serial> <ssid> [manual-address]
set -euo pipefail
dev=$1 ssid=$2 address=${3:-}
secrets=/var/mnt/hass/esphome/secrets.yaml
password=$(grep -oP '^wifi_pw2: &wifi_pw2 "\K[^"]+' "$secrets")
key=$(grep -oP '^api_key: &api_key "\K[^"]+' "$secrets")
# The devices' own fallback access points (`wifi: ap: password: !secret wifi_pw`).
ap=$(grep -oP '^wifi_pw: &\w+ "\K[^"]+' "$secrets" || true)  # optional: blank = no AP joining
# The devices' OTA password (`ota: password:` in the `ota:` secret block).
ota=$(awk '/^ota:/{f=1;next} f&&/^[^ ]/{f=0} f&&/^  password:/{sub(/^  password: */,"");gsub(/^"|"$/,"");print;exit}' "$secrets")
# A YAML alias (`*name`) points at an anchored value elsewhere in the file (`key: &name "value"`).
if [[ $ota == \** ]]; then
    ota=$(grep -oP "&${ota#\*}\s+\"\K[^\"]+" "$secrets" | head -1)
fi
# The default web_server login (`auth:` under the `web_server:` secret block); aliases resolved like above.
web_field() {
    local v
    v=$(awk -v k="$1" '/^web_server:/{f=1;next} f&&/^[^ ]/{f=0} f&&$1==k":"{sub(/^ *[a-z]+: */,"");gsub(/^"|"$/,"");print;exit}' "$secrets")
    if [[ $v == \** ]]; then v=$(grep -oP "&${v#\*}\s+\"\K[^\"]+" "$secrets" | head -1); fi
    printf '%s' "$v"
}
web_user=$(web_field username) web_pw=$(web_field password)
P_SSID=$ssid P_PW=$password P_KEY=$key P_ADDR=$address P_AP=$ap P_OTA=$ota P_WU=$web_user P_WP=$web_pw python3 -c 'import json, os
print(json.dumps({"ssid": os.environ["P_SSID"], "password": os.environ["P_PW"],
                  "api_key": os.environ["P_KEY"], "address": os.environ["P_ADDR"],
                  "ap_password": os.environ["P_AP"], "ota_password": os.environ["P_OTA"],
                  "web_user": os.environ["P_WU"], "web_password": os.environ["P_WP"]}))' |
    adb -s "$dev" shell content write --uri content://io.esphome.app.provision/config
sleep 1
adb -s "$dev" logcat -d -s ESPHomeProvision:I | tail -1
