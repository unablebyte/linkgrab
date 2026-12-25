package cc.lucklin.linkgrab

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Environment
import android.webkit.CookieManager
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

fun extractUrl(text: String): String {
    val m = Regex("""https?://[^\s，。；、）)】"']+""").find(text)
    return m?.value?.trimEnd('.', ',') ?: text.trim()
}

data class PlatformDef(
    val key: String,
    val label: String,
    val matchers: List<String>,
    val loginUrl: String,
    val cookieUrls: List<String>,
    val domains: List<String>,
    val loginCookieNames: List<String>,
    val loginHint: String
)

val PLATFORMS = listOf(
    PlatformDef(
        "douyin", "抖音", listOf("douyin.com", "iesdouyin.com"),
        "https://www.douyin.com/",
        listOf("https://www.douyin.com", "https://douyin.com", "https://sso.douyin.com"),
        listOf(".douyin.com", "www.douyin.com", ".iesdouyin.com"),
        listOf("sessionid", "sessionid_ss", "sid_tt"),
        "打开后点右上角登录，扫码或短信登录"
    ),
    PlatformDef(
        "bilibili", "B站", listOf("bilibili.com", "b23.tv"),
        "https://passport.bilibili.com/login",
        listOf("https://www.bilibili.com", "https://bilibili.com", "https://passport.bilibili.com"),
        listOf(".bilibili.com", "www.bilibili.com"),
        listOf("SESSDATA"),
        "扫码或账号密码登录"
    ),
    PlatformDef(
        "xiaohongshu", "小红书", listOf("xiaohongshu.com", "xhslink.com"),
        "https://www.xiaohongshu.com/explore",
        listOf("https://www.xiaohongshu.com", "https://xiaohongshu.com"),
        listOf(".xiaohongshu.com", "www.xiaohongshu.com"),
        listOf("web_session", "webId"),
        "打开后点登录，扫码或短信登录"
    ),
    PlatformDef(
        "x", "X / Twitter", listOf("x.com", "twitter.com"),
        "https://x.com/i/flow/login",
        listOf("https://x.com", "https://twitter.com"),
        listOf(".x.com", "x.com", ".twitter.com"),
        listOf("auth_token"),
        "账号密码登录，可能要过验证"
    ),
    PlatformDef(
        "youtube", "YouTube", listOf("youtube.com", "youtu.be"),
        "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fwww.youtube.com%2F",
        listOf("https://www.youtube.com", "https://youtube.com", "https://accounts.google.com"),
        listOf(".youtube.com", "www.youtube.com", ".google.com"),
        listOf("SID", "__Secure-3PSID", "LOGIN_INFO"),
        "Google 有时会拦内置浏览器登录，被拦就先跳过"
    ),
    PlatformDef(
        "kuaishou", "快手", listOf("kuaishou.com", "gifshow.com"),
        "https://www.kuaishou.com/",
        listOf("https://www.kuaishou.com", "https://kuaishou.com"),
        listOf(".kuaishou.com", "www.kuaishou.com"),
        listOf("passToken", "userId"),
        "打开后点登录，扫码登录"
    ),
    PlatformDef(
        "weibo", "微博", listOf("weibo.com", "weibo.cn"),
        "https://passport.weibo.com/sso/signin",
        listOf("https://weibo.com", "https://passport.weibo.com"),
        listOf(".weibo.com", "weibo.com", ".weibo.cn"),
        listOf("SUB", "SUBP"),
        "扫码或账号密码登录"
    ),
    PlatformDef(
        "instagram", "Instagram", listOf("instagram.com"),
        "https://www.instagram.com/accounts/login/",
        listOf("https://www.instagram.com", "https://instagram.com"),
        listOf(".instagram.com", "www.instagram.com"),
        listOf("sessionid"),
        "账号密码登录"
    ),
    PlatformDef(
        "tiktok", "TikTok", listOf("tiktok.com"),
        "https://www.tiktok.com/login",
        listOf("https://www.tiktok.com", "https://tiktok.com"),
        listOf(".tiktok.com", "www.tiktok.com"),
        listOf("sessionid", "sid_tt"),
        "扫码或账号密码登录"
    )
)

fun platformDefOf(url: String): PlatformDef? =
    PLATFORMS.firstOrNull { def -> def.matchers.any { it in url } }

fun platformOf(url: String): String =
    platformDefOf(url)?.label ?: if (url.isBlank()) "" else "其他站点"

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

