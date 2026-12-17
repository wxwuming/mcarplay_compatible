# mcarplay_compatible

<img src="docs/branding/mcarplay-icon.png" align="right" width="88" height="88" alt="mcarplay app icon">

**[简体中文](README.md)** · English · [Download APK](https://github.com/wxwuming/mcarplay_compatible/releases) · [Issues](https://github.com/wxwuming/mcarplay_compatible/issues) · [Changelog](CHANGELOG.md)

[![Android 12+](https://img.shields.io/badge/Android-12%2B-3DDC84?logo=android&logoColor=white)](#install-and-connect)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

**Use Xiaomi CarWith on a head unit that supports wireless CarPlay.** Install **mcarplay** on your Android phone to send
navigation and music to the car and control CarWith from the car's touchscreen. The head unit shows Xiaomi's CarWith interface,
not the iOS CarPlay launcher.

[wxwuming/mcarplay_compatible](https://github.com/wxwuming/mcarplay_compatible) is a compatibility fork of
[wangxso/mcarplay](https://github.com/wangxso/mcarplay). [@wxwuming](https://github.com/wxwuming) independently develops,
tests and maintains this fork's changes, focusing on Bluetooth reconnection, screen recovery and receiver compatibility.
The app is still called `mcarplay` and the standard package is still `com.mcarplay.app`.
**This fork publishes its own builds. The in-app updater checks only this repository.**

> Experimental. Configure and test while parked. Meeting the Android version requirement or finding a vehicle profile in
> settings does not mean that a particular phone or vehicle has passed testing.

## Install and connect

### Get the APK

- **For regular use:** Open [Releases](https://github.com/wxwuming/mcarplay_compatible/releases) and download
  `mcarplay-<version>.apk` under **Assets**. The same release includes `SHA256SUMS.txt`.
- **If there is no release yet or you want to test a recent commit:** [Build locally](#build-locally).
  This repository does not automatically build or publish APKs through GitHub Actions.

**Already have mcarplay installed?** Android blocks in-place updates when the package names match but the signing certificates differ.
Upstream builds, this fork's releases and even separate debug builds may use different keys. If switching requires an uninstall,
note your settings and save any reports you need first. Uninstalling removes local app data.

### First connection

1. Use a phone running Android 12 (API 31) or later and a head unit with **wireless CarPlay**. For CarWith, the phone needs
   Xiaomi CarWith and Xiaomi CarLife. This repository does not include those APKs.
2. Enable Bluetooth and Wi-Fi, then pair the phone with the car. Open **Connect → Before you connect → Choose device**
   and select the head unit. Leave **Vehicle profile** on **Automatic** for the first attempt.
3. Choose a **Display source** from the table below and enable sound if needed. Tap **Connect** and follow the phone and
   head unit prompts to confirm the connection and join the hotspot.
4. Check that the map updates, music plays through the car speakers, and taps and swipes land where you expect.
   Disconnect before switching display sources.

On a fresh app launch, the safety and license notice opens and can be closed immediately; there is no countdown or forced
acceptance. It is also available under **Settings → Disclaimer**.

| Display source | What you see | Requirements |
| --- | --- | --- |
| **CarWith** | Xiaomi's navigation, media and app interface | Disconnect other CarLife receivers first. Native audio needs no separate screen capture permission. Older CarWith versions without a public entry point may require starting a native session manually. |
| **Custom dashboard** (experimental) | Map, music card and app dock. Opens installed apps such as Amap, Baidu Maps, Google Maps and Waze. | Start [Shizuku](https://shizuku.rikka.app/) and grant access. Audio requires recording and screen capture permissions, and the player must allow playback capture. |

The dashboard uses notification access for track information and cover art, and phone permission for each SIM's signal and
network type. Neither is required for CarWith. By default, the car's Wi-Fi is used only for projection, while Android selects
the network for other apps. **Prefer car network** requires Shizuku and takes effect on the next connection.

### Maintainer-reported device setup

| Phone and components | Head unit | Observed result and limits |
| --- | --- | --- |
| Redmi K80 Pro (`24122RKC7C`, Android 17; full HyperOS build unknown); CarWith `4.0.23-20261016`, CarLife `8.8.5 (274)` | Mercedes-Benz MBUX (`MB_D-M2-6 / 5.0.0 / 320.17.8`, 1748×720) | The owner reported repeated screen handoff/release and return recovery without freezing while using the custom dashboard source. The report confirms `dashboard`, not native CarWith video. App-side video writes do not prove receiver display, audible audio or touch. Native CarWith handoff on this hardware still needs a separate vehicle test. |

This is the only device/version combination in this fork's documented MBUX handoff findings; it is not a general compatibility list. The native CarWith video path still needs an in-car test on this setup. See [this fork's dated device findings](docs/CARWITH-ENTRY-FINDINGS.md).

### Detect and remember a receiver

After choosing a device, open **Detect this head unit → Start detection (with sound)**. Confirm that the picture works before
saving. Leave sound and touch unverified if you haven't tested them. Settings are stored per device on your phone. Cancelling
or failing a trial keeps the previous settings. The optional Bluetooth retry temporarily disconnects the car's Bluetooth call
and music profiles. See [detection steps and limits](docs/RECEIVER-AUTODETECT.md).

### Check for updates

While parked, disconnect CarPlay, stop the CarWith self-test and open **Settings → Check for updates**. **Include prereleases**
is on by default. Turn it off for stable releases only. The updater checks only
[wxwuming/mcarplay_compatible Releases](https://github.com/wxwuming/mcarplay_compatible/releases). It never falls back to
upstream or downloads Actions artifacts. If no release qualifies, the app reports that no installable version is available.
The [changelog](CHANGELOG.md) includes upstream history, so an entry there does not mean this fork has published that release.

The app checks the SHA-256 digest, package, version, Android compatibility and signing certificate before asking you to confirm
in the system installer. The `remote` flavor cannot use standard APK updates. Builds without a release tag cannot order previews
of the same base version. Use the release page for those. The full installation flow still needs on-device testing with two
versions signed by the same key. See [update behavior and limitations](docs/UPDATES.md).

## Connection troubleshooting

| Symptom | What to try first |
| --- | --- |
| Bluetooth is paired, but CarPlay just spins | Keep the pairing. Start connecting in mcarplay, then select your phone in the car's CarPlay device list. If the phone is waiting for the head unit to connect back, leave it running for about 60 seconds instead of stopping or pairing again. |
| The car hotspot has no Internet access | Projection works offline. Enable Wi-Fi and mobile data on the phone and leave **Prefer car network** off. If Android keeps joining the hotspot automatically, disable auto-connect for that hotspot only. |
| Wi-Fi disconnects during discovery after joining | While parked, keep the app in the foreground. If prompted, tap **Retry** to request the projection-only network once. Export a diagnostic report if it disconnects again. |
| The receiver requires the phone's real Bluetooth address | Enter the address from Android settings under **Before you connect → Phone Bluetooth address**, or authorize Shizuku to read it. Do not post it in a public issue. |
| Both the car UI and projection stop responding when switching to the car's home screen or camera | Stop the session on the phone. MBUX trials with default Pause and Keep sending previously froze; the owner later reported repeated successful handoff/recovery with the dashboard source. The experiment remains off by default. Native CarWith source has code coverage but no vehicle result yet. To test that path, follow the [parked steps](docs/SCREEN-RETURN-DIAGNOSTICS.md) for one ordinary home-screen round trip in P with the parking brake on; stop from the phone if the car UI misbehaves, and do not test the camera. |

<details>
<summary>Compatibility fallbacks and experiments: try only the one matching your symptom</summary>

Open **Settings → Car settings → Display**. These options are off by default. Change one at a time and reconnect to compare.
If it does not help, the screen goes black or the session disconnects, stop on the phone, turn the option off and reconnect.

| Option | When to try it and what to watch for |
| --- | --- |
| Video during a screen loan → Keep sending | Pause is the default. With Automatic, native CarWith and the dashboard can keep existing video transmission during an exclusive temporary loan without requesting control; ordinary takeovers still pause. Refreshes configuration and the IDR on return. A December 17 MBUX dashboard trial kept sending but still froze: this is not a confirmed fix. The receiver may not hide incoming video. Do not repeat this failed MBUX trial; stop projection and select Pause. Do not test camera handoff on this vehicle. |
| Video when the car takes the screen → Release CarPlay screen stream on handoff | Mutually exclusive with Keep sending; select Automatic. Selecting Release for the first time explicitly enables both dashboard and native CarWith paths in this version. A Release preference saved by an older version is not silently extended: tap the selected Release option in settings to confirm its native-source scope. A successful screen TAKE or valid high-constraint BORROW releases only the CarPlay screen stream. The CarWith source session, audio and control remain active, but video is not forwarded to the closed sender while suspended. After an explicit screen return or allowed `requestUI`, the screen stream is rebuilt and resumes from a new IDR; it never reclaims the screen on a timer. The owner reported successful MBUX handoffs with the dashboard source. Native CarWith still has no vehicle result. Pause remains the default. Test only one ordinary home-screen round trip while safely parked; stop from the phone if the car UI misbehaves and do not test the camera. |
| Transcode immediately on size mismatch | Try for a black or stretched CarWith picture when the source size differs from the negotiated stream size. Transcoding increases phone heat and power consumption. |
| Try audio when no format is declared | Tries PCM at 48 kHz if the car can play sound but advertises no usable media format. May cause silence or a disconnect. |
| Try unencrypted after pairing fails | Only for older receivers known to accept unencrypted sessions exclusively. Tries one unencrypted session after ordinary pairing failure, never after a 403 response. |
| Chery: ask head unit to turn off Bluetooth | Only for troubleshooting Chery Bluetooth conflicts. Switching off the ignition before disconnecting can leave Bluetooth off on the next start. |
| Passat return to CarPlay | Only for trouble reopening CarPlay with the Volkswagen profile selected. The disconnect strategy may mistake a lack of touch input for failure. Not yet vehicle-tested. |

</details>

### Report a problem in this repository

- [Report a connection problem](https://github.com/wxwuming/mcarplay_compatible/issues/new?template=connection_bug.yml):
  include the failure time, steps to reproduce, on-screen messages, display source and any settings you changed.
- [Submit a vehicle compatibility report](https://github.com/wxwuming/mcarplay_compatible/issues/new?template=vehicle_report.yml):
  include the app build, phone model, HyperOS / Android, CarWith and Xiaomi CarLife versions, vehicle model and year, and
  head-unit firmware. Report picture, sound, touch and reconnection separately.

Export a redacted report from **Diagnostics** right after reproducing the issue. Review it before sharing. After a crash, reopen
the app and export immediately, before clearing data or reinstalling. Standard builds never upload reports automatically.

If you already experienced a freeze after leaving the camera view, follow the [parked capture steps (Chinese)](docs/SCREEN-RETURN-DIAGNOSTICS.md):
keep one display source and Pause, report the camera-exit operation and approximate time from the prior attempt only, then long-press
the log export icon for the full retained, redacted report. Do not test while driving.
**Do not post unredacted `remote/debug` reports, raw captures, pairing keys, VINs or precise locations.**
See [diagnostics and error codes](docs/DIAGNOSTICS.md).

## Interface and test records

The phone app has three tabs: Connect, Settings and Diagnostics. Switch between Simplified Chinese and English in Settings.
These screenshots are from an Android emulator.

| Connect | Settings | Diagnostics |
| --- | --- | --- |
| <img src="docs/screenshots/ui-connect-light.png" width="230" alt="Connection and readiness checklist"> | <img src="docs/screenshots/ui-settings-light.png" width="230" alt="App settings"> | <img src="docs/screenshots/ui-diagnostics-light.png" width="230" alt="Diagnostics and logs"> |

Dark theme: [Connect](docs/screenshots/ui-connect-dark.png) · [Settings](docs/screenshots/ui-settings-dark.png) ·
[Diagnostics](docs/screenshots/ui-diagnostics-dark.png) · [Car display settings](docs/screenshots/ui-display-dark.png)

The following historical records are retained from upstream. They are not tests of this fork's release APKs or a list of supported vehicles; see the maintainer's test setup and [dated device findings](docs/CARWITH-ENTRY-FINDINGS.md) above for this fork's own evidence.

- **Phone:** The [HyperOS OS1–OS4 matrix](docs/screenshots/carwith-hyperos-carlife-matrix-2026-11-04.png) records sustained
  CarWith video output on emulators. It does not test receiver decoding, sound or touch.
- **Bench:** Try [DiPlay](https://github.com/shihabal3amri/DiPlay) on another Android device or
  [WinPlay](https://github.com/Roylyl/WinPlay) on Windows. See the [DiPlay photo](docs/screenshots/diplay-carwith-photo.jpg)
  and [WinPlay screenshot](docs/screenshots/winplay-1.2.4-video-output.png).
- **Vehicle:** A manual wireless connection was recorded on a 2022 Chery Arrizo 8. The
  [dashboard](docs/screenshots/chery-arrizo8-2026-10-31-1237-redacted.png) and
  [navigation](docs/screenshots/chery-arrizo8-2026-10-31-1305-redacted.png) images are AI-redacted crops of user photos.
  The images alone do not establish sound, touch or session duration.

More: [Dated device findings](docs/CARWITH-ENTRY-FINDINGS.md) · [Vehicle coverage](docs/VEHICLE-COVERAGE.md) ·
[Auto-connect testing](docs/AUTO-CONNECT.md)

## Vision and architecture

Compatibility decisions start with what a receiver advertises and how it behaves during a connection. Model-specific rules
are a last resort. For example, sending a video frame does not prove the car displayed it. The detection wizard therefore
asks you to confirm the picture before saving a configuration. See the [receiver compatibility policy](docs/RECEIVER-COMPATIBILITY.md).

![CarWith supplies media over local CarLife channels. mcarplay connects over Bluetooth iAP2, sends media over Wi-Fi and AirPlay, and relays touch to CarWith.](docs/diagrams/architecture.svg)

The project has one Gradle module, `app`. The main sources are under [com/mcarplay/app](app/src/main/java/com/mcarplay/app/):

| Responsibility | Code and dependencies |
| --- | --- |
| Display sources | `carlife/` reads H.264 and PCM from CarWith and advertises EasyConn via JmDNS. `ui/car/` uses Shizuku for the custom dashboard. |
| Connections and compatibility | `SessionController.kt` and `session/` coordinate connection attempts. `compat/` selects policies from receiver information. |
| Wireless transport | `bt/` and `iap2/` negotiate over Bluetooth. `net/` uses Android network service discovery. `airplay/` uses Bouncy Castle for pairing and encryption. |
| Media and input | `video/` and `audio/` process media. `input/` maps head-unit touch events and keys. |
| Diagnostics and updates | `diagnostics/` records connection stages and generates reports. `update/` checks this repository's releases and verifies APKs. |

For developers: [Architecture](docs/ARCHITECTURE-REFACTOR.md) · [Implementation history](IMPLEMENTATION_PLAN.md) ·
[Contribution guidelines](AGENTS.md)

## Build locally

Use JDK 21, Android SDK Platform 35 and Build Tools 35.0.0. Set `ANDROID_HOME` or configure `sdk.dir` in an untracked
`local.properties` file.

```bash
git clone https://github.com/wxwuming/mcarplay_compatible.git
cd mcarplay_compatible
./gradlew :app:assembleStandardDebug
```

In Windows PowerShell, use `./gradlew.bat :app:assembleStandardDebug`. The output is
`app/build/outputs/apk/standard/debug/app-standard-debug.apk`. Use `standard` for regular builds and `remote` for development
and debugging only. Run these Gradle checks locally before submitting a PR:

```bash
./gradlew spotlessCheck :app:testStandardDebugUnitTest \
  :app:lintStandardDebug :app:assembleStandardDebug \
  :app:testRemoteDebugUnitTest --tests 'com.mcarplay.app.bridge.*' --tests 'com.mcarplay.app.usb.*'
```

`main` accepts changes through pull requests only. Direct pushes are blocked.
See [GitHub setup and publishing](docs/GITHUB_SETUP.md) for signing, tags and manual releases. Keep the same signing key
for subsequent releases.

## Credits and license

This fork started at [wangxso/mcarplay commit `a9faadf`](https://github.com/wangxso/mcarplay/commit/a9faadf9c3f0745e0c98c271006878ad3456df0d).
The upstream project derives from [CarDeck](https://github.com/shaonialife/cardeck).
[View this fork's changes since that commit](https://github.com/wxwuming/mcarplay_compatible/compare/a9faadf9c3f0745e0c98c271006878ad3456df0d...main).

Thanks to the upstream authors, contributors and users who provided test
records. The source is distributed under the [MIT license](LICENSE) with the [upstream notice](NOTICE) and
[third-party notices](THIRD_PARTY_NOTICES.md) preserved.

This project is not MFi-certified or affiliated with Apple, Xiaomi or vehicle manufacturers.
Read the [disclaimer](DISCLAIMER.md) before use.
