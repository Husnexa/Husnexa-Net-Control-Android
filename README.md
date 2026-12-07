# Husnexa Net Control for Android

Android app to see who is on your network and to control your FiberHome (StormFiber) modem from your phone. Built with
Kotlin and Jetpack Compose. Crafted by M.Husnan.

The Windows version is a separate project: [Husnexa-Net-Control](https://github.com/Husnexa/Husnexa-Net-Control).

## Download

Get **`HusnexaNetControl.apk`** from the [latest release](../../releases/latest), open it on the phone and allow
"install unknown apps" for the app you opened it from (Android asks once). Android 8.0 or newer.
The file is signed with the maintainer's own key (certificate name `M.Husnan`), not by Google Play.

**Download by QR code:** open *Settings → Share the app → Show QR code* on a phone that already has the app. Another
phone that scans it with its camera downloads the latest version.

Direct link to the newest file:
`https://github.com/Husnexa/Husnexa-Net-Control-Android/releases/latest/download/HusnexaNetControl.apk`

## Features

- **Router** – log in to the modem (`http://192.168.100.1`, admin account) and use five sections:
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

The modem password is typed into the app and sent only to your own modem; it is not stored. The update check is one
anonymous HTTPS request to the GitHub API for this repository's latest release. Nothing about you or your network is
sent anywhere else. Use it only on a network you own or administer.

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

## License

[MIT](LICENSE) © M.Husnan