/** 登录 cookie 本地存储：只写 APP 私有目录，只传给本机 yt-dlp，不出手机。 */
object CookieStore {
    private fun dir(context: Context) = File(context.filesDir, "cookies").apply { mkdirs() }
    fun file(context: Context, def: PlatformDef) = File(dir(context), "${def.key}.txt")

    fun cookieFileFor(context: Context, url: String): File? {
        val def = platformDefOf(url) ?: return null
        val f = file(context, def)
        return if (f.exists() && f.length() > 0) f else null
    }

    fun isLoggedIn(context: Context, def: PlatformDef): Boolean {
        val f = file(context, def)
        if (!f.exists()) return false
        val text = runCatching { f.readText() }.getOrDefault("")
        return def.loginCookieNames.any { name ->
            text.lineSequence().any { line ->
                val parts = line.split("\t")
                parts.size >= 7 && parts[5] == name && parts[6].isNotBlank()
            }
        }
    }

    /** 从 WebView 的 CookieManager 收集该平台 cookie，写成 yt-dlp 认的 Netscape 格式。返回保存条数。 */
    fun saveFromWebView(context: Context, def: PlatformDef): Int {
        val cm = CookieManager.getInstance()
        cm.flush()
        val pairs = linkedMapOf<String, String>()
        for (u in def.cookieUrls) {
            val raw = cm.getCookie(u) ?: continue
            raw.split(";").forEach { part ->
                val kv = part.trim().split("=", limit = 2)
                if (kv.size == 2 && kv[0].isNotBlank() && kv[1].isNotBlank()) {
                    pairs[kv[0]] = kv[1]
                }
            }
        }
        if (pairs.isEmpty()) return 0
        val expiry = 1893456000L // 2030-01-01，真实过期以平台服务端为准
        val sb = StringBuilder("# Netscape HTTP Cookie File\n")
        for (domain in def.domains) {
            val includeSub = if (domain.startsWith(".")) "TRUE" else "FALSE"
            for ((name, value) in pairs) {
                sb.append("$domain\t$includeSub\t/\tTRUE\t$expiry\t$name\t$value\n")
            }
        }
        file(context, def).writeText(sb.toString())
        return pairs.size
    }

    /** WebView 里当前是否已出现登录 cookie（保存前提示用）。 */
    fun webViewLooksLoggedIn(def: PlatformDef): Boolean {
        val cm = CookieManager.getInstance()
        for (u in def.cookieUrls) {
            val raw = cm.getCookie(u) ?: continue
            val names = raw.split(";").map { it.trim().substringBefore("=") }
            if (def.loginCookieNames.any { it in names }) return true
        }
        return false
    }

    fun clear(context: Context, def: PlatformDef) {
        val f = file(context, def)
        val names = if (f.exists()) {
            runCatching {
                f.readLines().mapNotNull { line ->
                    val p = line.split("\t")
                    if (p.size >= 7) p[5] else null
                }.toSet()
            }.getOrDefault(emptySet())
        } else emptySet()
        f.delete()
        // 把 WebView 里该平台的 cookie 一并过期掉，不动其他平台
        val cm = CookieManager.getInstance()
        val allNames = names + def.loginCookieNames
        for (domain in def.domains) {
            val host = domain.removePrefix(".")
            for (name in allNames) {
                cm.setCookie(
                    "https://$host",
                    "$name=; Domain=$domain; Path=/; Expires=Thu, 01 Jan 1970 00:00:00 GMT"
                )
            }
        }
        cm.flush()
    }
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
    val tbr = f.optDouble("tbr", 0.0)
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

