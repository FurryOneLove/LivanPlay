# LivanPlay

**CarPlay for ECARX IHU601/IHU602 head units (Livan, Android 9).** An independent receiver app, package `ru.who.livanplay`.

LivanPlay is a fork of [DiPlay](https://github.com/shihabal3amri/DiPlay) 0.2.15 with receiver fixes from 0.2.23. It is a modified version of DiPlay and stays under GPL-3.0. Everything DiPlay did for BYD cars (HUD, instrument-cluster outputs, vehicle data over ADB, DiLink setup) has been removed.

Install it on the **head unit**, not the iPhone. No jailbreak, dongle, Mac, account or authentication server is needed.

## Install or update

Download [the latest stable LivanPlay APK](https://github.com/FurryOneLove/LivanPlay/releases/latest) on the head unit. Install over the previous version to keep your settings. Versions before 0.3.0 require a manual upgrade.

Starting with 0.3.0, opening the app checks GitHub for stable releases once a day while CarPlay is idle. A new version appears on the home screen. **Settings → About** also offers a manual check. Downloads and Android installation require confirmation. Leave CarPlay and connect the head unit to the internet before downloading.

**Settings → Display** has separate USB and Wi-Fi frame rates (60 and 30 fps by default on ECARX). An existing saved frame rate carries over to both. Changes apply on the next connection.

## What works

| Area | State on an IHU602G |
| --- | --- |
| Wired CarPlay over USB | Picture, sound and touch confirmed |
| Wireless CarPlay over the head unit's own hotspot | Bluetooth start-up confirmed; the full session is still being tested |
| Route guidance broadcast for other apps such as LivanDim | Implemented; not yet checked on the car |
| Wi-Fi Direct | Not offered: it crashes the head unit's system process on this firmware |

This is not an Apple-certified accessory. Compatibility with every iPhone and iOS version is not guaranteed.

## Head-unit notes

- **USB permission.** When the iPhone is plugged in, Android asks which app handles it. Choose LivanPlay and **Always**; other system dialogs on this head unit can open underneath the app.
- **Automatic setup.** LivanPlay runs the one-time head-unit setup itself after each install and boot, when root or network ADB is available: it sets the package installer (so the car's CarService does not crash on an app without one), grants the VPN, microphone and DUMP permissions, and disables the QDLink USB handler. The commands below are only a fallback; Settings → Permissions and help lists the ones still missing, with a "Set up automatically" and a "Check again" button.
- **Local VPN.** The wired link runs through a local VPN that never leaves the car. The firmware has no VPN consent dialog, so LivanPlay approves it through network ADB. Fallback, if it could not: `adb shell appops set ru.who.livanplay ACTIVATE_VPN allow`
- **QDLink.** The stock QDLink app also grabs an iPhone over USB. Fallback, if automatic setup could not disable it: `adb shell pm disable-user --user 0 com.neusoft.ssp.ces.c4.car.assistant`
- **Installer.** After an update the package has no installer again. Fallback: `adb shell su 2000 -c 'pm set-installer ru.who.livanplay com.android.shell'` (it always prints `Success`; check with `pm list packages -i`).
- **CarPlay auto-connect.** LivanPlay starts with the head unit and watches passively for the paired iPhone. With **CarPlay auto-connect** on (the default), CarPlay starts by itself when the iPhone is on the cable or connects over Bluetooth; the cable wins. Swiping LivanPlay away in Recents is the emergency stop: CarPlay stops and does not relaunch until the iPhone is unplugged or its Bluetooth reconnects. After three automatic launches in 15 minutes that never reach a live session, auto-start pauses. The watcher never switches the hotspot on; only a real wireless attempt does.
- **Wireless.** Turn Bluetooth on, pair the iPhone with the head unit, switch the head unit's Wi-Fi hotspot on, and save the hotspot's exact name and password in **Settings → Connection setup**. Android 9 does not let an app read them, so a typo fails silently.
- **Car data for the iPhone (experimental).** **Settings → Advanced** on IHU601/602 can send the car's wheel speed with gear, and its remaining range, to the iPhone. Both are off by default, not yet tested in a car, and take effect at the next connection. No location is sent.
- **Route guidance.** LivanPlay publishes CarPlay's next maneuver, distances, remaining time and road as a generic broadcast, `ru.who.livanplay.ROUTE_GUIDANCE`, that any app can receive at runtime; apps such as LivanDim adapt to it. Nothing is sent while CarPlay has no route, and nothing is addressed to a particular app. See [the contract](docs/ROUTE_GUIDANCE_BROADCAST.md).

## Build

See [Build from source](docs/BUILD.md); the main app is the `mobile` module. Differences from DiPlay:

- The Gradle daemon JDK pin is removed, so the project builds with the installed JDK (17 or newer).
- Release signing reads `keystore.properties` in the project root, or the environment variables from the build guide.
- Runtime authentication assets come from `DIPLAY_AUTH_ASSETS_DIR` or a sibling `LivanPlay-runtime-assets` directory. Neither the signing key nor these assets are in the repository.

## Documentation

The guides under `docs/` come from DiPlay and still describe it; the connection, privacy and build guides apply here too.

- [Install and connect](docs/INSTALL.md)
- [Existing Wi-Fi / Same LAN](docs/EXISTING_WIFI.md)
- [Privacy and diagnostic reports](docs/PRIVACY.md)
- [Credits and licenses](docs/THIRD_PARTY_NOTICES.md)

## Source and credits

Based on [DiPlay](https://github.com/shihabal3amri/DiPlay), which is based on [xcertplay](https://github.com/shilapi/xcertplay), both GPL-3.0. The home and settings UI adapts [DiAuto](https://github.com/shihabal3amri/DiAuto), AGPL-3.0; that license is included in `docs/licenses`. Preserve those notices when distributing modifications. CarPlay and its icon belong to Apple Inc.; no affiliation with or endorsement by Apple or any car maker is implied.

The release APK contains the experimental accessory identity described in the [third-party notices](docs/THIRD_PARTY_NOTICES.md). The Git repository excludes all accessory and Android signing keys; tests generate synthetic identities at runtime.
