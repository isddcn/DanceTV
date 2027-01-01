# 舞动TV · DanceTV — 시작하기

[简体中文](../README.md) · [繁體中文](../docs/zh-Hant.md) · [English](../docs/en.md) · [日本語](../docs/ja.md) · [한국어](../docs/ko.md) · [Español](../docs/es.md)

[完整中文指南 · 19 章 / 76 个问答](../docs/README.md)

[APK · TV 1.0015 / DanceTV Mobile 1.0034 / Classic 0.1007.2 / Controller Compat 0.1003.32](https://github.com/isddcn/DanceTV/releases/latest)

1. TV에는 TV판을, 휴대폰이나 태블릿에는 모바일 버전을 설치하세요. 곡은 songs에, 테마는 같은 위치의 skin에 넣고 설정에서 상위 폴더를 선택하세요. 로컬 저장소, SMB, WebDAV를 지원합니다.

2. 모든 곡에서 오른손에 든 휴대폰 또는 블루투스 모션 컨트롤러를 사용할 수 있습니다. 카메라 표시가 있는 곡은 1인 카메라 플레이도 지원합니다.

3. 순위표를 사용하려면 네트워크 설정에 직접 운영하는 서버 주소를 입력하세요.

[中文 HTML](../docs/index.html) · [Skin × 6](../skin/) · [API / Admin](../server/)

Android · JDK 17 · SDK 35 · Gradle 8.9

    gradle -p TV assembleDebug
    gradle -p Mobile assembleDebug
