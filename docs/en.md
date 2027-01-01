# 舞动TV · DanceTV — Quick start

[简体中文](../README.md) · [繁體中文](../docs/zh-Hant.md) · [English](../docs/en.md) · [日本語](../docs/ja.md) · [한국어](../docs/ko.md) · [Español](../docs/es.md)

[完整中文指南 · 19 章 / 76 个问答](../docs/README.md)

[APK · TV 1.0015 / DanceTV Mobile 1.0034 / Classic 0.1007.2 / Controller Compat 0.1003.32](https://github.com/isddcn/DanceTV/releases/latest)

1. Install TV on Android TV or DanceTV Mobile on your phone or tablet. Put your own songs in songs and unpack themes into the adjacent skin folder. Select their parent folder in library settings using local storage, SMB or WebDAV.

2. Hold your phone in your right hand or use a Bluetooth motion controller for any song. Camera icons indicate solo camera play.

3. Online features require your own server. Enter its address in network settings.

[中文 HTML](../docs/index.html) · [Skin × 6](../skin/) · [API / Admin](../server/)

Android · JDK 17 · SDK 35 · Gradle 8.9

    gradle -p TV assembleDebug
    gradle -p Mobile assembleDebug
