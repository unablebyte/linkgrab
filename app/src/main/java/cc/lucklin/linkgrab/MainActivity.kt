package cc.lucklin.linkgrab

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// 设计方向：排版可读。深蓝标题、石板蓝主色、浅灰紫底、白色圆角卡片、绿色成功条。
private val Ink = Color(0xFF182B46)
private val Primary = Color(0xFF46598C)
private val Bg = Color(0xFFF4F5FA)
private val CardBg = Color.White
private val Muted = Color(0xFF6B7280)
private val SuccessBg = Color(0xFFDFF2E2)
private val SuccessInk = Color(0xFF1E5B2E)
private val ChipBg = Color(0xFFE3E8F7)
private val InfoBg = Color(0xFFE7EAF6)

private val AppColors = lightColorScheme(
    primary = Primary,
    onPrimary = Color.White,
    background = Bg,
    surface = CardBg,
    onSurface = Ink,
    onSurfaceVariant = Muted,
    surfaceVariant = Color(0xFFE9EBF3),
    outline = Color(0xFFD5D9E6)
)

class MainActivity : ComponentActivity() {
    private var sharedText by mutableStateOf("")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sharedText = extractUrl(intent?.getStringExtra(Intent.EXTRA_TEXT) ?: "")
        setContent { App(sharedText) }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        sharedText = extractUrl(intent.getStringExtra(Intent.EXTRA_TEXT) ?: "")
    }
}

fun extractUrl(text: String): String {
    val m = Regex("""https?://[^\s，。；、）)】"']+""").find(text)
    return m?.value?.trimEnd('.', ',') ?: text.trim()
}

fun platformOf(url: String): String = when {
    "douyin.com" in url -> "抖音"
    "xiaohongshu.com" in url || "xhslink.com" in url -> "小红书"
    "bilibili.com" in url || "b23.tv" in url -> "B站"
    "x.com" in url || "twitter.com" in url -> "X / Twitter"
    "youtube.com" in url || "youtu.be" in url -> "YouTube"
    "tiktok.com" in url -> "TikTok"
    "instagram.com" in url -> "Instagram"
    "kuaishou.com" in url -> "快手"
    "weibo.com" in url -> "微博"
    url.isBlank() -> ""
    else -> "其他站点"
}

fun domainOf(url: String): String =
    runCatching { URL(url).host.removePrefix("www.") }.getOrDefault("")

fun fmtSize(bytes: Long?): String {
    if (bytes == null || bytes <= 0) return "大小未知"
    val mb = bytes / 1048576.0
    return if (mb >= 1024) String.format(Locale.US, "%.2f GB", mb / 1024)
    else if (mb >= 1) String.format(Locale.US, "%.1f MB", mb)
    else "${bytes / 1024} KB"
}

