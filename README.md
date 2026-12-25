# 抓链接 LinkGrab

自用安卓链接资源抓取 APP：粘贴或分享链接，先解析出链接里可下载的内容，勾选后再下载到 Download/抓链接。

## 1.0.6

- UI 优化：修顶部留白过高（状态栏内边距重复计算），三页标题贴近状态栏下方；标题字号、卡片圆角、间距节奏统一，说明文字行高放宽
- 链接提取页空状态加支持平台标签（已登录的平台绿色标注）和用法提示，不再大片空白；下载管理空状态改卡片说明
- 底部导航选中态配色与 APP 主色统一；设置页关于里的版本号更正

## 1.0.5

- 版本号收敛为 1.0.x 小步进（此前误用 2.0 到 5.0 大跳，已更正对应关系）；以后小修加末位，功能大改才加中间位
- 新增应用图标：石板蓝渐变底、白色链环加下载箭头徽章的自适应图标，桌面与应用列表正常显示
- 任务卡不留痕：下载完成或取消后任务卡自动消失，不再留「完成」记录占地方；失败的卡保留，显示原因，可重试或手动移除
- 下载提速：yt-dlp 加分片并发（默认 8）、1M 缓冲、10M 分块请求、断点续传和失败重试；单文件直链（如 X 的 mp4/m4a）改走 APP 内多连接分段下载，不支持分段或直链过期自动回退 yt-dlp
- 设置页新增下载并发选项：4 / 8 / 16 线程，默认 8
- 底部导航换成 Material 图标；修任务标题重复（如「音频 音频」）

## 1.0.4

- 状态不丢：解析结果、输入链接、勾选、下载任务提到顶层常驻，切换页面回来原样；清空只清输入和解析结果，不动下载记录
- 下载进度：每个任务实时进度条加百分比、速度、剩余时间，可取消，多任务各自显示
- 完成提示：下载完成或失败弹提示加系统通知，点通知进下载管理
- 平台登录提取：设置页可登录抖音、B站、小红书、X、YouTube、快手、微博、Instagram、TikTok，在平台官方页面扫码或输账号，cookie 只存本机并传给本机 yt-dlp，可一键退出清除；解析失败疑似需登录时给出引导按钮
- 解析中加载状态、错误信息说人话

## 1.0.3

- 界面重做：标题加副标题、链接输入卡片、已识别链接卡、解析成功状态条、作品概览卡、资源分组卡片加推荐标记、底部导航（链接提取 / 下载管理 / 设置）；修复标题栏与状态栏重叠
- 预览：视频可点预览播放、音频可试听（平台临时流，带过期提示）
- 音频补回：音频单独成组，输出 M4A；修复 X 等平台纯音频轨被误判导致音频组丢失的问题
- 清除按钮：一键清链接和解析结果
- 封面兜底：源封面为纯色图或加载失败时显示占位，不再一块黑
- 大小估算：无 filesize 时用码率乘时长估算，不再显示大小未知

## 1.0.2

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

## Version 1.0.6

- UI polish: fixed excessive top whitespace (status-bar inset was counted twice) on all three tabs; unified title sizes, card corner radius and spacing rhythm, roomier line height for explanatory text
- Extract tab empty state now shows supported-platform chips (signed-in platforms marked green) and a usage hint instead of blank space; Downloads empty state is a proper card
- Bottom navigation selection colors match the app palette; fixed the version shown in Settings About

## Version 1.0.5

- Version numbers corrected to small 1.0.x steps (the earlier 2.0 to 5.0 jumps were a mistake; entries remapped accordingly); from now on small fixes bump the last digit, only major feature changes bump the middle one
- New app icon: adaptive icon with a white chain link and download-arrow badge on a slate-blue gradient
- No leftover task cards: a card disappears automatically when its download finishes or is cancelled; failed cards stay with the reason shown and can be retried or removed manually
- Faster downloads: yt-dlp now runs with concurrent fragments (8 by default), 1M buffer, 10M HTTP chunks, resume and retries; single-file direct links (such as X mp4/m4a) use in-app multi-connection ranged download, falling back to yt-dlp when ranges are unsupported or the link has expired
- New download concurrency setting: 4 / 8 / 16 threads, default 8
- Bottom navigation uses Material icons; fixed duplicated task titles

## Version 1.0.4

- State survives tab switches: parse result, input link, selections and download tasks live at the top level; Clear only clears the input and parse result, never download history
- Download progress: per-task progress bar with percent, speed and ETA, cancellable, multiple tasks shown separately
- Completion alerts: in-app message plus system notification on success or failure; tapping the notification opens Downloads
- Platform login extraction: sign in to Douyin, Bilibili, Xiaohongshu, X, YouTube, Kuaishou, Weibo, Instagram or TikTok on the platform's official page from Settings; cookies stay on-device and are passed only to the local yt-dlp, one-tap sign-out clears them; parse failures that look login-related offer a sign-in shortcut
- Loading state while parsing, plain-language error messages

## Version 1.0.3

- UI rework: title with subtitle, link input card, recognized-link card, parse-success banner, work overview card, grouped resource cards with recommendation badges, bottom navigation (Extract / Downloads / Settings); fixed title overlapping the status bar
- Preview: tap to preview video or audition audio via the platform's temporary stream, with an expiry note
- Audio restored: audio is its own group, exported as M4A; fixed audio-only tracks on X and similar sites being misclassified and dropped
- Clear button: one tap clears the link and parse result
- Cover fallback: placeholder instead of a black box when the source cover is a solid-color image or fails to load
- Size estimates: bitrate times duration when no filesize is provided

## Version 1.0.2

- Parse before download: result page shows cover preview, title, platform, uploader and duration; video resolutions, audio MP3, cover image and gallery images are listed separately with size estimates and checkboxes
- History: downloaded files open in-app (Media3 ExoPlayer for video/audio, built-in image viewer); delete, share and rename supported
- Slimming: code minification and resource shrinking cut the APK from 62 MB to about 54 MB; the rest is FFmpeg (about 34 MB) plus the Python runtime (about 14 MB) required by yt-dlp

- Engine: embedded yt-dlp (youtubedl-android, GPL-3.0) + FFmpeg; covers X, YouTube, TikTok, Bilibili, Douyin, Xiaohongshu and other yt-dlp sites
- UI: Kotlin + Jetpack Compose
- Permissions: internet, network state, notifications only; no analytics

Build: JDK 17 + Android SDK 35, `gradle assembleRelease` (arm64-v8a, debug-signed for direct install).
