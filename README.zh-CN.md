# 舞动TV · DanceTV

[English](README.md) · [简体中文](README.zh-CN.md) · [繁體中文](docs/zh-Hant.md) · [日本語](docs/ja.md) · [한국어](docs/ko.md) · [Español](docs/es.md)

电视、手机和平板上的开源体感舞蹈游戏。和朋友一起握着手机跟跳，或独自站到镜头前，空手挑战一首歌。

[完整使用指南](docs/README.md) · [服务端部署](server/) · [多语言皮肤](skin/) · [IPK 转 DTV 工具](Converter/) · [全部版本](https://github.com/isddcn/DanceTV/releases/latest)

▶ [在 YouTube 观看英文宣传片 · 1 分钟](https://youtu.be/pPTEuQqd_JU)

![DanceTV](docs/media/dancetv.jpg)

## 选择安装包

| 设备 | 下载 APK | 歌曲格式 |
|---|---|---|
| Android TV / TV Box · Android 6+ | [DanceTV TV 1.0015](https://github.com/isddcn/DanceTV/releases/download/v1.0015/DanceTV-TV-GitHub-1.0015.apk) | .dtv |
| 手机 / 平板 · Android 8+ | [DanceTV Mobile 1.0034](https://github.com/isddcn/DanceTV/releases/download/v1.0015/DanceTV-Mobile-GitHub-1.0034.apk) | .dtv · .ipk · .jdtv |

老设备请在发布页选择经典版或兼容手机体感版。安装包不含歌曲。

## 第一次跟跳

1. 将有权使用的歌曲包放入 `songs/`，在「文件设置」中选择它的上级目录。可以使用本地、USB、SMB 或 WebDAV。
2. 在平板上直接玩，或用手机模式的「其他」连接同一局域网内的主机。手机自己投屏时选择「本机」。
3. 右手握手机或使用蓝牙体感手柄。带摄像头图标的歌曲还支持单人摄像头体感。选定舞者，按开始，跟着右下角提示跳。

本地游玩无需部署后台。排行榜、在线对战和畅快连需要自行配置服务。

[查看完整中文指南和 76 个常见问题](docs/README.md) · [英文指南](docs/en.md)

## 源码

使用 JDK 17、Android SDK 35 和 Gradle 8.9。在项目根目录执行以下任一命令。

```sh
gradle -p TV assembleDebug
gradle -p Mobile assembleDebug
```
