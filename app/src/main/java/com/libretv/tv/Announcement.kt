package com.libretv.tv.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 内置图的地址前缀：`builtin:wechat` 指 APK 里打包的那张公众号二维码。
 *
 * 为什么需要它：远程公告里的图要经 GitHub 镜像下载，国内盒子经常十几秒都拉不下来，
 * 弹窗右侧就一直空着 —— 可这张二维码本来就在 APK 里（「反馈与交流」弹窗一直在用）。
 * 所以公告里只要写的是这张图，一律走本地，一个网络请求都不发。
 */
const val BUILTIN_IMAGE_PREFIX = "builtin:"

/**
 * 文件名 → 内置图名。
 *
 * 公告文件现在写的是 `"image": "wechat-qr.png"`（相对路径），保持这个写法不动：
 * 老版本 App 不认识 `builtin:`，改了反而让它们拿到一个坏地址。
 * 新版本按文件名认出这张图，就地换成打包好的那份。以后加新图在这儿补一行。
 */
internal val BUILTIN_BY_FILE = mapOf(
    "wechat-qr.png" to "wechat",
    "wechat_qr.png" to "wechat"
)

/**
 * 一条公告，[level] 决定文字颜色：info / warn / danger
 *
 * [id] 对应 notice.json 里的 `id`，是「这条确认过没有」的唯一凭据；
 * [popup] 为 true 的是重要公告（版本更新之类），App 一启动就弹窗，
 * 点「我知道了」之后同一个 id 不再弹，换新 id 才会重新弹；
 * [title] 只在弹窗顶上当标题用，留空就显示「重要公告」；
 * [image] 是弹窗右侧那张图（公众号二维码之类）。解析时要么补成完整地址，
 * 要么变成 `builtin:xxx`（走 APK 内置图、不联网），空就是没图。
 */
data class Announcement(
    val text: String,
    val level: String,
    val id: String = "",
    val title: String = "",
    val popup: Boolean = false,
    val image: String = ""
) {
    /**
     * 已读记录用的键。
     *
     * 有 id 就用 id；万一条目忘了写 id，退回文本哈希 —— 内容一改哈希就变，
     * 正好符合「公告改了就该重新弹」的直觉，不用逼着文件里每条都补 id。
     */
    val ackKey: String
        get() = id.ifBlank { "auto-" + Integer.toHexString(text.hashCode()) }
}

/**
 * 远程公告。
 *
 * 内容放在公开仓库的 `notice.json` 里，改一句保存，App 重开就变。
 * 拉到的原文存本地，断网时照样显示上次的内容；拉失败静默跳过，绝不弹 toast 打断播放。
 */
object AnnouncementStore {

    /**
     * 同一份 notice.json 的多个镜像，**同时**请求，谁先给出有效内容用谁。
     *
     * GitHub 裸域名国内连不上，只能走加速镜像和 jsDelivr 的 CDN；
     * 四个源并发，挂一两个也不影响。以后有了国内直连地址（Gitee / 对象存储 / 自己的服务器），
     * 直接加在第一位即可，其余不用动。
     */
    private val MIRRORS = listOf(
        "https://ghfast.top/https://raw.githubusercontent.com/wgsjjj/libretv-notice/main/notice.json",
        "https://gh-proxy.com/https://raw.githubusercontent.com/wgsjjj/libretv-notice/main/notice.json",
        "https://cdn.jsdelivr.net/gh/wgsjjj/libretv-notice@main/notice.json",
        "https://fastly.jsdelivr.net/gh/wgsjjj/libretv-notice@main/notice.json"
    )

    private const val SP = "libretv_notice"
    private const val KEY_RAW = "raw"
    private const val KEY_TIME = "time"

    /** 上次出结果的那个镜像的目录前缀，用来把 `image` 里的相对路径补全 */
    private const val KEY_BASE = "base"

    /** 已经点过「我知道了」的公告 key，用 StringSet 存在同一份 prefs 里 */
    private const val KEY_ACKED = "acked"

    /** 账本最多留这么多条，公告发得再勤 prefs 也不会一直涨 */
    private const val MAX_ACKED = 60

    /** 30 分钟内不重复拉，避免回首页就发请求 */
    private const val REFRESH_MS = 30 * 60 * 1000L

    /** 单条普通公告最多这么长，太长的多半是配错了 */
    private const val MAX_LEN = 200

    /** 重要公告要能写清楚更新内容，放宽到 600 字 */
    private const val MAX_POPUP_LEN = 600

    private val LEVELS = setOf("info", "warn", "danger")

