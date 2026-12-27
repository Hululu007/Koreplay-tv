# FeiPlay TV 原生版

FeiPlay 是 Koreplay 的 Android TV 二次开发版：保留 Kore 核心
（core/player/pyramid/quickjs），界面全部用 Android 原生
View/RecyclerView 重写，不用 Compose、不用毛玻璃/阴影、不开 R8、
不预置任何接口。

- 包名 `com.feiplay.tv.native`，可见名 FeiPlay，arm64，minSdk 26。
- 功能：首页、直播、短剧、搜索、收藏、历史、推荐、TMDB 详情
  （样式一/样式二）、设置 15 项、弹幕/音轨/字幕/倍速。
- 尺寸自适应：1280×720 设计稿等比缩放，大小电视同布局。
- 未接通：猫源 Node、网页嗅探解析（type0）、下载、IJK 内核、
  Trakt 双向同步。设置中未生效项已标注。

## 下载

最新版 APK（v1.6.2）：

https://github.com/wentuo121/Koreplay/releases/latest/download/FeiPlay-TV-v1.6.2.apk

全部版本见 [Releases](https://github.com/wentuo121/Koreplay/releases)。

## 构建

需要 JDK 21、Android SDK 与 Python 3.10。签名钥匙与密码不入库，
由环境变量传入：

```bash
export FEIPLAY_KEYSTORE=/path/to/your.keystore
export FEIPLAY_STORE_PASSWORD=...
export FEIPLAY_KEY_PASSWORD=...
./gradlew :app:assembleMedia3UniversalDebug
```

`build-native.sh` 为维护者本地构建脚本，路径均可由环境变量覆盖。

## 协议

GNU Affero General Public License v3.0，全文见 [LICENSE](LICENSE)，
版权与第三方来源见 [NOTICE](NOTICE)。上游项目：
[Koreplay](https://github.com/ingriddaleusag-dotcom/Koreplay)。