    if (bestAudio != null) {
        val fid = bestAudio.optString("format_id")
        items += ResItem(
            id = "audio", kind = Kind.AUDIO,
            title = "音频 · 最佳音轨 · 输出 M4A",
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
            title = "音频 · 从视频提取 · 输出 M4A",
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

/** 把 yt-dlp 的英文报错翻成人话，并判断是不是登录问题。 */
data class FriendlyError(val message: String, val needsLogin: Boolean)

fun friendlyError(raw: String?, platformLabel: String, loggedIn: Boolean): FriendlyError {
    val text = (raw ?: "").lowercase()
    val loginLike = listOf(
        "login", "sign in", "sign-in", "cookies", "authentication",
        "private", "age-restricted", "age restricted", "members-only",
        "not available", "403", "forbidden", "fresh cookies"
    ).any { it in text }
    val msg = when {
        "unsupported url" in text -> "这个链接暂时不支持提取，换一条作品链接试试"
        "video unavailable" in text || "has been removed" in text -> "作品不存在或已被删除"
        "private" in text -> "这是私密内容，需要登录对应账号后才能提取"
        loginLike && !loggedIn -> "解析失败，这个内容可能需要登录${platformLabel}后才能提取"
        loginLike && loggedIn -> "解析失败，登录状态可能已过期，去设置里重新登录${platformLabel}再试"
        "timed out" in text || "timeout" in text || "connection" in text ->
            "网络超时，检查网络或代理后再试"
        "drm" in text -> "这个内容带 DRM 保护，提取不了"
        else -> "解析失败：" + (raw ?: "未知错误").replace(Regex("\\s+"), " ").take(160)
    }
    return FriendlyError(msg, loginLike)
}

fun downloadDir(): File = File(
    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "抓链接"
).apply { mkdirs() }

fun listDownloads(): List<File> =
    downloadDir().listFiles()?.filter { it.isFile && !it.name.endsWith(".part") }
        ?.sortedByDescending { it.lastModified() } ?: emptyList()

fun sanitize(name: String): String =
    name.replace(Regex("""[\\/:*?"<>|]"""), "_").trim().take(60).ifBlank { "未命名" }

const val MOBILE_UA =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

/** 直链下载（封面/图片），带进度回调和取消检查。 */
fun downloadDirect(
    url: String,
    out: File,
    cookieHeader: String?,
    isCancelled: () -> Boolean,
    onProgress: (Float, String) -> Unit
) {
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.setRequestProperty("User-Agent", MOBILE_UA)
    if (!cookieHeader.isNullOrBlank()) conn.setRequestProperty("Cookie", cookieHeader)
    conn.connectTimeout = 20000; conn.readTimeout = 60000
    conn.instanceFollowRedirects = true
    val total = conn.contentLengthLong
    var done = 0L
    val start = System.currentTimeMillis()
    conn.inputStream.use { input ->
        out.outputStream().use { output ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                if (isCancelled()) throw InterruptedException("已取消")
                val n = input.read(buf)
                if (n < 0) break
                output.write(buf, 0, n)
                done += n
                val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1)
                val speed = done * 1000 / elapsed
                val pct = if (total > 0) done.toFloat() / total else -1f
                onProgress(pct, "${fmtSize(done)} · ${fmtSize(speed)}/s")
            }
        }
    }
}

/** 服务器不支持分段下载时抛这个，调用方回退 yt-dlp 单连接。 */
class RangeUnsupportedException(message: String) : Exception(message)

/**
 * 多连接分段下载单文件直链（如 X 的 mp4）：yt-dlp 对这类文件只有单连接，
 * 这里开多条 Range 连接并行拉，写同一个 .part 文件，最后改名。
 * 不支持 Range 或校验不过就抛异常，调用方回退 yt-dlp，不留坏文件。
 */
fun downloadRanged(
    url: String,
    out: File,
    headers: Map<String, String>,
    cookieHeader: String?,
    threads: Int,
    isCancelled: () -> Boolean,
    onProgress: (Float, String) -> Unit
) {
    fun open(range: String?): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", headers["User-Agent"] ?: MOBILE_UA)
        headers.forEach { (k, v) ->
            if (!k.equals("User-Agent", ignoreCase = true)) conn.setRequestProperty(k, v)
        }
        if (!cookieHeader.isNullOrBlank()) conn.setRequestProperty("Cookie", cookieHeader)
        if (range != null) conn.setRequestProperty("Range", range)
        conn.connectTimeout = 20000; conn.readTimeout = 60000
        conn.instanceFollowRedirects = true
        return conn
    }

    // 先探一字节，确认支持 Range 并拿到总大小
    val probe = open("bytes=0-0")
    val probeCode = probe.responseCode
    val contentRange = probe.getHeaderField("Content-Range") ?: ""
    probe.disconnect()
    val total = contentRange.substringAfterLast('/', "").toLongOrNull() ?: -1L
    if (probeCode != 206 || total <= 0) {
        throw RangeUnsupportedException("服务器不支持分段下载（HTTP $probeCode）")
    }
    if (isCancelled()) throw InterruptedException("已取消")

    val part = File(out.parentFile, out.name + ".part")
    part.delete()
    RandomAccessFile(part, "rw").use { it.setLength(total) }

    val nThreads = threads.coerceIn(1, 16)
    val chunk = (total + nThreads - 1) / nThreads
    val done = AtomicLong(0)
    val failure = AtomicReference<Exception?>(null)
    val start = System.currentTimeMillis()
    val lastReport = AtomicLong(0)

