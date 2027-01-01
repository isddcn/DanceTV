# 舞动TV · DanceTV — 使用指南

[简体中文](README.md) · [繁體中文](docs/zh-Hant.md) · [English](docs/en.md) · [日本語](docs/ja.md) · [한국어](docs/ko.md) · [Español](docs/es.md)

[完整中文指南 · 19 章 / 76 个问答](docs/README.md)

[APK · TV 1.0015 / DanceTV Mobile 1.0034 / Classic 0.1007.2 / Controller Compat 0.1003.32](https://github.com/isddcn/DanceTV/releases/latest)

1. 在电视上安装 TV 版，手机或平板安装移动版。将自己的歌曲放入 songs，将主题解压到同级 skin。在文件设置中选择包含这两个目录的根目录，支持本地、SMB 和 WebDAV。

2. 所有歌曲都能用右手握手机或蓝牙体感手柄跟跳。带摄像头标志的曲目还支持单人摄像头体感。

3. 公开版没有预设服务器。使用排行榜和联机功能前请在联网设置中填写自建服务地址。下载 docs/index.html 后用浏览器打开完整中文指南。

[中文 HTML](docs/index.html) · [Skin × 6](skin/) · [API / Admin](server/)

Android · JDK 17 · SDK 35 · Gradle 8.9

    gradle -p TV assembleDebug
    gradle -p Mobile assembleDebug
