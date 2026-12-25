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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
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
    "x.com" in url || "twitter.com" in url -> "X"
    "youtube.com" in url || "youtu.be" in url -> "YouTube"
    "tiktok.com" in url -> "TikTok"
    "instagram.com" in url -> "Instagram"
    "kuaishou.com" in url -> "快手"
    "weibo.com" in url -> "微博"
    url.isBlank() -> ""
    else -> "其他站点"
}

fun fmtSize(bytes: Long?): String {
    if (bytes == null || bytes <= 0) return "大小未知"
    val mb = bytes / 1048576.0
    return if (mb >= 1024) String.format(Locale.US, "约 %.2f GB", mb / 1024)
    else if (mb >= 1) String.format(Locale.US, "约 %.1f MB", mb)
    else "约 ${bytes / 1024} KB"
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
    val formatSelector: String? = null,   // yt-dlp -f
    val directUrl: String? = null,        // 直链下载（封面/图片）
    val audioMp3: Boolean = false,
    val fileTag: String = id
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

fun parseJson(url: String, jsonText: String): Parsed {
    val root = JSONObject(jsonText)
    val title = root.optString("title").ifBlank { "未命名" }
    val duration = root.optLong("duration", 0)
    val uploader = root.optString("uploader").ifBlank { root.optString("channel") }
    val items = mutableListOf<ResItem>()

    // 封面：取最大尺寸缩略图
    var cover: String? = root.optString("thumbnail").ifBlank { null }
    val thumbs = root.optJSONArray("thumbnails")
    var bestW = 0
    if (thumbs != null) for (i in 0 until thumbs.length()) {
        val t = thumbs.optJSONObject(i) ?: continue
        val w = t.optInt("width", 0)
        val u = t.optString("url")
        if (u.isNotBlank() && w >= bestW) { bestW = w; cover = u }
    }
    if (!cover.isNullOrBlank()) {
        items += ResItem("cover", Kind.COVER, "封面图", if (bestW > 0) "宽 ${bestW}px" else "原图", null, directUrl = cover, fileTag = "cover")
    }

    val formats = root.optJSONArray("formats")
    val videoByHeight = linkedMapOf<Int, JSONObject>()
    var bestAudio: JSONObject? = null
    var bestAudioBr = -1.0
    if (formats != null) for (i in 0 until formats.length()) {
        val f = formats.optJSONObject(i) ?: continue
        val vcodec = f.optString("vcodec", "none")
        val acodec = f.optString("acodec", "none")
        val height = f.optInt("height", 0)
        if (vcodec != "none" && height > 0) {
            val cur = videoByHeight[height]
            // 同高度优先 mp4、优先自带音频、优先码率高的
            fun score(x: JSONObject): Int {
                var s = 0
                if (x.optString("ext") == "mp4") s += 4
                if (x.optString("acodec", "none") != "none") s += 2
                s += (x.optDouble("tbr", 0.0) / 1000).toInt().coerceAtMost(3)
                return s
            }
            if (cur == null || score(f) > score(cur)) videoByHeight[height] = f
        } else if (vcodec == "none" && acodec != "none") {
            val br = f.optDouble("abr", f.optDouble("tbr", 0.0))
            if (br > bestAudioBr) { bestAudioBr = br; bestAudio = f }
        }
    }
    val audioSize = bestAudio?.let { it.optLong("filesize", it.optLong("filesize_approx", 0)) } ?: 0L
    for ((height, f) in videoByHeight.entries.sortedByDescending { it.key }) {
        val fid = f.optString("format_id")
        val hasAudio = f.optString("acodec", "none") != "none"
        val size = f.optLong("filesize", f.optLong("filesize_approx", 0)) + if (hasAudio) 0 else audioSize
        val fps = f.optInt("fps", 0)
        items += ResItem(
            id = "v$height", kind = Kind.VIDEO,
            title = "${height}p" + if (fps > 30) " ${fps}fps" else "",
            detail = "${f.optString("ext").uppercase()} · ${f.optString("vcodec").substringBefore('.')}" + if (hasAudio) " · 自带音频" else " · 自动合并音频",
            sizeBytes = if (size > 0) size else null,
            formatSelector = if (hasAudio) fid else "$fid+ba/b",
            fileTag = "${height}p"
        )
    }
    if (bestAudio != null) {
        items += ResItem(
            id = "audio", kind = Kind.AUDIO, title = "音频 MP3",
            detail = "最高音质转 MP3" + if (bestAudioBr > 0) " · 约 ${bestAudioBr.toInt()}kbps" else "",
            sizeBytes = if (audioSize > 0) audioSize else null,
            formatSelector = "ba/b", audioMp3 = true, fileTag = "audio"
        )
    }

    // 图集/多条目：逐张列图片
    val entries = root.optJSONArray("entries")
    if (entries != null && videoByHeight.isEmpty()) {
        for (i in 0 until entries.length()) {
            val e = entries.optJSONObject(i) ?: continue
            val img = e.optString("url").takeIf { it.isNotBlank() && Regex("""\.(jpg|jpeg|png|webp)""").containsMatchIn(it.lowercase()) }
                ?: e.optString("thumbnail").ifBlank { null }
            if (img != null) {
                items += ResItem("img$i", Kind.IMAGE, "图片 ${i + 1}", e.optString("title").ifBlank { "原图" }, null, directUrl = img, fileTag = "img${i + 1}")
            }
        }
    }
    // 没有格式也没有图集时给一个兜底最佳项
    if (items.none { it.kind == Kind.VIDEO || it.kind == Kind.IMAGE }) {
        items += ResItem("best", Kind.VIDEO, "最佳画质", "自动选择", null, formatSelector = "bv*+ba/b", fileTag = "best")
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
        conn.setRequestProperty("User-Agent", "Mozilla/5.0")
        conn.connectTimeout = 15000; conn.readTimeout = 30000
        conn.inputStream.use { BitmapFactory.decodeStream(it) }
    }.getOrNull()
}

@Composable
fun App(initialUrl: String) {
    MaterialTheme {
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

        Surface(Modifier.fillMaxSize()) {
            if (viewing != null) {
                ViewerScreen(viewing!!) { viewing = null }
            } else {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("抓链接", style = MaterialTheme.typography.headlineSmall)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            when { engineReady -> "本地解析 · 不经第三方"; engineError.isNotBlank() -> "引擎失败"; else -> "引擎初始化中…" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TabRow(selectedTabIndex = tab) {
                        Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("解析下载") })
                        Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("历史记录") })
                    }
                    if (tab == 0) ParseTab(initialUrl, engineReady, engineError, scope)
                    else HistoryTab(onOpen = { viewing = it })
                }
            }
        }
    }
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

    fun parse() {
        val target = extractUrl(url)
        if (!target.startsWith("http")) { status = "没识别到链接，先粘贴一条"; return }
        parsing = true; parsed = null; coverBmp = null; status = "正在解析链接内容…"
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
                    // 默认勾选：最高画质视频（或第一张图），封面不默认
                    val firstVideo = p.items.firstOrNull { it.kind == Kind.VIDEO }
                    selected = setOfNotNull(firstVideo?.id ?: p.items.firstOrNull { it.kind == Kind.IMAGE }?.id)
                    status = "解析完成，勾选要下载的内容"
                    parsing = false
                }
                p.coverUrl?.let { c -> loadBitmap(c)?.let { b -> withContext(Dispatchers.Main) { coverBmp = b } } }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    status = "解析失败：${(e.message ?: e.javaClass.simpleName).take(300)}"
                    parsing = false
                }
            }
        }
    }

    fun downloadSelected() {
        val p = parsed ?: return
        val chosen = p.items.filter { it.id in selected }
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
                        if (item.audioMp3) {
                            req.addOption("-x"); req.addOption("--audio-format", "mp3")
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
                    withContext(Dispatchers.Main) { status = "${item.title} 失败：${(e.message ?: "").take(150)}" }
                }
            }
            withContext(Dispatchers.Main) {
                downloading = false; progress = -1f
                status = "完成：成功 $ok 项" + if (fail > 0) "，失败 $fail 项" else "，去历史记录里看"
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedTextField(
                value = url, onValueChange = { url = it },
                label = { Text("粘贴分享链接") },
                placeholder = { Text("抖音 / B站 / 小红书 / X / YouTube…") },
                modifier = Modifier.fillMaxWidth(), minLines = 2
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { clipboard.getText()?.text?.let { url = extractUrl(it) } }) { Text("粘贴") }
                Button(onClick = { parse() }, enabled = engineReady && !parsing && !downloading) {
                    Text(if (parsing) "解析中…" else "解析链接")
                }
                if (url.isNotBlank()) {
                    AssistChip(onClick = {}, label = { Text(platformOf(extractUrl(url))) })
                }
            }
            if (engineError.isNotBlank()) Text("引擎初始化失败：$engineError", color = MaterialTheme.colorScheme.error)
            if (parsing) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall)
            if (progress >= 0f) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())

            parsed?.let { p ->
                Card(Modifier.fillMaxWidth()) {
                    Column {
                        coverBmp?.let { bmp ->
                            Image(
                                bmp.asImageBitmap(), contentDescription = "封面",
                                modifier = Modifier.fillMaxWidth().height(200.dp),
                                contentScale = ContentScale.Crop
                            )
                        }
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(p.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                listOf(p.platform, p.uploader, fmtDur(p.durationSec)).filter { it.isNotBlank() }.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                for (kind in Kind.entries) {
                    val group = p.items.filter { it.kind == kind }
                    if (group.isEmpty()) continue
                    Text(kind.label, style = MaterialTheme.typography.titleSmall)
                    Card(Modifier.fillMaxWidth()) {
                        Column {
                            group.forEachIndexed { i, item ->
                                Row(
                                    Modifier.fillMaxWidth()
                                        .clickable {
                                            selected = if (item.id in selected) selected - item.id else selected + item.id
                                        }
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = item.id in selected,
                                        onCheckedChange = { on ->
                                            selected = if (on) selected + item.id else selected - item.id
                                        }
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(item.title, style = MaterialTheme.typography.bodyLarge)
                                        Text(item.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Text(fmtSize(item.sizeBytes), style = MaterialTheme.typography.bodySmall)
                                }
                                if (i < group.lastIndex) HorizontalDivider(Modifier.padding(horizontal = 12.dp))
                            }
                        }
                    }
                }
            }
        }
        if (parsed != null) {
            Surface(shadowElevation = 6.dp) {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("已选 ${selected.size} 项", style = MaterialTheme.typography.bodyMedium)
                    Button(
                        onClick = { downloadSelected() },
                        enabled = selected.isNotEmpty() && !downloading,
                        modifier = Modifier.weight(1f)
                    ) { Text(if (downloading) "下载中…" else "下载所选") }
                }
            }
        }
    }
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

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Download/抓链接 · ${files.size} 个文件", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = { files = listDownloads() }) { Text("刷新") }
        }
        if (msg.isNotBlank()) Text(msg, style = MaterialTheme.typography.bodySmall)
        if (files.isEmpty()) {
            Text("还没有下载，解析一条链接试试", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(files, key = { it.absolutePath }) { f ->
                Card(Modifier.fillMaxWidth().clickable { onOpen(f) }) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        FileThumb(f)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(f.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${fmtSize(f.length())} · ${SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(f.lastModified()))} · 点开播放",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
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
    Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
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
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
fun ViewerScreen(file: File, onBack: () -> Unit) {
    BackHandler { onBack() }
    val ext = file.extension.lowercase()
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onBack) { Text("返回") }
            Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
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
                    } ?: Text("图片加载中…")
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
                Text("这个格式 APP 内打不开，用分享发到其他应用打开")
            }
        }
    }
}
