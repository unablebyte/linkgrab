# 抓链接 LinkGrab

自用安卓链接资源抓取 APP：粘贴或分享链接，先解析出链接里可下载的内容，勾选后再下载到 Download/抓链接。

## 第二版（2.0）

- 先解析后下载：解析结果页展示封面预览、标题、平台、作者、时长，视频各清晰度、音频 MP3、封面图、图集图片分别列出并显示大小估算，勾选哪项下哪项，默认勾最高画质
- 历史记录：已下载文件列表，点开在 APP 内直接播放视频/音频（Media3 ExoPlayer）、查看图片；支持删除、分享、重命名
- 瘦身：开启代码压缩与资源收缩，包体 62MB 降到约 54MB；剩余大头是 FFmpeg（约 34MB）与 Python 运行时（约 14MB），是 yt-dlp 引擎必需

- 引擎：内嵌 yt-dlp（youtubedl-android 库，GPL-3.0）+ FFmpeg，支持 X、YouTube、TikTok、B站、抖音、小红书等 yt-dlp 覆盖的站点
- 界面：Kotlin + Jetpack Compose，交互思路参考本地解析类工具（资源分类列出、预览后保存、历史管理）
- 权限：仅联网、网络状态、通知；无统计埋点

构建：JDK 17 + Android SDK 35，`gradle assembleRelease`（arm64-v8a，debug 签名可直接安装）。

注意：各平台解析成功率取决于 yt-dlp 提取器与网络环境；抖音/小红书/B站自写无水印解析器为后续计划，目前走 yt-dlp。

---

# LinkGrab

Personal Android link media grabber: paste or share a link, parse what is downloadable inside it, pick items, then download to Download/抓链接.

## Version 2.0

- Parse before download: result page shows cover preview, title, platform, uploader and duration; video resolutions, audio MP3, cover image and gallery images are listed separately with size estimates and checkboxes
- History: downloaded files open in-app (Media3 ExoPlayer for video/audio, built-in image viewer); delete, share and rename supported
- Slimming: code minification and resource shrinking cut the APK from 62 MB to about 54 MB; the rest is FFmpeg (about 34 MB) plus the Python runtime (about 14 MB) required by yt-dlp

- Engine: embedded yt-dlp (youtubedl-android, GPL-3.0) + FFmpeg; covers X, YouTube, TikTok, Bilibili, Douyin, Xiaohongshu and other yt-dlp sites
- UI: Kotlin + Jetpack Compose
- Permissions: internet, network state, notifications only; no analytics

Build: JDK 17 + Android SDK 35, `gradle assembleRelease` (arm64-v8a, debug-signed for direct install).