fun fmtDur(sec: Long): String {
    if (sec <= 0) return ""
    val h = sec / 3600; val m = (sec % 3600) / 60; val s = sec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

enum class Kind(val label: String) { VIDEO("视频"), AUDIO("音频"), COVER("封面图"), IMAGE("图片") }

data class ResItem(
    val id: String,
    val kind: Kind,
    val title: String,
    val detail: String,
    val sizeBytes: Long?,
    val formatSelector: String? = null,
    val directUrl: String? = null,
    val audioExtract: Boolean = false,
    val fileTag: String = id,
    val previewUrl: String? = null,
    val previewHeaders: Map<String, String> = emptyMap(),
    val recommended: Boolean = false
)

data class Parsed(
    val url: String,
    val title: String,
    val platform: String,
    val durationSec: Long,
    val uploader: String,
    val coverUrl: String?,
    val items: List<ResItem>
)

private fun codecOf(f: JSONObject, key: String): String? {
    val v = f.optString(key, "").trim()
    return if (v.isBlank() || v == "none" || v == "null") null else v
}

private fun headersOf(f: JSONObject): Map<String, String> {
    val h = f.optJSONObject("http_headers") ?: return emptyMap()
    val out = mutableMapOf<String, String>()
    h.keys().forEach { k -> out[k] = h.optString(k) }
    return out
}

private fun sizeOf(f: JSONObject, durationSec: Long): Long? {
    val fs = f.optLong("filesize", 0)
    if (fs > 0) return fs
    val approx = f.optLong("filesize_approx", 0)
    if (approx > 0) return approx
    val tbr = f.optDouble("tbr", 0.0) // kbps
    if (tbr > 0 && durationSec > 0) return (tbr * 1000 / 8 * durationSec).toLong()
    return null
}

fun parseJson(url: String, jsonText: String): Parsed {
    val root = JSONObject(jsonText)
    val title = root.optString("title").ifBlank { "未命名" }
    val duration = root.optLong("duration", 0)
    val uploader = root.optString("uploader").ifBlank { root.optString("channel") }
    val items = mutableListOf<ResItem>()

    var cover: String? = root.optString("thumbnail").ifBlank { null }
    val thumbs = root.optJSONArray("thumbnails")
    var bestW = 0
    if (thumbs != null) for (i in 0 until thumbs.length()) {
        val t = thumbs.optJSONObject(i) ?: continue
        val w = t.optInt("width", 0)
        val u = t.optString("url")
        if (u.isNotBlank() && w >= bestW) { bestW = w; cover = u }
    }

    val formats = root.optJSONArray("formats")
    val videoByHeight = linkedMapOf<Int, JSONObject>()
    var bestAudio: JSONObject? = null
    var bestAudioBr = -1.0
    if (formats != null) for (i in 0 until formats.length()) {
        val f = formats.optJSONObject(i) ?: continue
        val vcodec = codecOf(f, "vcodec")
        val acodec = codecOf(f, "acodec")
        val height = f.optInt("height", 0)
        val fid = f.optString("format_id")
        val isAudioOnly = fid.contains("audio", ignoreCase = true) ||
            (vcodec == null && height == 0 && (acodec != null || f.optDouble("abr", 0.0) > 0))
        when {
            isAudioOnly -> {
                val br = f.optDouble("abr", f.optDouble("tbr", 0.0))
                if (br > bestAudioBr) { bestAudioBr = br; bestAudio = f }
            }
            height > 0 -> {
                val cur = videoByHeight[height]
                fun score(x: JSONObject): Int {
                    var s = 0
                    if (x.optString("ext") == "mp4") s += 4
                    if (x.optLong("filesize_approx", 0) > 0 || x.optLong("filesize", 0) > 0) s += 4
                    if (codecOf(x, "acodec") != null) s += 2
                    if (!x.optString("format_id").startsWith("hls")) s += 2
                    s += (x.optDouble("tbr", 0.0) / 1000).toInt().coerceAtMost(3)
                    return s
                }
                if (cur == null || score(f) > score(cur)) videoByHeight[height] = f
            }
        }
    }

    val audioSize = bestAudio?.let { sizeOf(it, duration) }
    val heights = videoByHeight.entries.sortedByDescending { it.key }
    heights.forEachIndexed { idx, (height, f) ->
        val fid = f.optString("format_id")
        // X 的 http 格式 acodec 为空但实际音视频合并；hls 视频轨才需要合并音频
        val needsMerge = codecOf(f, "acodec") == null && fid.startsWith("hls")
        var size = sizeOf(f, duration)
        if (needsMerge && size != null && audioSize != null) size += audioSize
        val fps = f.optInt("fps", 0)
        items += ResItem(
            id = "v$height", kind = Kind.VIDEO,
            title = "${height}p" + if (fps > 30) " ${fps}fps" else "",
            detail = "${f.optString("ext").uppercase()} · 视频+音频" +
                (codecOf(f, "vcodec")?.let { " · ${it.substringBefore('.')}" } ?: ""),
            sizeBytes = size,
            formatSelector = if (needsMerge) "$fid+ba/b" else fid,
            fileTag = "${height}p",
            previewUrl = f.optString("url").ifBlank { null },
            previewHeaders = headersOf(f),
            recommended = idx == 0
        )
    }

    // 音频组：有纯音频轨用它，没有就从最佳视频里提取，永远给一项
    if (bestAudio != null) {
        val fid = bestAudio.optString("format_id")
        items += ResItem(
            id = "audio", kind = Kind.AUDIO,
            title = "公开音频 · 最佳音轨 · 输出 M4A",
            detail = "M4A" + if (bestAudioBr > 0) " · 约 ${bestAudioBr.toInt()}kbps" else "",
            sizeBytes = audioSize,
            formatSelector = fid, audioExtract = true, fileTag = "audio",
            previewUrl = bestAudio.optString("url").ifBlank { null },
            previewHeaders = headersOf(bestAudio),
            recommended = true
        )
    } else if (heights.isNotEmpty()) {
        val best = heights.first().value
        items += ResItem(
            id = "audio", kind = Kind.AUDIO,
            title = "公开音频 · 从视频提取 · 输出 M4A",
            detail = "M4A · 提取最佳音轨",
            sizeBytes = null,
            formatSelector = "ba/b", audioExtract = true, fileTag = "audio",
            previewUrl = best.optString("url").ifBlank { null },
            previewHeaders = headersOf(best),
            recommended = true
        )
    }

    if (!cover.isNullOrBlank()) {
        items += ResItem(
            "cover", Kind.COVER, "封面图",
            if (bestW > 0) "宽 ${bestW}px" else "原图",
            null, directUrl = cover, fileTag = "cover", previewUrl = cover
        )
    }

    val entries = root.optJSONArray("entries")
    if (entries != null && videoByHeight.isEmpty()) {
        for (i in 0 until entries.length()) {
            val e = entries.optJSONObject(i) ?: continue
            val img = e.optString("url").takeIf {
                it.isNotBlank() && Regex("""\.(jpg|jpeg|png|webp)""").containsMatchIn(it.lowercase())
            } ?: e.optString("thumbnail").ifBlank { null }
            if (img != null) {
                items += ResItem(
                    "img$i", Kind.IMAGE, "图片 ${i + 1}",
                    e.optString("title").ifBlank { "原图" }, null,
                    directUrl = img, fileTag = "img${i + 1}", previewUrl = img
                )
            }
        }
    }
    if (items.none { it.kind == Kind.VIDEO || it.kind == Kind.IMAGE }) {
        items += ResItem(
            "best", Kind.VIDEO, "最佳画质", "自动选择", null,
            formatSelector = "bv*+ba/b", fileTag = "best", recommended = true
        )
    }
    return Parsed(url, title, platformOf(url), duration, uploader, cover, items)
}

fun downloadDir(): File = File(
    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "抓链接"
).apply { mkdirs() }

fun listDownloads(): List<File> =
    downloadDir().listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: emptyList()

fun sanitize(name: String): String =
    name.replace(Regex("""[\\/:*?"<>|]"""), "_").trim().take(60).ifBlank { "未命名" }

fun downloadDirect(url: String, out: File) {
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126 Mobile Safari/537.36")
    conn.connectTimeout = 20000; conn.readTimeout = 60000
    conn.inputStream.use { input -> out.outputStream().use { input.copyTo(it) } }
}

suspend fun loadBitmap(url: String): Bitmap? = withContext(Dispatchers.IO) {
    runCatching {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126 Mobile Safari/537.36")
        conn.setRequestProperty("Referer", "https://x.com/")
        conn.connectTimeout = 15000; conn.readTimeout = 30000
        conn.instanceFollowRedirects = true
        conn.inputStream.use { BitmapFactory.decodeStream(it) }
    }.getOrNull()
}

/** 源封面本身近乎纯黑时返回 true，界面改用占位图而不是一块黑。 */
fun isNearBlack(bmp: Bitmap): Boolean {
    val stepX = (bmp.width / 16).coerceAtLeast(1)
    val stepY = (bmp.height / 16).coerceAtLeast(1)
    var sum = 0L; var n = 0
    var y = 0
    while (y < bmp.height) {
        var x = 0
        while (x < bmp.width) {
            val p = bmp.getPixel(x, y)
            sum += ((p shr 16 and 0xFF) + (p shr 8 and 0xFF) + (p and 0xFF)) / 3
            n++; x += stepX
        }
        y += stepY
    }
    return n > 0 && sum / n < 10
}

@Composable
fun App(initialUrl: String) {
    MaterialTheme(colorScheme = AppColors) {
        val scope = rememberCoroutineScope()
        val context = LocalContext.current
        var tab by remember { mutableIntStateOf(0) }
        var engineReady by remember { mutableStateOf(false) }
        var engineError by remember { mutableStateOf("") }
        var viewing by remember { mutableStateOf<File?>(null) }

        LaunchedEffect(Unit) {
            withContext(Dispatchers.IO) {
                runCatching {
                    YoutubeDL.getInstance().init(context)
                    FFmpeg.getInstance().init(context)
                }.onSuccess { engineReady = true }
                    .onFailure { engineError = it.message ?: "未知错误" }
            }
        }

        Surface(Modifier.fillMaxSize(), color = Bg) {
            if (viewing != null) {
                ViewerScreen(viewing!!) { viewing = null }
            } else {
                Scaffold(
                    containerColor = Bg,
                    bottomBar = {
                        NavigationBar(containerColor = CardBg) {
                            NavigationBarItem(
                                selected = tab == 0, onClick = { tab = 0 },
                                icon = { Text("链", fontSize = 15.sp, fontWeight = FontWeight.Bold) },
                                label = { Text("链接提取") }
                            )
                            NavigationBarItem(
                                selected = tab == 1, onClick = { tab = 1 },
                                icon = { Text("下", fontSize = 15.sp, fontWeight = FontWeight.Bold) },
                                label = { Text("下载管理") }
                            )
                            NavigationBarItem(
                                selected = tab == 2, onClick = { tab = 2 },
                                icon = { Text("设", fontSize = 15.sp, fontWeight = FontWeight.Bold) },
                                label = { Text("设置") }
                            )
                        }
                    }
                ) { padding ->
                    Box(Modifier.fillMaxSize().padding(padding)) {
                        when (tab) {
                            0 -> ParseTab(initialUrl, engineReady, engineError, scope)
                            1 -> HistoryTab(onOpen = { viewing = it })
                            else -> SettingsTab(engineReady, engineError)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = CardBg),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
private fun RecommendChip() {
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(ChipBg)
            .padding(horizontal = 8.dp, vertical = 2.dp)
    ) { Text("推荐", fontSize = 11.sp, color = Primary, fontWeight = FontWeight.Medium) }
}

@Composable
fun ParseTab(initialUrl: String, engineReady: Boolean, engineError: String, scope: CoroutineScope) {
    val clipboard = LocalClipboardManager.current
    var url by remember { mutableStateOf(initialUrl) }
    LaunchedEffect(initialUrl) { if (initialUrl.isNotBlank()) url = initialUrl }
    var parsing by remember { mutableStateOf(false) }
    var parsed by remember { mutableStateOf<Parsed?>(null) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var status by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf(-1f) }
    var downloading by remember { mutableStateOf(false) }
    var coverBmp by remember { mutableStateOf<Bitmap?>(null) }
    var coverBlack by remember { mutableStateOf(false) }
    var previewItem by remember { mutableStateOf<ResItem?>(null) }
    var showFullLink by remember { mutableStateOf(false) }
    var showDetail by remember { mutableStateOf(false) }

    fun clearAll() {
        url = ""; parsed = null; selected = emptySet(); status = ""
        coverBmp = null; coverBlack = false; progress = -1f
        showFullLink = false; showDetail = false
    }

    fun parse() {
        val target = extractUrl(url)
        if (!target.startsWith("http")) { status = "没识别到链接，先粘贴一条"; return }
        parsing = true; parsed = null; coverBmp = null; coverBlack = false
        status = "正在解析链接内容…"
        scope.launch(Dispatchers.IO) {
            try {
                val req = YoutubeDLRequest(target)
                req.addOption("--dump-json")
                req.addOption("--no-playlist")
                req.addOption("--no-warnings")
                val resp = YoutubeDL.getInstance().execute(req, "parse", null)
                val p = parseJson(target, resp.out)
                withContext(Dispatchers.Main) {
                    parsed = p
                    val firstVideo = p.items.firstOrNull { it.kind == Kind.VIDEO }
                    selected = setOfNotNull(
                        firstVideo?.id ?: p.items.firstOrNull { it.kind == Kind.IMAGE }?.id
                    )
                    status = ""
                    parsing = false
                }
                p.coverUrl?.let { c ->
                    val bmp = loadBitmap(c)
                    withContext(Dispatchers.Main) {
                        if (bmp != null && !isNearBlack(bmp)) coverBmp = bmp else coverBlack = true
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    status = "解析失败：${(e.message ?: e.javaClass.simpleName).take(300)}"
                    parsing = false
                }
            }
        }
    }

    fun downloadItems(chosen: List<ResItem>) {
        val p = parsed ?: return
        if (chosen.isEmpty()) { status = "先勾选至少一项"; return }
        downloading = true
        scope.launch(Dispatchers.IO) {
            var ok = 0; var fail = 0
            for ((idx, item) in chosen.withIndex()) {
                try {
                    withContext(Dispatchers.Main) {
                        status = "下载中 ${idx + 1}/${chosen.size}：${item.kind.label} ${item.title}"
                        progress = 0f
                    }
                    if (item.directUrl != null) {
                        val ext = item.directUrl.substringBefore('?').substringAfterLast('.', "jpg")
                            .lowercase().takeIf { it in listOf("jpg", "jpeg", "png", "webp") } ?: "jpg"
                        val out = File(downloadDir(), "${sanitize(p.title)}-${item.fileTag}.$ext")
                        downloadDirect(item.directUrl, out)
                    } else {
                        val req = YoutubeDLRequest(p.url)
                        req.addOption("-f", item.formatSelector ?: "bv*+ba/b")
                        req.addOption("-o", File(downloadDir(), "%(title).50s-${item.fileTag}.%(ext)s").absolutePath)
                        req.addOption("--no-playlist")
                        if (item.audioExtract) {
                            req.addOption("-x"); req.addOption("--audio-format", "m4a")
                        } else {
                            req.addOption("--merge-output-format", "mp4")
                        }
                        YoutubeDL.getInstance().execute(req, "download") { pr, _, _ ->
                            scope.launch(Dispatchers.Main) { progress = (pr / 100f).coerceIn(0f, 1f) }
                        }
                    }
                    ok++
                } catch (e: Exception) {
                    fail++
                    withContext(Dispatchers.Main) {
                        status = "${item.title} 失败：${(e.message ?: "").take(150)}"
                    }
                }
            }
            withContext(Dispatchers.Main) {
                downloading = false; progress = -1f
                status = "完成：成功 $ok 项" + if (fail > 0) "，失败 $fail 项" else "，去下载管理里看"
            }
        }
    }

    val recognized = extractUrl(url).takeIf { it.startsWith("http") }

    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 标题区
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("公开媒体提取", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Ink)
                Text(
                    "粘贴公开分享链接，提取其中的视频、图片和音频",
                    fontSize = 13.sp, color = Muted
                )
            }
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(InfoBg)
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Text(
                    "本地解析，不经第三方服务器。仅处理无需登录、无 DRM 的公开内容。",
                    fontSize = 12.sp, color = Primary
                )
            }
            if (engineError.isNotBlank()) {
                Text("引擎初始化失败：$engineError", color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
            } else if (!engineReady) {
                Text("引擎初始化中…", fontSize = 13.sp, color = Muted)
            }

            // 输入卡片
            SectionCard {
                Text("分享链接", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                Text("可直接粘贴包含链接的整段分享文字", fontSize = 12.sp, color = Muted)
                OutlinedTextField(
                    value = url, onValueChange = { url = it },
                    placeholder = { Text("粘贴或输入分享文字") },
                    modifier = Modifier.fillMaxWidth(), minLines = 2,
                    shape = RoundedCornerShape(12.dp)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { parse() },
                        enabled = engineReady && !parsing && !downloading,
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) { Text(if (parsing) "解析中…" else "解析链接", fontSize = 15.sp) }
                    OutlinedButton(
                        onClick = { clipboard.getText()?.text?.let { url = extractUrl(it) } },
                        modifier = Modifier.height(48.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) { Text("粘贴") }
                    OutlinedButton(
                        onClick = { clearAll() },
                        enabled = url.isNotBlank() || parsed != null,
                        modifier = Modifier.height(48.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) { Text("清空") }
                }
            }

            if (parsing) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Primary)
            if (status.isNotBlank()) Text(status, fontSize = 13.sp, color = Ink)
            if (progress >= 0f) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), color = Primary)
            }

            // 已识别链接
            if (recognized != null && (parsed != null || parsing)) {
                SectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("已识别链接", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                            Text(
                                "${platformOf(recognized)} · ${domainOf(recognized)}",
                                fontSize = 12.sp, color = Muted
                            )
                        }
                        Text("✓", color = SuccessInk, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    }
                    Text(
                        if (showFullLink) recognized else recognized.take(52) + if (recognized.length > 52) "…" else "",
                        fontSize = 12.sp, color = Muted
                    )
                    Text(
                        if (showFullLink) "收起链接" else "查看完整链接",
                        fontSize = 13.sp, color = Primary,
                        modifier = Modifier.clickable { showFullLink = !showFullLink }
                    )
                }
            }

            parsed?.let { p ->
                val videoCount = p.items.count { it.kind == Kind.VIDEO }
                val audioCount = p.items.count { it.kind == Kind.AUDIO }
                val imageCount = p.items.count { it.kind == Kind.IMAGE || it.kind == Kind.COVER }
                // 成功状态条
                Box(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(SuccessBg)
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("✓ 解析成功", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = SuccessInk)
                        Text(
                            listOf(
                                if (videoCount > 0) "$videoCount 个视频版本" else null,
                                if (audioCount > 0) "$audioCount 段音频" else null,
                                if (imageCount > 0) "$imageCount 张图片" else null
                            ).filterNotNull().joinToString(" · "),
                            fontSize = 12.sp, color = SuccessInk
                        )
                    }
                }

                // 作品概览
                SectionCard {
                    Text("作品概览", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                    Text(p.platform, fontSize = 12.sp, color = Muted)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(
                            Modifier.size(width = 112.dp, height = 84.dp)
                                .clip(RoundedCornerShape(10.dp)).background(ChipBg),
                            contentAlignment = Alignment.Center
                        ) {
                            if (coverBmp != null) {
                                Image(
                                    coverBmp!!.asImageBitmap(), contentDescription = "封面",
                                    modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop
                                )
                            } else {
                                Text(
                                    if (coverBlack) "封面为纯色图" else "封面加载中",
                                    fontSize = 11.sp, color = Primary
                                )
                            }
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                p.title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Ink,
                                maxLines = 2, overflow = TextOverflow.Ellipsis
                            )
                            if (p.uploader.isNotBlank()) {
                                Text("作者：${p.uploader}", fontSize = 12.sp, color = Muted)
                            }
                            Text(
                                "${p.items.size} 个资源 · ${p.platform}" +
                                    if (p.durationSec > 0) " · ${fmtDur(p.durationSec)}" else "",
                                fontSize = 12.sp, color = Muted
                            )
                        }
                    }
                    Text(
                        if (showDetail) "收起详情" else "查看作品详情",
                        fontSize = 13.sp, color = Primary,
                        modifier = Modifier.clickable { showDetail = !showDetail }
                    )
                    if (showDetail) {
                        Text("完整标题：${p.title}", fontSize = 12.sp, color = Muted)
                        Text("原始链接：${p.url}", fontSize = 12.sp, color = Muted)
                    }
                }

                // 可下载资源
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("可下载资源", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Ink)
                    Text("同类资源已合并，请先选择版本再预览或下载", fontSize = 12.sp, color = Muted)
                }

                for (kind in Kind.entries) {
                    val group = p.items.filter { it.kind == kind }
                    if (group.isEmpty()) continue
                    val previewTarget = group.firstOrNull { it.id in selected && it.previewUrl != null }
                        ?: group.firstOrNull { it.previewUrl != null }
                    SectionCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(kind.label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                                Text(
                                    when (kind) {
                                        Kind.VIDEO -> "${group.size} 个可选版本"
                                        Kind.AUDIO -> "音频"
                                        Kind.COVER -> "封面原图"
                                        Kind.IMAGE -> "${group.size} 张图片"
                                    },
                                    fontSize = 12.sp, color = Muted
                                )
                            }
                            if (group.any { it.recommended }) RecommendChip()
                        }
                        group.forEachIndexed { i, item ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable {
                                        selected = if (item.id in selected) selected - item.id else selected + item.id
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = item.id in selected,
                                    onCheckedChange = { on ->
                                        selected = if (on) selected + item.id else selected - item.id
                                    },
                                    colors = CheckboxDefaults.colors(checkedColor = Primary)
                                )
                                Column(Modifier.weight(1f)) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(item.title, fontSize = 14.sp, color = Ink)
                                        if (item.recommended) RecommendChip()
                                    }
                                    Text(
                                        "${item.detail} · ${fmtSize(item.sizeBytes)}",
                                        fontSize = 12.sp, color = Muted
                                    )
                                }
                            }
                            if (i < group.lastIndex) HorizontalDivider(color = Color(0xFFECEEF5))
                        }
                        if (previewTarget != null && kind != Kind.COVER) {
                            OutlinedButton(
                                onClick = { previewItem = previewTarget },
                                modifier = Modifier.fillMaxWidth().height(44.dp),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text(
                                    when (kind) {
                                        Kind.VIDEO -> "预览视频"
                                        Kind.AUDIO -> "试听"
                                        else -> "预览图片"
                                    }
                                )
                            }
                            Text(
                                "预览使用平台临时媒体流，可能过期；下载仍按上方选择的版本执行。",
                                fontSize = 11.sp, color = Muted
                            )
                        }
                        Button(
                            onClick = {
                                val chosen = group.filter { it.id in selected }
                                    .ifEmpty { listOf(group.first { it.recommended || it == group.first() }) }
                                downloadItems(chosen)
                            },
                            enabled = !downloading,
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text(
                                when (kind) {
                                    Kind.VIDEO -> "下载视频"
                                    Kind.AUDIO -> "下载完整音频"
                                    Kind.COVER -> "下载封面图"
                                    Kind.IMAGE -> "下载所选图片"
                                },
                                fontSize = 15.sp
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }

        if (parsed != null) {
            Surface(color = CardBg, shadowElevation = 6.dp) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("已选 ${selected.size} 项", fontSize = 14.sp, color = Ink)
                    Button(
                        onClick = { downloadItems(parsed!!.items.filter { it.id in selected }) },
                        enabled = selected.isNotEmpty() && !downloading,
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) { Text(if (downloading) "下载中…" else "下载所选", fontSize = 15.sp) }
                }
            }
        }
    }

    previewItem?.let { item ->
        PreviewDialog(item) { previewItem = null }
    }
}

