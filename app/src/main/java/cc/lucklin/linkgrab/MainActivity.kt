package cc.lucklin.linkgrab

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Settings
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
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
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
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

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
    private var openTab by mutableIntStateOf(-1)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sharedText = extractUrl(intent?.getStringExtra(Intent.EXTRA_TEXT) ?: "")
        openTab = intent?.getIntExtra("open_tab", -1) ?: -1
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1
            )
        }
        setContent { App(sharedText, openTab) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val text = extractUrl(intent.getStringExtra(Intent.EXTRA_TEXT) ?: "")
        if (text.isNotBlank()) sharedText = text
        openTab = intent.getIntExtra("open_tab", -1)
    }
}

enum class TaskStatus { RUNNING, DONE, FAILED, CANCELLED }

class DownloadTask(
    val title: String,
    val kindLabel: String,
    val parsed: Parsed? = null,
    val item: ResItem? = null
) {
    val id: String = UUID.randomUUID().toString()
    val processId: String = "dl-$id"
    var progress by mutableFloatStateOf(0f) // 0..1，-1 表示未知总量
    var detail by mutableStateOf("准备中…")
    var status by mutableStateOf(TaskStatus.RUNNING)
    @Volatile var cancelled = false
    var job: Job? = null
}

/**
 * 顶层常驻状态：切页面只换显示，不销毁这里的数据。
 * 解析结果、输入链接、勾选、下载任务、登录状态全挂在这里。
 */
class AppState {
    var tab by mutableIntStateOf(0)
    var engineReady by mutableStateOf(false)
    var engineError by mutableStateOf("")
    var url by mutableStateOf("")
    var parsing by mutableStateOf(false)
    var parsed by mutableStateOf<Parsed?>(null)
    var selected by mutableStateOf<Set<String>>(emptySet())
    var status by mutableStateOf("")
    var statusIsError by mutableStateOf(false)
    var failedPlatform by mutableStateOf<PlatformDef?>(null)
    var coverBmp by mutableStateOf<Bitmap?>(null)
    var coverBlack by mutableStateOf(false)
    var showFullLink by mutableStateOf(false)
    var showDetail by mutableStateOf(false)
    var viewing by mutableStateOf<File?>(null)
    var loginPlatform by mutableStateOf<PlatformDef?>(null)
    var filesVersion by mutableIntStateOf(0)
    val tasks = mutableStateListOf<DownloadTask>()
    val loginStates = mutableStateMapOf<String, Boolean>()
    /** 下载并发数：分片并发和直链多连接都用这个，默认 8。 */
    var downloadThreads by mutableIntStateOf(8)
    var snack by mutableStateOf<Pair<Long, String>?>(null)

    fun showSnack(message: String) {
        snack = System.currentTimeMillis() to message
    }

    fun refreshLoginStates(context: Context) {
        PLATFORMS.forEach { loginStates[it.key] = CookieStore.isLoggedIn(context, it) }
    }

    /** 清空只清输入和当前解析结果，下载任务、历史、登录状态一概不动。 */
    fun clearInput() {
        url = ""
        parsed = null
        selected = emptySet()
        status = ""
        statusIsError = false
        failedPlatform = null
        coverBmp = null
        coverBlack = false
        showFullLink = false
        showDetail = false
        showSnack("已清空链接和解析结果，下载记录还在")
    }
}

