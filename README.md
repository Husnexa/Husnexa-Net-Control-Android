# Husnexa Net Control for Android

Android app to see who is on your network and to control your FiberHome (StormFiber) modem from your phone. Built with
Kotlin and Jetpack Compose. Crafted by M. Husnan.

The Windows version is a separate project: [Husnexa-Net-Control](https://github.com/Husnexa/Husnexa-Net-Control).

<p align="center"><img src="docs/screenshots/demo.gif" alt="Net Control for Android demo" width="320"></p>

## Download

Get **`HusnexaNetControl.apk`** from the [latest release](https://github.com/Husnexa/Husnexa-Net-Control-Android/releases/latest), open it on the phone and allow
"install unknown apps" for the app you opened it from (Android asks once). Android 8.0 or newer.
The file is signed with the maintainer's own key (certificate name `M.Husnan`), not by Google Play.

### Download by QR code

Point the phone's camera at this code. It always opens the newest `HusnexaNetControl.apk`.

<p align="center"><img src="docs/qr-download.png" alt="QR code for the latest HusnexaNetControl.apk" width="220"></p>

Already have the app? Open *Settings → Share the app → Show QR code* and let another phone scan it, or use *Share link*.

Direct link to the newest file:
`https://github.com/Husnexa/Husnexa-Net-Control-Android/releases/latest/download/HusnexaNetControl.apk`

## Screenshots

*(All device names, MACs and the modem address in the screenshots are made-up demo data from a test modem on an emulator.)*

| Router: Devices | Wi-Fi | Speed test |
|---|---|---|
| <img src="docs/screenshots/router-devices.png" width="240"> | <img src="docs/screenshots/router-wifi.png" width="240"> | <img src="docs/screenshots/router-speedtest.png" width="240"> |

| Parental control | Modem | Settings |
|---|---|---|
| <img src="docs/screenshots/router-parental.png" width="240"> | <img src="docs/screenshots/router-modem.png" width="240"> | <img src="docs/screenshots/settings.png" width="240"> |

| Share by QR code |
|---|
| <img src="docs/screenshots/share-qr.png" width="240"> |

## Features

- **Router** – log in to the modem (`http://192.168.100.1`, admin account; tick **Remember password** to type it only once) and use five sections:
  - **Devices**: every device with its real name, **Block** and **Speed Limit**
  - **Wi-Fi**: change the name and password, switch 2.4 GHz / 5 GHz on or off
  - **Speed test**: the modem's own internet line (download and upload)
  - **Parental**: schedules with allowed times and devices
  - **Modem**: restart, change the modem login password
- **Devices** – network scan with names, MAC, vendor, nicknames and trust flags
- **Speed** – live speed dial, graph and ping
- **Apps** – data used per app (needs "usage access")
- **Updates** – the app checks this repository's latest release; the file is downloaded, checked (address, size and
  SHA-256) and handed to Android's installer.
- **Share the app** – QR code and share link for the download.

The modem allows one login at a time: press **Logout** when you are done. Changing the Wi-Fi password or restarting the
modem disconnects your phone for a while. Phones use a different private MAC per Wi-Fi name; for devices that change
MAC, set the phone's Wi-Fi privacy option to "Use device MAC".

## Privacy

The modem password is sent only to your own modem. It is saved only when you tick **Remember password**: encrypted with a
key in this phone's Android Keystore, and deleted when you remove the tick. The update check is one
anonymous HTTPS request to the GitHub API for this repository's latest release. To show a device's maker, the app asks
api.macvendors.com about the first half of its MAC address (the part that names the maker, never the full address).
Internet ping goes to 8.8.8.8. Nothing else about you or your network is sent anywhere. Use it only on a network you own
or administer.

## Build

JDK 17 and the Android SDK (platform 35) are needed.

```powershell
.\gradlew.bat testDebugUnitTest assembleRelease
```

A signed release build needs your own `keystore.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) next
to `gradlew.bat`. That file and the keystore are git-ignored and must never be committed.

## Publishing a new version (for the maintainer)

1. Set `versionName` in `app/build.gradle.kts` to the new number (for example `1.2.0`) and raise `versionCode`.
2. Build, test on a phone, then create a GitHub Release whose tag is `v` + that number (`v1.2.0`) and attach the apk
   named exactly `HusnexaNetControl.apk`. Installed copies offer the update by themselves.

## Support

Questions, problems or ideas: email **[support@husnexa.pk](mailto:support@husnexa.pk)** or [open an issue](https://github.com/Husnexa/Husnexa-Net-Control-Android/issues).

Website: **[husnexa.pk/apps/net-control-android](https://husnexa.pk/apps/net-control-android/)**

## License

[MIT](LICENSE) © M. Husnan
