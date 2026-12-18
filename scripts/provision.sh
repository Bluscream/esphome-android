#!/usr/bin/env bash
# Pushes Suitcase Guard settings to a device over ADB (no UI). Secrets come from the HA ESPHome secrets file
# and are passed straight to the device, never printed.
# Usage: scripts/provision.sh <adb-serial> <ssid> [manual-address]
set -euo pipefail
dev=$1 ssid=$2 address=${3:-}
secrets=/var/mnt/hass/esphome/secrets.yaml
password=$(grep -oP '^wifi_pw2: &wifi_pw2 "\K[^"]+' "$secrets")
key=$(grep -oP '^api_key: &api_key "\K[^"]+' "$secrets")
q() { printf '%q' "$1"; }
adb -s "$dev" shell content call --uri content://dev.bluscream.suitcase.provision --method set \
    --extra "ssid:s:$(q "$ssid")" --extra "password:s:$(q "$password")" --extra "api_key:s:$(q "$key")" \
    --extra "address:s:$(q "$address")" --extra keep_hotspot:b:false
