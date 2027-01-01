# 舞动TV · DanceTV — 使い方

[简体中文](../README.md) · [繁體中文](../docs/zh-Hant.md) · [English](../docs/en.md) · [日本語](../docs/ja.md) · [한국어](../docs/ko.md) · [Español](../docs/es.md)

[完整中文指南 · 19 章 / 76 个问答](../docs/README.md)

[APK · TV 1.0015 / DanceTV Mobile 1.0034 / Classic 0.1007.2 / Controller Compat 0.1003.32](https://github.com/isddcn/DanceTV/releases/latest)

1. テレビにはTV版、スマホやタブレットにはモバイル版を入れます。曲を songs に、テーマを隣の skin に展開し、設定で親フォルダーを選びます。端末内、SMB、WebDAV に対応します。

2. 全曲で右手に持ったスマホかBluetoothモーションコントローラーが使えます。カメラマークの曲は一人用カメラプレイにも対応します。

3. ランキングには設定で自前のサーバーのアドレスを入力してください。

[中文 HTML](../docs/index.html) · [Skin × 6](../skin/) · [API / Admin](../server/)

Android · JDK 17 · SDK 35 · Gradle 8.9

    gradle -p TV assembleDebug
    gradle -p Mobile assembleDebug
