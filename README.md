# 抓链接 LinkGrab

自用安卓链接资源抓取 APP：粘贴或分享链接，自动识别平台，下载视频/音频到 Download/抓链接。

- 引擎：内嵌 yt-dlp（youtubedl-android 库，GPL-3.0）+ FFmpeg，支持 X、YouTube、TikTok、B站、抖音、小红书等 yt-dlp 覆盖的站点
- 界面：Kotlin + Jetpack Compose
- 功能：分享导入、粘贴识别、最高画质/720p/只要音频 MP3、下载进度、已下载列表
- 权限：仅联网、网络状态、通知；无统计埋点

构建：JDK 17 + Android SDK 35，`gradle assembleDebug`（arm64-v8a）。

注意：各平台解析成功率取决于 yt-dlp 提取器与网络环境；抖音/小红书/B站自写无水印解析器为后续版本计划，第一版走 yt-dlp。

---

# LinkGrab

Personal Android link media grabber: paste or share a link, it detects the platform and downloads video/audio to Download/抓链接.

- Engine: embedded yt-dlp (youtubedl-android, GPL-3.0) + FFmpeg; covers X, YouTube, TikTok, Bilibili, Douyin, Xiaohongshu and other yt-dlp sites
- UI: Kotlin + Jetpack Compose
- Features: share intent, paste detection, best/720p/audio-only MP3, progress, download list
- Permissions: internet, network state, notifications only; no analytics

Build: JDK 17 + Android SDK 35, `gradle assembleDebug` (arm64-v8a).
