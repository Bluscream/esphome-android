#!/usr/bin/env bash
# On-device tests (app/src/androidTest): storage and Device Controls with the real Android classes.
#   scripts/device-test.sh <adb-serial>
# Needs the APKs from scripts/build.sh. Installs the debug app (io.esphome.app.debug) and its test APK, runs them,
# and always uninstalls both again: the release app and its data are never touched, and no second copy of the
# app is left behind to start its own background service on the next boot.
set -euo pipefail

serial="${1:?usage: device-test.sh <adb-serial>}"
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
apks="$root/app/build/outputs/apk"
app=io.esphome.app.debug

cleanup() {
    adb -s "$serial" uninstall "$app.test" >/dev/null 2>&1 || true
    adb -s "$serial" uninstall "$app" >/dev/null 2>&1 || true
}
trap cleanup EXIT

adb -s "$serial" install -r "$apks/debug/app-debug.apk"
adb -s "$serial" install -r "$apks/androidTest/debug/app-debug-androidTest.apk"
out="$(adb -s "$serial" shell am instrument -w "$app.test/androidx.test.runner.AndroidJUnitRunner")"
echo "$out"
# `am instrument` exits 0 even when tests fail; the summary line decides.
grep -qE '^OK \([0-9]+ tests?\)' <<<"$out"
