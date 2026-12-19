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
ap=$(grep -oP '^wifi_pw: &\w+ "\K[^"]+' "$secrets")
P_SSID=$ssid P_PW=$password P_KEY=$key P_ADDR=$address P_AP=$ap python3 -c 'import json, os
print(json.dumps({"ssid": os.environ["P_SSID"], "password": os.environ["P_PW"],
                  "api_key": os.environ["P_KEY"], "address": os.environ["P_ADDR"],
                  "ap_password": os.environ["P_AP"]}))' |
    adb -s "$dev" shell content write --uri content://io.esphome.app.provision/config
sleep 1
adb -s "$dev" logcat -d -s ESPHomeProvision:I | tail -1