@Composable
fun App(initialUrl: String, openTab: Int) {
    MaterialTheme(colorScheme = AppColors) {
        val scope = rememberCoroutineScope()
        val context = LocalContext.current
        val state = remember { AppState() }
        val snackbarHost = remember { SnackbarHostState() }

        LaunchedEffect(Unit) {
            state.refreshLoginStates(context)
            state.downloadThreads = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getInt("download_threads", 8).coerceIn(1, 16)
            if (initialUrl.isNotBlank()) state.url = initialUrl
            withContext(Dispatchers.IO) {
                runCatching {
                    YoutubeDL.getInstance().init(context)
                    FFmpeg.getInstance().init(context)
                }.onSuccess { state.engineReady = true }
                    .onFailure { state.engineError = it.message ?: "未知错误" }
            }
        }
        LaunchedEffect(initialUrl) {
            if (initialUrl.isNotBlank() && initialUrl != state.url) state.url = initialUrl
        }
        LaunchedEffect(openTab) {
            if (openTab in 0..2) state.tab = openTab
        }
        LaunchedEffect(state.snack) {
            state.snack?.let { snackbarHost.showSnackbar(it.second) }
        }

        Surface(Modifier.fillMaxSize(), color = Bg) {
            when {
                state.loginPlatform != null -> LoginScreen(state, state.loginPlatform!!)
                state.viewing != null -> ViewerScreen(state.viewing!!) { state.viewing = null }
                else -> Scaffold(
                    containerColor = Bg,
                    snackbarHost = { SnackbarHost(snackbarHost) },
                    bottomBar = {
                        NavigationBar(containerColor = CardBg, tonalElevation = 0.dp) {
                            val navColors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Primary,
                                selectedTextColor = Ink,
                                unselectedIconColor = Muted,
                                unselectedTextColor = Muted,
                                indicatorColor = ChipBg
                            )
                            val running = state.tasks.count { it.status == TaskStatus.RUNNING }
                            NavigationBarItem(
                                selected = state.tab == 0, onClick = { state.tab = 0 },
                                icon = { Icon(Icons.Filled.Link, contentDescription = "链接提取") },
                                label = { Text("链接提取") }, colors = navColors
                            )
                            NavigationBarItem(
                                selected = state.tab == 1, onClick = { state.tab = 1 },
                                icon = {
                                    BadgedBox(badge = {
                                        if (running > 0) Badge { Text("$running") }
                                    }) {
                                        Icon(Icons.Filled.Download, contentDescription = "下载管理")
                                    }
                                },
                                label = { Text("下载管理") }, colors = navColors
                            )
                            NavigationBarItem(
                                selected = state.tab == 2, onClick = { state.tab = 2 },
                                icon = { Icon(Icons.Filled.Settings, contentDescription = "设置") },
                                label = { Text("设置") }, colors = navColors
                            )
                        }
                    }
                ) { padding ->
                    Box(Modifier.fillMaxSize().padding(padding)) {
                        when (state.tab) {
                            0 -> ParseTab(state, scope)
                            1 -> HistoryTab(state, scope)
                            else -> SettingsTab(state)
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
        shape = RoundedCornerShape(18.dp),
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

private fun parseLink(state: AppState, context: Context, scope: CoroutineScope) {
    val target = extractUrl(state.url)
    if (!target.startsWith("http")) {
        state.status = "没识别到链接，先粘贴一条"
        state.statusIsError = true
        return
    }
    val def = platformDefOf(target)
    state.parsing = true
    state.parsed = null
    state.coverBmp = null
    state.coverBlack = false
    state.failedPlatform = null
    state.status = "正在解析链接内容…"
    state.statusIsError = false
    scope.launch(Dispatchers.IO) {
        try {
            val req = YoutubeDLRequest(target)
            req.addOption("--dump-json")
            req.addOption("--no-playlist")
            req.addOption("--no-warnings")
            CookieStore.cookieFileFor(context, target)?.let {
                req.addOption("--cookies", it.absolutePath)
            }
            val resp = YoutubeDL.getInstance().execute(req, "parse-${UUID.randomUUID()}", null)
            val p = parseJson(target, resp.out)
            withContext(Dispatchers.Main) {
                state.parsed = p
                val firstVideo = p.items.firstOrNull { it.kind == Kind.VIDEO }
                state.selected = setOfNotNull(
                    firstVideo?.id ?: p.items.firstOrNull { it.kind == Kind.IMAGE }?.id
                )
                state.status = ""
                state.parsing = false
            }
            p.coverUrl?.let { c ->
                val bmp = loadBitmap(c)
                withContext(Dispatchers.Main) {
                    if (bmp != null && !isNearBlack(bmp)) state.coverBmp = bmp
                    else state.coverBlack = true
                }
            }
        } catch (e: Exception) {
            val loggedIn = def?.let { CookieStore.isLoggedIn(context, it) } ?: false
            val friendly = friendlyError(e.message, def?.label ?: "该平台", loggedIn)
            withContext(Dispatchers.Main) {
                state.status = friendly.message
                state.statusIsError = true
                state.failedPlatform = if (friendly.needsLogin) def else null
                state.parsing = false
            }
        }
    }
}

private val SPEED_REGEX = Regex("""at\s+([\d.]+\s*[KMGT]?i?B/s)""")
private val ETA_REGEX = Regex("""ETA\s+([\d:]+)""")

private fun taskTitle(item: ResItem): String =
    if (item.title.startsWith(item.kind.label)) item.title
    else "${item.kind.label} ${item.title}"

private fun startDownloads(
    state: AppState,
    context: Context,
    scope: CoroutineScope,
    chosen: List<ResItem>
) {
    val p = state.parsed ?: return
    if (chosen.isEmpty()) {
        state.showSnack("先勾选至少一项再下载")
        return
    }
    chosen.forEach { startOneDownload(state, context, scope, p, it) }
    state.showSnack("已开始下载 ${chosen.size} 项，进度在下方和下载管理里看")
}

private fun startOneDownload(
    state: AppState,
    context: Context,
    scope: CoroutineScope,
    p: Parsed,
    item: ResItem
) {
    val task = DownloadTask(taskTitle(item), item.kind.label, p, item)
    state.tasks.add(0, task)
    task.job = scope.launch(Dispatchers.IO) {
        try {
            val cookieHeader = platformDefOf(p.url)?.let { def ->
                def.cookieUrls.firstNotNullOfOrNull {
                    CookieManager.getInstance().getCookie(it)
                }
            }
            val onProgress: (Float, String) -> Unit = { pct, detail ->
                scope.launch(Dispatchers.Main) {
                    task.progress = pct
                    task.detail = detail
                }
            }
            // 单文件直链（X 的 mp4/m4a 这类）yt-dlp 只有单连接，走多连接分段；
            // 不支持分段或直链过期就回退 yt-dlp。需要合并或转码的仍走 yt-dlp。
            val previewExt = item.previewUrl?.substringBefore('?')
                ?.substringAfterLast('.', "")?.lowercase()
            val singleFile = item.formatSelector?.contains('+') != true
            val canRanged = item.directUrl == null && singleFile &&
                !item.previewUrl.isNullOrBlank() &&
                previewExt in listOf("mp4", "m4a", "mp3", "webm", "mov")
            var rangedDone = false
            if (canRanged) {
                val outExt = if (item.kind == Kind.AUDIO) "m4a" else previewExt!!
                val out = File(
                    downloadDir(),
                    "${sanitize(p.title)}-${item.fileTag}.$outExt"
                )
                try {
                    downloadRanged(
                        item.previewUrl!!, out, item.previewHeaders, cookieHeader,
                        state.downloadThreads, { task.cancelled }, onProgress
                    )
                    rangedDone = true
                } catch (e: InterruptedException) {
                    throw e
                } catch (e: Exception) {
                    if (task.cancelled) throw InterruptedException("已取消")
                    // 直链过期或不支持分段，回退 yt-dlp 重新取流
                    withContext(Dispatchers.Main) { task.detail = "直链不可用，换引擎下载…" }
                }
            }
            if (!rangedDone) {
                if (item.directUrl != null) {
                    val ext = item.directUrl.substringBefore('?').substringAfterLast('.', "jpg")
                        .lowercase().takeIf { it in listOf("jpg", "jpeg", "png", "webp") } ?: "jpg"
                    val out = File(downloadDir(), "${sanitize(p.title)}-${item.fileTag}.$ext")
                    downloadDirect(item.directUrl, out, cookieHeader, { task.cancelled }, onProgress)
                } else {
                    val req = YoutubeDLRequest(p.url)
                    req.addOption("-f", item.formatSelector ?: "bv*+ba/b")
                    req.addOption(
                        "-o",
                        File(downloadDir(), "%(title).50s-${item.fileTag}.%(ext)s").absolutePath
                    )
                    req.addOption("--no-playlist")
                    req.addOption("--newline")
                    // 提速：分片并发、加大缓冲、分块请求防限速、断点续传、失败重试
                    req.addOption("--concurrent-fragments", state.downloadThreads.toString())
                    req.addOption("--buffer-size", "1M")
                    req.addOption("--http-chunk-size", "10M")
                    req.addOption("--continue")
                    req.addOption("--retries", "10")
                    req.addOption("--fragment-retries", "10")
                    req.addOption("--socket-timeout", "30")
                    CookieStore.cookieFileFor(context, p.url)?.let {
                        req.addOption("--cookies", it.absolutePath)
                    }
                    if (item.audioExtract) {
                        req.addOption("-x"); req.addOption("--audio-format", "m4a")
                    } else {
                        req.addOption("--merge-output-format", "mp4")
                    }
                    YoutubeDL.getInstance().execute(req, task.processId) { pr, eta, line ->
                        val speed = SPEED_REGEX.find(line)?.groupValues?.get(1)
                        val etaText = ETA_REGEX.find(line)?.groupValues?.get(1)
                            ?: if (eta > 0) fmtDur(eta) else null
                        scope.launch(Dispatchers.Main) {
                            if (pr >= 0) task.progress = (pr / 100f).coerceIn(0f, 1f)
                            task.detail = listOfNotNull(
                                if (pr >= 0) "${pr.toInt()}%" else null,
                                speed,
                                etaText?.let { "剩 $it" },
                                item.sizeBytes?.let { "共 ${fmtSize(it)}" }
                            ).joinToString(" · ").ifBlank { "下载中…" }
                        }
                    }
                }
            }
            withContext(Dispatchers.Main) {
                // 完成就把任务卡撤掉，不留记录占地方；文件在已下载列表里
                state.tasks.remove(task)
                state.filesVersion++
                state.showSnack("下载完成：${task.title}，去下载管理里看")
            }
            notifyDownload(context, p.title, true, "${task.title} 已保存到 Download/抓链接")
        } catch (e: Exception) {
            withContext(Dispatchers.Main) {
                if (task.cancelled) {
                    state.tasks.remove(task)
                    state.showSnack("已取消：${task.title}")
                } else {
                    val def = platformDefOf(p.url)
                    val loggedIn = def?.let { CookieStore.isLoggedIn(context, it) } ?: false
                    val friendly = friendlyError(e.message, def?.label ?: "该平台", loggedIn)
                    task.status = TaskStatus.FAILED
                    task.detail = friendly.message
                    state.showSnack("下载失败：${task.title}，${friendly.message}")
                    notifyDownload(context, p.title, false, friendly.message)
                }
                state.filesVersion++
            }
        }
    }
}

@Composable
fun TaskCard(state: AppState, task: DownloadTask, scope: CoroutineScope) {
    val context = LocalContext.current
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(task.title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Ink)
                Text(
                    when (task.status) {
                        TaskStatus.RUNNING -> "下载中 · ${task.detail}"
                        TaskStatus.DONE -> "完成 · ${task.detail}"
                        TaskStatus.FAILED -> "失败 · ${task.detail}"
                        TaskStatus.CANCELLED -> task.detail
                    },
                    fontSize = 12.sp,
                    color = if (task.status == TaskStatus.FAILED) MaterialTheme.colorScheme.error else Muted
                )
            }
            if (task.status == TaskStatus.RUNNING) {
                OutlinedButton(
                    onClick = {
                        task.cancelled = true
                        runCatching { YoutubeDL.getInstance().destroyProcessById(task.processId) }
                        task.job?.cancel()
                    },
                    shape = RoundedCornerShape(12.dp)
                ) { Text("取消") }
            } else {
                // 失败卡保留：可重试，也可手动移除。完成和取消的卡已自动消失，不会走到这里。
                if (task.status == TaskStatus.FAILED && task.parsed != null && task.item != null) {
                    OutlinedButton(
                        onClick = {
                            state.tasks.remove(task)
                            startOneDownload(state, context, scope, task.parsed, task.item)
                        },
                        shape = RoundedCornerShape(12.dp)
                    ) { Text("重试") }
                }
                TextButton(onClick = { state.tasks.remove(task) }) { Text("移除") }
            }
        }
        if (task.status == TaskStatus.RUNNING) {
            if (task.progress >= 0f) {
                LinearProgressIndicator(
                    progress = { task.progress },
                    modifier = Modifier.fillMaxWidth().height(8.dp)
                        .clip(RoundedCornerShape(4.dp)),
                    color = Primary
                )
            } else {
                LinearProgressIndicator(
                    Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                    color = Primary
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmptyHintCard(state: AppState) {
    SectionCard {
        Text("支持的平台", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Ink)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PLATFORMS.forEach { def ->
                val loggedIn = state.loginStates[def.key] == true
                Box(
                    Modifier.clip(RoundedCornerShape(50))
                        .background(if (loggedIn) SuccessBg else ChipBg)
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(
                        if (loggedIn) def.label + " · 已登录" else def.label,
                        fontSize = 12.sp,
                        color = if (loggedIn) SuccessInk else Primary
                    )
                }
            }
        }
        Text(
            "用法：在平台里点分享复制链接，回来粘贴解析，勾选要的版本下载。整段分享文字可以直接粘，链接会自动识别；也可以从其他 APP 分享到抓链接。",
            fontSize = 12.sp, lineHeight = 18.sp, color = Muted
        )
    }
}

@Composable
fun ParseTab(state: AppState, scope: CoroutineScope) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var previewItem by remember { mutableStateOf<ResItem?>(null) }
    val recognized = extractUrl(state.url).takeIf { it.startsWith("http") }
    val anyDownloading = state.tasks.any { it.status == TaskStatus.RUNNING }

    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(top = 6.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("媒体提取", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Ink)
                Text("粘贴分享链接，提取其中的视频、图片和音频", fontSize = 13.sp, lineHeight = 18.sp, color = Muted)
            }
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(InfoBg)
                    .padding(horizontal = 14.dp, vertical = 12.dp)
            ) {
                Text(
                    "本地解析，不经第三方服务器。未登录能提的直接提；需要登录的内容去设置页登录对应平台，cookie 只存在本机。",
                    fontSize = 12.sp, lineHeight = 18.sp, color = Primary
                )
            }
            if (state.engineError.isNotBlank()) {
                Text("引擎初始化失败：${state.engineError}", color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
            } else if (!state.engineReady) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(16.dp), color = Primary, strokeWidth = 2.dp)
                    Text("引擎初始化中…", fontSize = 13.sp, color = Muted)
                }
            }

            SectionCard {
                Text("分享链接", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                Text("可直接粘贴包含链接的整段分享文字", fontSize = 12.sp, color = Muted)
                OutlinedTextField(
                    value = state.url, onValueChange = { state.url = it },
                    placeholder = { Text("粘贴或输入分享文字") },
                    modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 4,
                    shape = RoundedCornerShape(12.dp)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { parseLink(state, context, scope) },
                        enabled = state.engineReady && !state.parsing,
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        if (state.parsing) {
                            CircularProgressIndicator(
                                Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("解析中…", fontSize = 15.sp)
                        } else {
                            Text("解析链接", fontSize = 15.sp)
                        }
                    }
                    OutlinedButton(
                        onClick = { clipboard.getText()?.text?.let { state.url = extractUrl(it) } },
                        modifier = Modifier.height(48.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) { Text("粘贴") }
                    OutlinedButton(
                        onClick = { state.clearInput() },
                        enabled = state.url.isNotBlank() || state.parsed != null,
                        modifier = Modifier.height(48.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) { Text("清空") }
                }
            }

            if (state.parsed == null && !state.parsing && state.tasks.isEmpty()) {
                EmptyHintCard(state)
            }

            if (state.parsing) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(16.dp), color = Primary, strokeWidth = 2.dp)
                    Text("正在解析，平台慢的时候要等十几秒…", fontSize = 13.sp, color = Muted)
                }
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = Primary)
            }
            if (state.status.isNotBlank() && !state.parsing) {
                Text(
                    state.status, fontSize = 13.sp,
                    color = if (state.statusIsError) MaterialTheme.colorScheme.error else Ink
                )
            }
            state.failedPlatform?.let { def ->
                Button(
                    onClick = { state.loginPlatform = def },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) { Text("去登录${def.label}再解析", fontSize = 15.sp) }
            }

            if (state.tasks.isNotEmpty()) {
                Text("下载任务", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Ink)
                state.tasks.forEach { task -> TaskCard(state, task, scope) }
            }

            if (recognized != null && (state.parsed != null || state.parsing)) {
                SectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("已识别链接", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                            val def = platformDefOf(recognized)
                            val loginNote = if (def != null && state.loginStates[def.key] == true)
                                " · 已登录" else ""
                            Text(
                                "${platformOf(recognized)} · ${domainOf(recognized)}$loginNote",
                                fontSize = 12.sp, color = Muted
                            )
                        }
                        Text("✓", color = SuccessInk, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    }
                    Text(
                        if (state.showFullLink) recognized
                        else recognized.take(52) + if (recognized.length > 52) "…" else "",
                        fontSize = 12.sp, color = Muted
                    )
                    Text(
                        if (state.showFullLink) "收起链接" else "查看完整链接",
                        fontSize = 13.sp, color = Primary,
                        modifier = Modifier.clickable { state.showFullLink = !state.showFullLink }
                    )
                }
            }

            state.parsed?.let { p ->
                val videoCount = p.items.count { it.kind == Kind.VIDEO }
                val audioCount = p.items.count { it.kind == Kind.AUDIO }
                val imageCount = p.items.count { it.kind == Kind.IMAGE || it.kind == Kind.COVER }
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

                SectionCard {
                    Text("作品概览", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                    Text(p.platform, fontSize = 12.sp, color = Muted)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(
                            Modifier.size(width = 112.dp, height = 84.dp)
                                .clip(RoundedCornerShape(10.dp)).background(ChipBg),
                            contentAlignment = Alignment.Center
                        ) {
                            if (state.coverBmp != null) {
                                Image(
                                    state.coverBmp!!.asImageBitmap(), contentDescription = "封面",
                                    modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop
                                )
                            } else {
                                Text(
                                    if (state.coverBlack) "封面为纯色图" else "封面加载中",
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
                        if (state.showDetail) "收起详情" else "查看作品详情",
                        fontSize = 13.sp, color = Primary,
                        modifier = Modifier.clickable { state.showDetail = !state.showDetail }
                    )
                    if (state.showDetail) {
                        Text("完整标题：${p.title}", fontSize = 12.sp, color = Muted)
                        Text("原始链接：${p.url}", fontSize = 12.sp, color = Muted)
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("可下载资源", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Ink)
                    Text("同类资源已合并，请先选择版本再预览或下载", fontSize = 12.sp, color = Muted)
                }

                for (kind in Kind.entries) {
                    val group = p.items.filter { it.kind == kind }
                    if (group.isEmpty()) continue
                    val previewTarget = group.firstOrNull { it.id in state.selected && it.previewUrl != null }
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
                                        state.selected =
                                            if (item.id in state.selected) state.selected - item.id
                                            else state.selected + item.id
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = item.id in state.selected,
                                    onCheckedChange = { on ->
                                        state.selected =
                                            if (on) state.selected + item.id else state.selected - item.id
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
                                val chosen = group.filter { it.id in state.selected }
                                    .ifEmpty { listOf(group.first { it.recommended || it == group.first() }) }
                                startDownloads(state, context, scope, chosen)
                            },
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

        if (state.parsed != null) {
            Surface(color = CardBg, shadowElevation = 6.dp) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("已选 ${state.selected.size} 项", fontSize = 14.sp, color = Ink)
                    Button(
                        onClick = {
                            startDownloads(
                                state, context, scope,
                                state.parsed!!.items.filter { it.id in state.selected }
                            )
                        },
                        enabled = state.selected.isNotEmpty(),
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(
                            if (anyDownloading) "继续下载所选" else "下载所选",
                            fontSize = 15.sp
                        )
                    }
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
            .setUserAgent(headers["User-Agent"] ?: MOBILE_UA)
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

/** 平台官方登录页（WebView）。主人自己扫码或输账号，APP 只在本机存 cookie。 */
@Composable
fun LoginScreen(state: AppState, def: PlatformDef) {
    val context = LocalContext.current
    var pageLoading by remember { mutableStateOf(true) }
    var detected by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    fun saveAndClose() {
        CookieManager.getInstance().flush()
        val count = CookieStore.saveFromWebView(context, def)
        state.refreshLoginStates(context)
        val loggedIn = state.loginStates[def.key] == true
        state.loginPlatform = null
        state.showSnack(
            when {
                loggedIn -> "${def.label}登录状态已保存到本机（$count 条 cookie），再解析试试"
                count > 0 -> "保存了 $count 条 cookie，但没检测到登录态，可能还没登录成功"
                else -> "没拿到 cookie，确认在页面里登录成功后再保存"
            }
        )
        if (loggedIn) state.failedPlatform = null
    }

    BackHandler { state.loginPlatform = null }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().background(CardBg).padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = { state.loginPlatform = null }) { Text("关闭") }
            Column(Modifier.weight(1f)) {
                Text("登录${def.label}", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                Text(def.loginHint, fontSize = 11.sp, color = Muted)
            }
            Button(
                onClick = { saveAndClose() },
                shape = RoundedCornerShape(12.dp)
            ) { Text("保存登录状态") }
        }
        if (detected) {
            Box(
                Modifier.fillMaxWidth().background(SuccessBg)
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Text(
                    "检测到已登录，点右上角保存登录状态",
                    fontSize = 13.sp, color = SuccessInk, fontWeight = FontWeight.Medium
                )
            }
        }
        if (pageLoading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Primary)
        AndroidView(
            factory = { ctx ->
                WebView(ctx).apply {
                    webViewRef = this
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.userAgentString = MOBILE_UA
                    settings.loadWithOverviewMode = true
                    settings.useWideViewPort = true
                    settings.setSupportZoom(true)
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    cm.setAcceptThirdPartyCookies(this, true)
                    webChromeClient = WebChromeClient()
                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                            pageLoading = true
                        }
                        override fun onPageFinished(view: WebView?, url: String?) {
                            pageLoading = false
                            CookieManager.getInstance().flush()
                            detected = CookieStore.webViewLooksLoggedIn(def)
                        }
                    }
                    loadUrl(def.loginUrl)
                }
            },
            modifier = Modifier.fillMaxSize()
        )
    }
    DisposableEffect(Unit) {
        onDispose { webViewRef?.destroy() }
    }
}

@Composable
fun HistoryTab(state: AppState, scope: CoroutineScope) {
    val context = LocalContext.current
    var files by remember { mutableStateOf(listDownloads()) }
    var renameTarget by remember { mutableStateOf<File?>(null) }
    var deleteTarget by remember { mutableStateOf<File?>(null) }
    var msg by remember { mutableStateOf("") }

    // 每次进这一页、或有任务完成时刷新文件列表
    LaunchedEffect(state.filesVersion) { files = listDownloads() }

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
        Modifier.fillMaxSize()
            .padding(horizontal = 16.dp)
            .padding(top = 6.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("下载管理", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Ink)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Download/抓链接 · ${files.size} 个文件",
                fontSize = 13.sp, color = Muted, modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = { files = listDownloads() },
                shape = RoundedCornerShape(12.dp)
            ) { Text("刷新") }
        }
        if (msg.isNotBlank()) Text(msg, fontSize = 13.sp, color = Ink)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (state.tasks.isNotEmpty()) {
                item {
                    Text("下载任务", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                }
                items(state.tasks, key = { it.id }) { task -> TaskCard(state, task, scope) }
                item {
                    Text("已下载文件", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                }
            }
            if (files.isEmpty()) {
                item {
                    SectionCard {
                        Text("还没有下载", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                        Text(
                            "去链接提取粘贴一条分享链接，解析后勾选版本下载，文件会保存在 Download/抓链接，点开就能在 APP 里播放。",
                            fontSize = 12.sp, lineHeight = 18.sp, color = Muted
                        )
                    }
                }
            }
            items(files, key = { it.absolutePath }) { f ->
                Card(
                    Modifier.fillMaxWidth().clickable { state.viewing = f },
                    shape = RoundedCornerShape(18.dp),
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
                                    SimpleDateFormat("MM-dd HH:mm", Locale.US)
                                        .format(Date(f.lastModified())) +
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
fun SettingsTab(state: AppState) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { state.refreshLoginStates(context) }
    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 6.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("设置", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Ink)

        SectionCard {
            Text("平台登录", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Ink)
            Text(
                "登录后能提取需要登录的内容。登录在平台官方页面完成，cookie 只存在本机 APP 私有目录，只传给本机解析引擎，不上传任何服务器。退出即清除本机 cookie。",
                fontSize = 12.sp, lineHeight = 18.sp, color = Muted
            )
            PLATFORMS.forEachIndexed { i, def ->
                val loggedIn = state.loginStates[def.key] == true
                Row(
                    Modifier.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(def.label, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Ink)
                        Text(
                            if (loggedIn) "已登录" else "未登录",
                            fontSize = 12.sp,
                            color = if (loggedIn) SuccessInk else Muted
                        )
                    }
                    if (loggedIn) {
                        TextButton(onClick = {
                            CookieStore.clear(context, def)
                            state.refreshLoginStates(context)
                            state.showSnack("已退出${def.label}，本机 cookie 已清除")
                        }) { Text("退出") }
                    }
                    OutlinedButton(
                        onClick = { state.loginPlatform = def },
                        shape = RoundedCornerShape(12.dp)
                    ) { Text(if (loggedIn) "重新登录" else "登录") }
                }
                if (i < PLATFORMS.lastIndex) HorizontalDivider(color = Color(0xFFECEEF5))
            }
        }

        SectionCard {
            Text("下载速度", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Ink)
            Text(
                "并发连接数，越大越快，网络差时调小。分片视频和单文件直链都按这个数并行下载。",
                fontSize = 12.sp, lineHeight = 18.sp, color = Muted
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(4, 8, 16).forEach { n ->
                    FilterChip(
                        selected = state.downloadThreads == n,
                        onClick = {
                            state.downloadThreads = n
                            context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                                .edit().putInt("download_threads", n).apply()
                            state.showSnack("下载并发已设为 $n")
                        },
                        label = { Text("$n 线程") }
                    )
                }
            }
        }

        SectionCard {
            Text("下载目录", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink)
            Text(downloadDir().absolutePath, fontSize = 13.sp, color = Muted)
        }
        SectionCard {
            Text("解析引擎", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink)
            Text(
                when {
                    state.engineReady -> "yt-dlp 已就绪，本地解析，不经第三方服务器"
                    state.engineError.isNotBlank() -> "引擎初始化失败：${state.engineError}"
                    else -> "引擎初始化中…"
                },
                fontSize = 13.sp, color = Muted
            )
        }
        SectionCard {
            Text("关于", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ink)
            Text(
                "抓链接 1.0.6 · 粘贴分享链接，提取视频、图片和音频。未登录能提的直接提，需要登录的内容登录对应平台后提取。仅供个人保存自己有权访问的内容。",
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
            Image(
                bmp!!.asImageBitmap(), contentDescription = null,
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop
            )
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
            Text(
                file.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f), color = Ink
            )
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
                        Image(
                            it.asImageBitmap(), contentDescription = file.name,
                            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit
                        )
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
            else -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("这个格式 APP 里打不开，去文件管理器里打开", color = Muted)
                }
            }
        }
    }
}
