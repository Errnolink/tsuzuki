<div align="center">

# Tsuzuki

**A manga reader for Android and Windows that keeps both in step.**
The same library, the same categories, the same page, on your phone and your PC.

[![Download for Android](https://img.shields.io/badge/Download-Android-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://github.com/Errnolink/tsuzuki/releases/latest/download/tsuzuki-arm64-v8a.apk)
[![Download for Windows](https://img.shields.io/badge/Download-Windows-0078D4?style=for-the-badge&logo=windows&logoColor=white)](https://github.com/Errnolink/tsuzuki/releases/latest/download/TsuzukiReader-win-Setup.exe)

[![Latest release](https://img.shields.io/github/v/release/Errnolink/tsuzuki?style=flat-square&label=release)](https://github.com/Errnolink/tsuzuki/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/Errnolink/tsuzuki/total?style=flat-square)](https://github.com/Errnolink/tsuzuki/releases)
[![License](https://img.shields.io/github/license/Errnolink/tsuzuki?style=flat-square)](LICENSE)

<img src="docs/images/android.png" alt="Tsuzuki on Android: Library, Feed and Browse" width="100%">

</div>

## What it does

- **MangaDex built in.** Follows, lists, recommendations and a Feed of new chapters, with no extension to install.
- **Extensions too.** Add any extension store, browse its sources, and merge their chapters into a MangaDex title.
- **A reader that keeps its place.** Paged (left to right, right to left, vertical) and webtoon, with a page minimap you can drag, long screenshots and per-series settings.
- **Glass and motion.** Navigation that floats over your covers, title pages that take their colours from the cover, and transitions that follow your finger.
- **Phone and PC in sync.** Pair once with a QR code and your library and reading progress move both ways over Wi-Fi. No account, no server.

## Windows

A native WinUI 3 manga reader. It works on its own, and it is also the sync hub for your phone.

<div align="center">
<img src="docs/images/windows.png" alt="Tsuzuki on Windows: Home with Continue reading and New chapters" width="100%">
</div>

## Install

| Platform | File | Notes |
|---|---|---|
| Android 10+ | [`tsuzuki-arm64-v8a.apk`](https://github.com/Errnolink/tsuzuki/releases/latest/download/tsuzuki-arm64-v8a.apk) | Almost every phone from the last few years. For other CPUs use [`tsuzuki-universal.apk`](https://github.com/Errnolink/tsuzuki/releases/latest/download/tsuzuki-universal.apk). Android asks once to allow installs from your browser or file manager. The app updates itself and keeps your library. |
| Windows 10 / 11 (64-bit) | [`TsuzukiReader-win-Setup.exe`](https://github.com/Errnolink/tsuzuki/releases/latest/download/TsuzukiReader-win-Setup.exe) | The installer is not code-signed, so SmartScreen asks once: **More info**, then **Run anyway**. Allow Tsuzuki on private networks on first run so your phone can reach it. Updates install on restart. |

All releases: [Releases page](https://github.com/Errnolink/tsuzuki/releases). What changed in each: [`CHANGELOG.md`](CHANGELOG.md).

## Pairing

1. **Windows:** open **Devices** in the sidebar. A QR code appears.
2. **Android:** scan it with the camera and confirm **Pair**, or scan it from Settings > Backup & sync. You can also type the address and key shown on the PC.

Both devices need the same network, and Windows must treat it as Private. Tailscale works too. The protocol is in [`docs/SYNC.md`](docs/SYNC.md).

## Building

| App | Requirements | Command (from its folder) |
|---|---|---|
| Android | JDK 17 or 21, Android SDK (`local.properties` or `ANDROID_HOME`) | `./gradlew :app:assembleRelease` |
| Windows | .NET 10 SDK, Windows SDK 10.0.26100 | `dotnet build src/Tsuzuki.App -c Release` |

<details>
<summary>Tests and signing</summary>

Android tests: `./gradlew :designsystem:testDebugUnitTest :data:testDebugUnitTest :domain:testDebugUnitTest :app:testDebugUnitTest` in `android/`.

Windows tests: `dotnet build tests/Tsuzuki.Core.Tests -c Release` in `windows/`, then run `tests/Tsuzuki.Core.Tests/bin/Release/net10.0/Tsuzuki.Core.Tests.exe` (`dotnet test` does not run the xUnit v3 suite on SDK 10).

Android release signing is read from a properties file passed with `-Ptsuzuki.signing=<path>` or `TSUZUKI_SIGNING`. Without it, release builds are unsigned.

</details>

## Credits

The Android app is built on [Komikku](https://github.com/komikku-app/komikku), which carries the work of [Mihon](https://github.com/mihonapp/mihon), [TachiyomiSY](https://github.com/jobobby04/TachiyomiSY) and [Tachiyomi](https://github.com/tachiyomiorg/tachiyomi). Parts of the MangaDex integration are adapted from [Neko](https://github.com/nekomangaorg/Neko). See [`NOTICE`](NOTICE).

Tsuzuki is not affiliated with MangaDex or with any extension source.

## License

Apache License 2.0. See [`LICENSE`](LICENSE) and [`NOTICE`](NOTICE).
