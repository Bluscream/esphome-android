# ESPHome for Android

An Android app that talks to ESPHome devices directly over the ESPHome native API — no Home Assistant needed.
It started as a "suitcase guard" (an ESP in a bag that raises an alarm on the phone) and grew into a general
ESPHome client.

> Unofficial. Not affiliated with or endorsed by the ESPHome project or the Open Home Foundation.

## Features

- **Native API client** with Noise encryption (`api: encryption: key:`), for every ESPHome entity type:
  sensors, binary sensors, switches, lights, covers, fans, climate, numbers, selects, text, buttons, locks, valves, …
- **Multi-device:** finds devices by mDNS or manual `host:port`, and stays connected to every device in reach.
- **Home-Assistant-style device page** with entity sheets, per-device logs and web-interface links
  (with an optional default `web_server` login).
- **Offline command queue:** commands for a device that is out of reach are sent when it comes back.
- **Per-entity alert rules** that raise notifications and alarms, kept running in a foreground service
  and restarted after boot or app update.
- **Android Device Controls** (power menu / quick controls) for all controllable entities.
- **OTA firmware updates** from the app, with a check that the image is meant for that device.
- **Phone hotspot for devices** (optional, via [Shizuku](https://shizuku.rikka.app/)): starts a soft AP the
  ESP can join when there is no other Wi-Fi, and shows a Wi-Fi QR code for it.
- Per-device API keys are encrypted with an Android Keystore key; secrets and password-mode text values
  are kept out of logs.

Requires Android 11 (API 30) or newer.

## Build

```sh
scripts/build.sh          # unit tests, lint (warnings are errors), debug + release APKs
scripts/device-test.sh <adb-serial>   # instrumented tests on a connected device
```

`build.sh` expects JDK 21 and the Android SDK; on the author's machine it re-runs itself inside a
`build-box` distrobox, so adjust `jdk=` or run `./gradlew assembleDebug` directly.

## Provisioning by adb

`scripts/provision.sh <adb-serial> <ssid> [manual-address]` writes settings (hotspot SSID, API key, …)
through the app's provisioning content provider, so a device can be set up without typing secrets on it.

## License

MIT
