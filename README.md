# DanceTV

[English](README.md) · [简体中文](README.zh-CN.md) · [繁體中文](docs/zh-Hant.md) · [日本語](docs/ja.md) · [한국어](docs/ko.md) · [Español](docs/es.md)

An open-source dance game for Android TVs, phones and tablets. Play with up to six motion controllers, or step in front of the camera for a hands-free solo session.

[Player guide](docs/en.md) · [Host a server](server/) · [Language packs](skin/) · [IPK → DTV converter](Converter/) · [All releases](https://github.com/isddcn/DanceTV/releases/latest)

▶ [Watch the official trailer on YouTube · 1 min](https://youtu.be/pPTEuQqd_JU)

![DanceTV](docs/media/dancetv.jpg)

## Choose your APK

| Device | Download | Song formats |
|---|---|---|
| Android TV / TV Box · Android 6+ | [DanceTV TV 1.0015](https://github.com/isddcn/DanceTV/releases/download/v1.0015/DanceTV-TV-GitHub-1.0015.apk) | .dtv |
| Phone / Tablet · Android 8+ | [DanceTV Mobile 1.0034](https://github.com/isddcn/DanceTV/releases/download/v1.0015/DanceTV-Mobile-GitHub-1.0034.apk) | .dtv · .ipk · .jdtv |

For older devices, see Classic and Controller Compat under [Releases](https://github.com/isddcn/DanceTV/releases/latest). **Songs are not included.**

## Play your first song

1. **Add your music library.** Put compatible song packages you have permission to use in `songs/`. Select its parent folder in file settings. Local storage, USB, SMB and WebDAV are supported.
2. **Choose a screen.** Play on a tablet, connect Mobile to a host on your home network, or cast from your phone to a separate display.
3. **Pick a dancer.** Hold your phone in your right hand or use a Bluetooth motion controller. Songs with a camera icon also support solo camera play. Press Start and follow the move cues at the bottom right.

Local play works without a server. To enable leaderboards, online battles or the QR web controller, [configure your own services](server/).

[Read the complete guide and 76 FAQs](docs/en.md) · [中文使用指南](docs/README.md)

## Build from source

Use JDK 17, Android SDK 35 and Gradle 8.9. Run either command at the repository root.

```sh
gradle -p TV assembleDebug
gradle -p Mobile assembleDebug
```