@Composable
fun PreviewDialog(item: ResItem, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = CardBg)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    (if (item.kind == Kind.AUDIO) "试听 · " else "预览 · ") + item.title,
                    fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink
                )
                val url = item.previewUrl
                if (url == null) {
                    Text("这个资源没有可预览的临时流，直接下载后看。", fontSize = 13.sp, color = Muted)
                } else if (item.kind == Kind.IMAGE || item.kind == Kind.COVER) {
                    var bmp by remember(url) { mutableStateOf<Bitmap?>(null) }
                    LaunchedEffect(url) { bmp = loadBitmap(url) }
                    Box(
                        Modifier.fillMaxWidth().height(260.dp).clip(RoundedCornerShape(10.dp))
                            .background(ChipBg),
                        contentAlignment = Alignment.Center
                    ) {
                        bmp?.let {
                            Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                        } ?: Text("图片加载中…", fontSize = 13.sp, color = Primary)
                    }
                } else {
                    StreamPlayer(url, item.previewHeaders, audioOnly = item.kind == Kind.AUDIO)
                    Text(
                        "临时流可能过期，播不了就直接下载后在下载管理里看。",
                        fontSize = 11.sp, color = Muted
                    )
                }
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) { Text("关闭") }
            }
        }
    }
}

@Composable
fun StreamPlayer(url: String, headers: Map<String, String>, audioOnly: Boolean) {
    val context = LocalContext.current
    val player = remember(url) {
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(headers["User-Agent"] ?: "Mozilla/5.0 (Linux; Android 14)")
            .setDefaultRequestProperties(headers)
            .setAllowCrossProtocolRedirects(true)
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(httpFactory))
            .build().apply {
                setMediaItem(MediaItem.fromUri(url))
                prepare()
                playWhenReady = true
            }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    AndroidView(
        factory = { ctx -> PlayerView(ctx).apply { this.player = player } },
        modifier = Modifier.fillMaxWidth()
            .height(if (audioOnly) 120.dp else 240.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color.Black)
    )
}

