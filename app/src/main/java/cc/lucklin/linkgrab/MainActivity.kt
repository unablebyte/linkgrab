package cc.lucklin.linkgrab

import android.content.Intent
import android.os.Bundle
import android.os.Environment
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.unit.dp
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.*
import java.io.File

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
    else -> "其他站点（yt-dlp 兜底）"
}

enum class Quality(val label: String, val format: String) {
    BEST("最高画质", "bv*+ba/b"),
    P720("720p", "bv*[height<=720]+ba/b[height<=720]/b"),
    AUDIO("只要音频 MP3", "ba/b")
}

@Composable
fun App(initialUrl: String) {
    MaterialTheme {
        val scope = rememberCoroutineScope()
        val clipboard = LocalClipboardManager.current
        val context = androidx.compose.ui.platform.LocalContext.current
        var url by remember { mutableStateOf(initialUrl) }
        LaunchedEffect(initialUrl) { if (initialUrl.isNotBlank()) url = initialUrl }
        var quality by remember { mutableStateOf(Quality.BEST) }
        var status by remember { mutableStateOf("粘贴或分享链接进来，点下载") }
        var progress by remember { mutableStateOf(-1f) }
        var busy by remember { mutableStateOf(false) }
        var engineReady by remember { mutableStateOf(false) }
        var files by remember { mutableStateOf(listDownloads()) }

        LaunchedEffect(Unit) {
            withContext(Dispatchers.IO) {
                runCatching {
                    YoutubeDL.getInstance().init(context)
                    FFmpeg.getInstance().init(context)
                }.onSuccess { engineReady = true }
                    .onFailure { status = "引擎初始化失败：${it.message}" }
            }
        }

        fun download() {
            val target = extractUrl(url)
            if (!target.startsWith("http")) { status = "没识别到链接"; return }
            busy = true; progress = 0f; status = "解析中…"
            scope.launch(Dispatchers.IO) {
                try {
                    val dir = File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                        "抓链接"
                    ).apply { mkdirs() }
                    val req = YoutubeDLRequest(target)
                    req.addOption("-f", quality.format)
                    req.addOption("-o", File(dir, "%(title).80s-%(id)s.%(ext)s").absolutePath)
                    req.addOption("--no-playlist")
                    req.addOption("--restrict-filenames")
                    if (quality == Quality.AUDIO) {
                        req.addOption("-x"); req.addOption("--audio-format", "mp3")
                    } else {
                        req.addOption("--merge-output-format", "mp4")
                    }
                    YoutubeDL.getInstance().execute(req, "download") { p, _, line ->
                        scope.launch(Dispatchers.Main) {
                            progress = (p / 100f).coerceIn(0f, 1f)
                            if (line.isNotBlank()) status = line.take(120)
                        }
                    }
                    withContext(Dispatchers.Main) {
                        status = "下载完成，存在 Download/抓链接"
                        files = listDownloads()
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        status = "失败：${e.message?.take(300) ?: e.javaClass.simpleName}"
                    }
                } finally {
                    withContext(Dispatchers.Main) { busy = false; progress = -1f }
                }
            }
        }

        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("抓链接", style = MaterialTheme.typography.headlineMedium)
                Text("抖音 / 小红书 / B站 / X / YouTube / TikTok 等，粘贴链接抓视频音频", style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = url, onValueChange = { url = it },
                    label = { Text("链接") }, modifier = Modifier.fillMaxWidth(), minLines = 2
                )
                if (url.isNotBlank()) Text("识别平台：${platformOf(extractUrl(url))}")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { clipboard.getText()?.text?.let { url = extractUrl(it) } }) { Text("粘贴") }
                    Button(onClick = { download() }, enabled = !busy && engineReady) {
                        Text(if (busy) "下载中…" else "下载")
                    }
                    OutlinedButton(onClick = { files = listDownloads() }) { Text("刷新文件") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Quality.entries.forEach { q ->
                        FilterChip(selected = quality == q, onClick = { quality = q }, label = { Text(q.label) })
                    }
                }
                if (progress >= 0f) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                Text(status, style = MaterialTheme.typography.bodySmall)
                if (!engineReady) Text("引擎初始化中，稍等几秒…", style = MaterialTheme.typography.bodySmall)
                HorizontalDivider()
                Text("已下载（Download/抓链接）", style = MaterialTheme.typography.titleMedium)
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(files) { f ->
                        Text("${f.name}  (${f.length() / 1024} KB)", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

fun listDownloads(): List<File> {
    val dir = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "抓链接"
    )
    return dir.listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList()
}
