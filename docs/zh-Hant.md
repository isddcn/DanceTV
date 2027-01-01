# 舞动TV · DanceTV — 使用指南

[简体中文](../README.md) · [繁體中文](../docs/zh-Hant.md) · [English](../docs/en.md) · [日本語](../docs/ja.md) · [한국어](../docs/ko.md) · [Español](../docs/es.md)

[完整中文指南 · 19 章 / 76 个问答](../docs/README.md)

[APK · TV 1.0015 / DanceTV Mobile 1.0034 / Classic 0.1007.2 / Controller Compat 0.1003.32](https://github.com/isddcn/DanceTV/releases/latest)

1. 電視安裝 TV 版，手機或平板安裝行動版。將歌曲放入 songs，主題解壓到同層的 skin。在檔案設定選取上層目錄，支援本機、SMB 和 WebDAV。

2. 所有歌曲都可用右手握手機或藍牙體感手把遊玩。有攝影機圖示的歌曲也支援單人鏡頭體感。

3. 排行榜與連線功能需在設定中填入自架伺服器位址。

[中文 HTML](../docs/index.html) · [Skin × 6](../skin/) · [API / Admin](../server/)

Android · JDK 17 · SDK 35 · Gradle 8.9

    gradle -p TV assembleDebug
    gradle -p Mobile assembleDebug