    /**
     * 公告专用 client，超时故意调短。
     *
     * 主 client 是给站点用的 10s/15s，一个镜像卡住就会拖住整条链路；
     * 这里 4s 连不上就换下一个，反正四个源是并发跑的。
     */
    private val client = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    /** 新装、从没成功拉过时显示这条：保证公告栏不是一片空白，也顺便验证界面正常 */
    private val FALLBACK = listOf(
        Announcement("欢迎使用 WBOX。直播源和点播源都不内置，请先在「设置」里导入 txt 清单。", "info")
    )

    @Volatile
    var items: List<Announcement> = emptyList()
        private set

    /** 一份解析好的公告文件：条目 + 文件里自带的 updated 时间戳 */
    private data class Doc(val items: List<Announcement>, val updatedAt: Long)

    /**
     * 只读本地缓存，不发网络请求。启动时先用它把公告栏显示出来
     */
    fun loadCached(context: Context): List<Announcement> {
        val p = prefs(context)
        val raw = p.getString(KEY_RAW, null)
        // 缓存里存的是原文，图片的相对路径得用「上次出结果的那个镜像」才补得全
        val base = p.getString(KEY_BASE, null) ?: baseOf(MIRRORS[0])
        // 没有任何缓存 = 新装还没拉成功过，给一条兜底，别让公告栏空着
        items = if (raw == null) FALLBACK else parse(raw, base)?.items.orEmpty()
        return items
    }

    /**
     * 拉远程公告。30 分钟内重复调用直接返回缓存，[force] 为 true 时强制拉。
     * 永远不抛异常：全部镜像都失败就沿用上一次的内容。
     */
    suspend fun refresh(context: Context, force: Boolean = false): List<Announcement> {
        val p = prefs(context)
        val last = p.getLong(KEY_TIME, 0L)
        if (!force && last > 0 && System.currentTimeMillis() - last < REFRESH_MS) {
            return if (items.isEmpty()) loadCached(context) else items
        }
        return withContext(Dispatchers.IO) {
            // 并发拉所有镜像；awaitAll 最多等一个超时周期(6s)，不会一个接一个地耗
            val results = coroutineScope {
                MIRRORS.map { url ->
                    async {
                        val raw = fetch(url) ?: return@async null
                        val parsed = parse(raw, baseOf(url)) ?: return@async null
                        Triple(url, raw, parsed)
                    }
                }.awaitAll()
            }
            // 四个镜像的 CDN 缓存刷新节奏不一样，常常是「排在前面的镜像返回了三天前的旧内容」。
            // 所以不按顺序取第一个成功的，而是按文件里的 updated 挑最新的那份 ——
            // 否则新公告会被旧缓存挡死，永远弹不出来。
            val winner = results.filterNotNull().maxByOrNull { it.third.updatedAt }
            if (winner != null) {
                p.edit()
                    .putString(KEY_RAW, winner.second)
                    .putString(KEY_BASE, baseOf(winner.first))
                    .putLong(KEY_TIME, System.currentTimeMillis())
                    .apply()
                items = winner.third.items
                val popupCount = winner.third.items.count { it.popup }
                DebugLog.log(
                    "公告已更新：${winner.third.items.size} 条（重要 $popupCount）" +
                        " ← ${winner.first.substringAfter("://").take(20)}"
                )
                winner.third.items
            } else {
                DebugLog.log("公告全部镜像拉取失败，沿用上次缓存")
                if (items.isEmpty()) loadCached(context) else items
            }
        }
    }

    /** 已经点过「我知道了」的那些 key */
    private fun ackedKeys(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_ACKED, null)?.toSet().orEmpty()

    /**
     * 这次启动该弹哪几条：标了 popup 且还没确认过的。
     *
     * 只看传进来的列表，不自己发请求 —— 断网时用本地缓存也照样能弹
     * （上次拉到的公告可能还没确认就关掉了 App）。
     */
    fun pendingPopups(context: Context, list: List<Announcement>): List<Announcement> {
        if (list.isEmpty()) return emptyList()
        val acked = ackedKeys(context)
        return list.filter { it.popup && it.ackKey !in acked }
    }

    /**
     * 用户点了「我知道了」：记进账本，之后同样的 id 不再弹。
     *
     * 一次性把这次弹过的全部记掉 —— 多条重要公告是合在一个弹窗里看的，
     * 分条记会让人以为还有没看完的。
     */
    fun markAcked(context: Context, keys: Collection<String>) {
        if (keys.isEmpty()) return
        val p = prefs(context)
        // getStringSet 返回的集合不保证可变，先拷一份
        val cur = (p.getStringSet(KEY_ACKED, null) ?: emptySet<String>()).toMutableSet()
        cur.addAll(keys)
        val keep = if (cur.size > MAX_ACKED) cur.toList().takeLast(MAX_ACKED).toSet() else cur
        p.edit().putStringSet(KEY_ACKED, keep).apply()
        DebugLog.log("重要公告已确认：${keys.joinToString()}")
    }