@Composable
fun HistoryTab(onOpen: (File) -> Unit) {
    val context = LocalContext.current
    var files by remember { mutableStateOf(listDownloads()) }
    var renameTarget by remember { mutableStateOf<File?>(null) }
    var deleteTarget by remember { mutableStateOf<File?>(null) }
    var msg by remember { mutableStateOf("") }

    fun share(f: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
        val mime = when (f.extension.lowercase()) {
            "mp4", "mkv", "webm", "mov" -> "video/*"
            "mp3", "m4a", "aac", "ogg", "wav" -> "audio/*"
            "jpg", "jpeg", "png", "webp" -> "image/*"
            else -> "*/*"
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "分享文件"))
    }

    Column(
        Modifier.fillMaxSize().statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("下载管理", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Ink)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Download/抓链接 · ${files.size} 个文件",
                fontSize = 13.sp, color = Muted, modifier = Modifier.weight(1f)
            )
            OutlinedButton(onClick = { files = listDownloads() }, shape = RoundedCornerShape(12.dp)) {
                Text("刷新")
            }
        }
        if (msg.isNotBlank()) Text(msg, fontSize = 13.sp, color = Ink)
        if (files.isEmpty()) {
            Text("还没有下载，去链接提取解析一条试试", color = Muted, fontSize = 14.sp)
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(files, key = { it.absolutePath }) { f ->
                Card(
                    Modifier.fillMaxWidth().clickable { onOpen(f) },
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = CardBg),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                ) {
                    Row(
                        Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FileThumb(f)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                f.name, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                fontSize = 14.sp, color = Ink
                            )
                            Text(
                                "${fmtSize(f.length())} · " +
                                    SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(f.lastModified())) +
                                    " · 点开播放",
                                fontSize = 12.sp, color = Muted
                            )
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(onClick = { share(f) }) { Text("分享") }
                        TextButton(onClick = { renameTarget = f }) { Text("重命名") }
                        TextButton(onClick = { deleteTarget = f }) { Text("删除") }
                    }
                }
            }
        }
    }

    renameTarget?.let { f ->
        var name by remember(f) { mutableStateOf(f.nameWithoutExtension) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("重命名") },
            text = {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("新文件名") })
            },
            confirmButton = {
                TextButton(onClick = {
                    val target = File(f.parentFile, sanitize(name) + "." + f.extension)
                    msg = if (!target.exists() && f.renameTo(target)) "已重命名" else "重命名失败，名字可能重复"
                    files = listDownloads(); renameTarget = null
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("取消") } }
        )
    }
    deleteTarget?.let { f ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除文件") },
            text = { Text("确定删除「${f.name}」？删了找不回来。") },
            confirmButton = {
                TextButton(onClick = {
                    msg = if (f.delete()) "已删除" else "删除失败"
                    files = listDownloads(); deleteTarget = null
                }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("取消") } }
        )
    }
}

