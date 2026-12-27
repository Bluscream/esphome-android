<p align="center">
  <img src="docs/banner.png" alt="ESPHome for Android" width="100%">
</p>

<p align="center">
  <a href="https://github.com/Bluscream/esphome-android/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/Bluscream/esphome-android?logo=android&color=18BCF2"></a>
  <a href="https://github.com/Bluscream/esphome-android/releases"><img alt="Downloads" src="https://img.shields.io/github/downloads/Bluscream/esphome-android/total?color=18BCF2"></a>
  <img alt="Android 11+" src="https://img.shields.io/badge/Android-11%2B-3DDC84?logo=android&logoColor=white">
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white">
  <a href="LICENSE"><img alt="MIT license" src="https://img.shields.io/github/license/Bluscream/esphome-android"></a>
</p>

An Android app that talks to ESPHome devices directly over the ESPHome native API — no Home Assistant needed.
It started as a "suitcase guard" (an ESP in a bag that raises an alarm on the phone) and grew into a general
ESPHome client.

> **Unofficial.** Not affiliated with or endorsed by the ESPHome project or the Open Home Foundation.
> The ESPHome logo is theirs and is used here only to show what the app works with.

<details open>
<summary><b>Screenshots</b></summary>

| Overview | Device page | Entity sheet | Device drawer |
| :---: | :---: | :---: | :---: |
| <img src="docs/screenshots/overview.png" width="200"> | <img src="docs/screenshots/device.png" width="200"> | <img src="docs/screenshots/entity.png" width="200"> | <img src="docs/screenshots/drawer.png" width="200"> |
| Every device in reach, kept connected by the background service | Controls and sensors, Home-Assistant style | Tap an entity to control it (here a light: on/off, brightness, colour) | All devices, settings and logs |

</details>

> [!NOTE]
> ## Install
>
> <img align="right" width="150" src="docs/fdroid-qr.png" alt="QR code: add the F-Droid repository">
>
> ### [F-Droid](https://fdroid.link/#https://fdroid.minopia.de/fdroid/repo?fingerprint=6F9F2C2D1C3961C60CDD524F8C23538EE2D1455379D4BD7A6E6CF527E416C949) (recommended)
>
> Scan the code or [open this link](https://fdroid.link/#https://fdroid.minopia.de/fdroid/repo?fingerprint=6F9F2C2D1C3961C60CDD524F8C23538EE2D1455379D4BD7A6E6CF527E416C949) on your device, tap **Add repository**, then install **ESPHome**. F-Droid tells you about updates.
>
> ### [Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/Bluscream/esphome-android)
>
> [Add ESPHome](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/Bluscream/esphome-android) to get updates straight from GitHub.
>
> ### [APK](https://github.com/Bluscream/esphome-android/releases/latest)
>
> Download `esphome-android-<version>.apk`, open it and allow installing from that source. You have to update it yourself.
>
> <details>
> <summary>Add the F-Droid repository by hand</summary>
>
> In F-Droid, open the repository list, tap **+** and enter `fdroid.minopia.de`. The fingerprint must match:
>
> ```
> 6F9F2C2D1C3961C60CDD524F8C23538EE2D1455379D4BD7A6E6CF527E416C949
> ```
>
> This is the developer's own repository, not the official F-Droid one. It also has Bluscream's other apps.
>
> </details>

Releases are signed with the project's own key. SHA-256 certificate fingerprint:

```
85:0C:57:5E:03:06:9F:CA:62:9D:5A:A9:6B:6C:24:8B:4A:9D:16:A1:D9:B2:13:7B:6A:EC:1A:4A:15:3B:4B:C8
```

Requires Android 11 (API 30) or newer.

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

## Build

```sh
scripts/build.sh                      # unit tests, lint (warnings are errors), debug + release APKs
scripts/device-test.sh <adb-serial>   # instrumented tests on a connected device
```

`build.sh` expects JDK 21 and the Android SDK; on the author's machine it re-runs itself inside a
`build-box` distrobox, so adjust `jdk=` or run `./gradlew assembleDebug` directly.

Release signing reads `keystore.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) from the
project root, or from the path in `KEYSTORE_PROPERTIES`. Without it, release builds are signed with the debug key.

## Provisioning by adb

`scripts/provision.sh <adb-serial> <ssid> [manual-address]` writes settings (hotspot SSID, API key, …)
through the app's provisioning content provider, so a device can be set up without typing secrets on it.

## License

MIT