    /** 单个镜像的单次请求，失败返回 null（异常不外抛，交给上层换源） */
    private fun fetch(url: String): String? {
        val t0 = System.currentTimeMillis()
        return try {
            client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                DebugLog.net(url, resp.code, System.currentTimeMillis() - t0)
                if (resp.isSuccessful) resp.body?.string() else null
            }
        } catch (e: Exception) {
            DebugLog.netFail(url, e, System.currentTimeMillis() - t0)
            null
        }
    }

    /**
     * 解析。返回 null 表示这份内容不可用（格式错），调用方保留旧数据；
     * 单条写错只丢那一条，不影响整份公告。
     *
     * [base] 是这份内容来自哪个目录（`.../main/`），用来把 `image` 的相对路径补全 ——
     * 公告文件放在 GitHub 上，图片跟着放同一目录，哪个镜像拉到了公告，图片就从哪个镜像取，
     * 不用在文件里写死一条国内可能连不上的地址。
     */
    private fun parse(raw: String, base: String): Doc? {
        return try {
            val obj = JSONObject(raw)
            // updated 是挑「哪份镜像更新」的依据，写错格式就当 0（不会因此丢掉内容）
            val updatedAt = parseTime(obj.optString("updated", ""))
            // 关掉公告时返回空列表（不是 null，空是有效结果，要覆盖旧内容）
            if (!obj.optBoolean("enabled", true)) return Doc(emptyList(), updatedAt)
            val arr = obj.optJSONArray("items") ?: return Doc(emptyList(), updatedAt)
            val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            val list = ArrayList<Announcement>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val popup = o.optBoolean("popup", false)
                // 重要公告是给人站着读完的，保留换行、放宽长度；
                // 普通公告要挤在顶栏一行里滚动，换行压成空格
                val text = o.optString("text", "")
                    .replace("\r", "")
                    .let { if (popup) it.trim() else it.replace("\n", " ").trim() }
                    .take(if (popup) MAX_POPUP_LEN else MAX_LEN)
                if (text.isEmpty()) continue
                // 带 until 的公告过期后自动下架，不用再回去改文件
                val until = o.optString("until", "")
                if (until.length >= 10 && until.take(10) < today) continue
                val level = o.optString("level", "info").lowercase(Locale.US)
                list.add(
                    Announcement(
                        text = text,
                        level = if (level in LEVELS) level else "info",
                        id = o.optString("id", "").trim().take(48),
                        title = o.optString("title", "").trim().take(20),
                        popup = popup,
                        image = resolveImage(o.optString("image", "").trim(), base)
                    )
                )
            }
            Doc(list, updatedAt)
        } catch (e: Exception) {
            DebugLog.log("公告解析失败：${e.javaClass.simpleName}")
            null
        }
    }

    /**
     * 镜像地址 → 同目录前缀。四个镜像的后半段是同一套结构，
     * 所以 `.../main/notice.json` 换成 `.../main/xxx.png` 都能取到。
     */
    private fun baseOf(url: String): String = url.substringBeforeLast('/', "") + "/"

    /**
     * `image` 允许三种写法：
     *  - 完整 http(s) 地址（任意图床）
     *  - 只写文件名（跟着公告文件同目录）；其中公众号二维码会被换成 APK 内置的那张
     *  - `builtin:wechat`（显式指定内置图，新写法，推荐）
     * 空着就是这条没图。
     */
    private fun resolveImage(v: String, base: String): String {
        if (v.isEmpty()) return ""
        // 已经写了内置前缀的直接透传，别再补成网络地址
        if (v.startsWith(BUILTIN_IMAGE_PREFIX, true)) {
            return (BUILTIN_IMAGE_PREFIX + v.substring(BUILTIN_IMAGE_PREFIX.length).lowercase(Locale.US)).take(300)
        }
        // 老写法（公告文件里就是 wechat-qr.png）也要落到内置图：
        // 这张码打包在 APK 里，再去镜像排队纯属白等，而且经常等不出来
        val file = v.substringAfterLast('/').substringBefore('?').substringBefore('#').lowercase(Locale.US)
        BUILTIN_BY_FILE[file]?.let { return BUILTIN_IMAGE_PREFIX + it }
        return (if (v.startsWith("http://", true) || v.startsWith("https://", true)) v else base + v).take(300)
    }

    /**
     * 解析 `updated` 字段。每次新建 formatter ——
     * 四个镜像是在不同协程里并发解析的，SimpleDateFormat 不是线程安全的。
     */
    private fun parseTime(s: String): Long = try {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).parse(s)?.time ?: 0L
    } catch (e: Exception) {
        0L
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(SP, Context.MODE_PRIVATE)
}