@Composable
fun SettingsTab(engineReady: Boolean, engineError: String) {
    Column(
        Modifier.fillMaxSize().statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("设置", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Ink)
        SectionCard {
            Text("下载目录", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink)
            Text(downloadDir().absolutePath, fontSize = 13.sp, color = Muted)
        }
        SectionCard {
            Text("解析引擎", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink)
            Text(
                when {
                    engineReady -> "yt-dlp 已就绪，本地解析，不经第三方服务器"
                    engineError.isNotBlank() -> "引擎初始化失败：$engineError"
                    else -> "引擎初始化中…"
                },
                fontSize = 13.sp, color = Muted
            )
        }
        SectionCard {
            Text("关于", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink)
            Text(
                "抓链接 3.0 · 粘贴公开分享链接，提取视频、图片和音频。仅处理无需登录、无 DRM 的公开内容。",
                fontSize = 13.sp, color = Muted
            )
        }
    }
}

@Composable
fun FileThumb(f: File) {
    var bmp by remember(f.absolutePath) { mutableStateOf<Bitmap?>(null) }
    val isImage = f.extension.lowercase() in listOf("jpg", "jpeg", "png", "webp")
    LaunchedEffect(f.absolutePath) {
        if (isImage) {
            bmp = withContext(Dispatchers.IO) {
                runCatching {
                    val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
                    BitmapFactory.decodeFile(f.absolutePath, opts)
                }.getOrNull()
            }
        }
    }
    Box(
        Modifier.size(56.dp).clip(RoundedCornerShape(10.dp)).background(ChipBg),
        contentAlignment = Alignment.Center
    ) {
        if (bmp != null) {
            Image(bmp!!.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Text(
                when (f.extension.lowercase()) {
                    "mp4", "mkv", "webm", "mov" -> "视频"
                    "mp3", "m4a", "aac", "ogg", "wav" -> "音频"
                    "jpg", "jpeg", "png", "webp" -> "图片"
                    else -> "文件"
                },
                fontSize = 12.sp, color = Primary, fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
fun ViewerScreen(file: File, onBack: () -> Unit) {
    BackHandler { onBack() }
    val ext = file.extension.lowercase()
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onBack) { Text("返回") }
            Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f), color = Ink)
        }
        when (ext) {
            "jpg", "jpeg", "png", "webp" -> {
                var bmp by remember(file.absolutePath) { mutableStateOf<Bitmap?>(null) }
                LaunchedEffect(file.absolutePath) {
                    bmp = withContext(Dispatchers.IO) {
                        runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
                    }
                }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    bmp?.let {
                        Image(it.asImageBitmap(), contentDescription = file.name, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    } ?: Text("图片加载中…", color = Muted)
                }
            }
            "mp4", "mkv", "webm", "mov", "mp3", "m4a", "aac", "ogg", "wav" -> {
                val context = LocalContext.current
                val player = remember(file.absolutePath) {
                    ExoPlayer.Builder(context).build().apply {
                        setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
                        prepare()
                        playWhenReady = true
                    }
                }
                DisposableEffect(player) { onDispose { player.release() } }
                AndroidView(
                    factory = { ctx -> PlayerView(ctx).apply { this.player = player } },
                    modifier = Modifier.fillMaxWidth().weight(1f)
                )
            }
            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("这个格式 APP 内打不开，用分享发到其他应用打开", color = Muted)
            }
        }
    }
}