    fun report() {
        val now = System.currentTimeMillis()
        val prev = lastReport.get()
        if (now - prev < 200 && done.get() < total) return
        if (!lastReport.compareAndSet(prev, now)) return
        val d = done.get()
        val elapsed = (now - start).coerceAtLeast(1)
        val speed = d * 1000 / elapsed
        val eta = if (speed > 0) (total - d) / speed else 0
        onProgress(
            (d.toFloat() / total).coerceIn(0f, 1f),
            "${(d * 100 / total)}% · ${fmtSize(speed)}/s · 剩 ${fmtDur(eta)} · 共 ${fmtSize(total)}"
        )
    }

    val pool = Executors.newFixedThreadPool(nThreads)
    try {
        val futures = (0 until nThreads).map { i ->
            pool.submit<Unit> {
                val segStart = i * chunk
                val segEnd = minOf(segStart + chunk, total) - 1
                if (segStart > segEnd) return@submit
                var attempt = 0
                var segWritten = 0L
                while (true) {
                    try {
                        if (isCancelled()) throw InterruptedException("已取消")
                        val conn = open("bytes=$segStart-$segEnd")
                        if (conn.responseCode != 206) {
                            conn.disconnect()
                            throw RangeUnsupportedException("分段请求被拒（HTTP ${conn.responseCode}）")
                        }
                        RandomAccessFile(part, "rw").use { raf ->
                            raf.seek(segStart)
                            conn.inputStream.use { input ->
                                val buf = ByteArray(128 * 1024)
                                segWritten = 0L
                                while (true) {
                                    if (isCancelled()) throw InterruptedException("已取消")
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    raf.write(buf, 0, n)
                                    segWritten += n
                                    done.addAndGet(n.toLong())
                                    report()
                                }
                                if (segWritten != segEnd - segStart + 1) {
                                    throw IllegalStateException("分段长度不对：$segWritten")
                                }
                            }
                        }
                        break
                    } catch (e: InterruptedException) {
                        failure.compareAndSet(null, e); break
                    } catch (e: RangeUnsupportedException) {
                        failure.compareAndSet(null, e); break
                    } catch (e: Exception) {
                        // 重试前把本段已计入的进度扣回，避免百分比虚高
                        done.addAndGet(-segWritten); segWritten = 0L
                        attempt++
                        if (attempt >= 3 || isCancelled()) {
                            failure.compareAndSet(null, e); break
                        }
                        Thread.sleep(1000L * attempt)
                    }
                }
            }
        }
        futures.forEach { it.get() }
    } finally {
        pool.shutdownNow()
    }

    val err = failure.get()
    if (err != null || isCancelled()) {
        part.delete()
        throw err ?: InterruptedException("已取消")
    }
    if (part.length() != total) {
        part.delete()
        throw IllegalStateException("下载大小校验不过：${part.length()} / $total")
    }
    out.delete()
    if (!part.renameTo(out)) {
        part.copyTo(out, overwrite = true); part.delete()
    }
    onProgress(1f, "100% · 共 ${fmtSize(total)}")
}

suspend fun loadBitmap(url: String): Bitmap? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    runCatching {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", MOBILE_UA)
        conn.setRequestProperty("Referer", "https://x.com/")
        conn.connectTimeout = 15000; conn.readTimeout = 30000
        conn.instanceFollowRedirects = true
        conn.inputStream.use { BitmapFactory.decodeStream(it) }
    }.getOrNull()
}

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

/** 下载完成/失败系统通知，点开进下载管理页。 */
fun notifyDownload(context: Context, title: String, success: Boolean, detail: String) {
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    val channelId = "downloads"
    if (manager.getNotificationChannel(channelId) == null) {
        manager.createNotificationChannel(
            NotificationChannel(channelId, "下载通知", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }
    val intent = Intent(context, MainActivity::class.java).apply {
        putExtra("open_tab", 1)
        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
    val pending = PendingIntent.getActivity(
        context, abs(title.hashCode()), intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
    val notification = NotificationCompat.Builder(context, channelId)
        .setSmallIcon(android.R.drawable.stat_sys_download_done)
        .setContentTitle(if (success) "下载完成" else "下载失败")
        .setContentText("$title · $detail")
        .setStyle(NotificationCompat.BigTextStyle().bigText("$title\n$detail"))
        .setContentIntent(pending)
        .setAutoCancel(true)
        .build()
    runCatching { manager.notify(abs((title + detail).hashCode()), notification) }
}
