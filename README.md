# FeiPlay TV

FeiPlay 是 [Koreplay](https://github.com/ingriddaleusag-dotcom/Koreplay)
的 Android TV 二次开发版：保留 Kore 核心（core / player / pyramid /
quickjs），界面全部用 Android 原生 View / RecyclerView 重写，
不用 Compose、不用毛玻璃 / 阴影、不开 R8、不预置任何接口。

- 包名 `com.feiplay.tv.native`，可见名 FeiPlay
- arm64，Android 8.0（API 26）及以上
- 1280×720 设计稿等比缩放，大小电视同布局

## 下载

最新版 APK（v1.6.2）：

https://github.com/wentuo121/FeiPlay-TV/releases/latest/download/FeiPlay-TV-v1.6.2.apk

全部版本见 [Releases](https://github.com/wentuo121/FeiPlay-TV/releases)。

## 功能

- 首页、直播、短剧、搜索、收藏、历史、推荐
- 详情页：小窗播放、线路 / 选集、合集、简介、剧评
- TMDB 详情（样式一 / 样式二），需自填 Token
- 直播：分组频道、节目单、回看、备线自动切换
- 弹幕（含 WebSocket 实时弹幕）、音轨、字幕、倍速
- 设置 15 项：接口、直播、播放、弹幕外观、主题、备份等

## 使用

FeiPlay 不内置任何媒体源。安装后在「设置 → 接口配置」填写
你自己的接口地址，直播在「设置 → 直播配置」添加订阅。

## 已知未接通

- Node 类接口（`index.js.md5`）
- 网页嗅探解析（type0）
- 下载、IJK 内核
- Trakt 双向同步

设置中未生效的项目已在界面内标注，不做假开关。

## 源码与构建

FeiPlay TV 源码在
[`feiplay-tv`](https://github.com/wentuo121/FeiPlay-TV/tree/feiplay-tv)
分支。构建需要 JDK 21、Android SDK 与 Python 3.10；
签名钥匙与密码不入库，由环境变量传入：

```bash
export FEIPLAY_KEYSTORE=/path/to/your.keystore
export FEIPLAY_STORE_PASSWORD=...
export FEIPLAY_KEY_PASSWORD=...
./gradlew :app:assembleMedia3UniversalDebug
```

## 协议

Copyright (C) 2026 wentuo121

GNU Affero General Public License v3.0，全文见 [LICENSE](LICENSE)，
版权与第三方来源见 [NOTICE](NOTICE)。
上游项目：[Koreplay](https://github.com/ingriddaleusag-dotcom/Koreplay)。
