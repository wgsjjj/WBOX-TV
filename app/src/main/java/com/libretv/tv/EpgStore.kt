package com.libretv.tv.data

import android.content.Context
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * EPG 加载与查询。
 *
 * 1.x 时代只留「当前正在播」的一条，够播控条显示一行就完事；现在要按日期看全天节目单，
 * 所以改成保留**整段节目表**：频道名 -> 按时间排好的节目列表。
 *
 * 一份 XMLTV 一千多 KB、两万条节目，全留下在电视盒子上也就几 MB，可以接受；
 * 但只保留「昨天 ~ 后天」这个窗口，避免某些源塞几个月的历史把内存吃掉。
 */
object EpgStore {

    private const val CACHE_TTL_MS = 12 * 60 * 60 * 1000L

    /** 向前保留 1 天（昨天），向后保留 3 天（够看后天） */
    private const val KEEP_BEFORE_MS = 24 * 60 * 60 * 1000L
    private const val KEEP_AFTER_MS = 72 * 60 * 60 * 1000L

    /** 单个频道最多留这么多条，防止个别源吐出半年节目 */
    private const val MAX_PER_CHANNEL = 300

    /**
     * 同一时刻只允许一个 load 在跑。
     *
     * 播放页、直播列表、设置页都会各自触发一次加载。以前它们并发进来，同时改 table，
     * 更糟的是 parse 里原来共用一个 `SimpleDateFormat` —— 那是**非线程安全**的，
     * 并发解析会吐出莫明其妙的年份（2021 / 2024 / 2026 混在一起），
     * 表现就是节目单上日期乱跳：「11-08 周五」「09-14 周二」「12-20 周一」全来了。
     * 现在加载串行化，时间解析也改成手写、不再有共享可变对象。
     */
    private val loadLock = Mutex()

    @Volatile
    private var table: Map<String, List<EpgProgram>> = emptyMap()

    @Volatile
    private var loadedAt = 0L

    @Volatile
    var lastError: String = ""

    val isLoaded: Boolean get() = loadedAt > 0

    /** 已经拿到多少条节目，设置页用来告诉用户「这次抓到多少」 */
    val totalCount: Int get() = table.values.sumOf { it.size }

    /** 取某频道当前正在播的节目；匹配不到返回 null */
    fun currentProgram(channelName: String): EpgProgram? {
        val now = System.currentTimeMillis()
        return programsOf(channelName).firstOrNull { now >= it.startAt && now < it.stopAt }
    }

    /** 某频道的完整节目列表（按开始时间升序，可能包含昨天~后天） */
    fun programsOf(channelName: String): List<EpgProgram> {
        val key = keyOf(channelName) ?: return emptyList()
        return table[key].orEmpty()
    }

    /**
     * 某频道某一天的节目。
     *
     * @param dayStart 当天 00:00 的毫秒时间戳
     */
    fun programsOn(channelName: String, dayStart: Long): List<EpgProgram> {
        val dayEnd = dayStart + 24 * 60 * 60 * 1000L
        return programsOf(channelName).filter { it.stopAt > dayStart && it.startAt < dayEnd }
    }

    /** EPG 里都有哪些频道，用来判断某个台到底有没有节目单 */
    fun channels(): List<String> = table.keys.toList()

    fun hasEpg(channelName: String): Boolean = keyOf(channelName) != null

    /**
     * 频道名 -> 表里的 key。
     * 先按归一化名精确匹配；对不上再宽松一次（「CCTV1综合」vs「CCTV1」）。
     */
    private fun keyOf(channelName: String): String? {
        val t = table
        if (t.isEmpty()) return null
        val key = LiveExtras.normalizeChannelName(channelName)
        if (key.isEmpty()) return null
        if (t.containsKey(key)) return key
        return t.keys.firstOrNull { name ->
            name.length >= 2 && key.length >= 2 &&
                    (name.contains(key) || key.contains(name)) &&
                    kotlin.math.abs(name.length - key.length) <= 4
        }
    }

    /**
     * 拉取并解析 EPG。
     *
     * @param urls 可以是一行一个、逗号或分号分隔的多个地址；先配的源优先（同频道以第一个为准）
     * @param force 忽略缓存重新下载
     * @return 是否拿到可用数据
     */
    suspend fun load(
        context: Context,
        urls: String,
        force: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        loadLock.withLock {
        val list = urls.split('\n', '\r', ',', ';', '|', '｜')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            // 只写了域名（epg.51zmt.top:8000/e.xml）时补个 http://，省得漏协议整行失效
            .map {
                if (it.startsWith("http://", true) || it.startsWith("https://", true)) it
                else "http://$it"
            }
            // 主机名得带点，把「备注」「说明」这类杂行挡掉
            .filter { it.substringAfter("://").substringBefore("/").contains('.') }
            .distinct()
        if (list.isEmpty()) {
            lastError = "EPG 地址为空"
            return@withContext false
        }

        val now = System.currentTimeMillis()
        // 内存里有数据且是半小时内解析的，直接用
        if (!force && table.isNotEmpty() && now - loadedAt < 30 * 60 * 1000L) {
            return@withContext true
        }

        val merged = HashMap<String, List<EpgProgram>>()
        var anyOk = false
        var lastErr = ""

        list.forEachIndexed { index, url ->
            val cache = cacheFile(context, url)
            val fresh = cache.exists() && now - cache.lastModified() < CACHE_TTL_MS
            val xmlText = when {
                fresh && !force -> runCatching { cache.readText() }.getOrNull()
                else -> download(url)?.also { body -> runCatching { cache.writeText(body) } }
                    ?: runCatching { cache.takeIf { it.exists() }?.readText() }.getOrNull()
            }
            if (xmlText.isNullOrBlank()) {
                lastErr = if (list.size > 1) "第 ${index + 1} 个 EPG 拉取失败" else "EPG 下载失败"
                return@forEachIndexed
            }
            val parsed = runCatching { parse(xmlText, now) }.getOrNull()
            if (parsed.isNullOrEmpty()) {
                lastErr = if (list.size > 1) "第 ${index + 1} 个 EPG 解析不出节目" else "EPG 里没有节目"
                return@forEachIndexed
            }
            // EPG 里的频道名写法五花八门（epg.pw 是「CCTV-1 综合」，51zmt 是「CCTV1」），
            // 而 programsOf() 是按归一化名查表的。以前直接把原始名当 key 存，
            // 结果带后缀的频道永远匹配不上 —— 这正是 CCTV 有数据却显示没节目单的原因。
            // 统一在入库时归一化，同名的保留先配的源（多源时先配的优先）。
            parsed.forEach { (name, progs) ->
                val key = LiveExtras.normalizeChannelName(name)
                if (key.isBlank()) return@forEach
                // 同名频道在多源之间取「数据更全的那一份」：112114 只有当天，
                // epgpw 给到一周后，整份替换而不是混着拼，免得两份时间轴错位。
                val old = merged[key]
                if (old == null || progs.size > old.size) merged[key] = progs
            }
            anyOk = true
        }

        table = merged
        loadedAt = System.currentTimeMillis()
        lastError = if (anyOk) "" else lastErr.ifBlank { "EPG 里没有节目" }
        DebugLog.log(
            if (anyOk) "EPG 已更新：${merged.size} 个频道 / ${merged.values.sumOf { it.size }} 条节目（${list.size} 个源）"
            else "EPG 更新失败：$lastError"
        )
        merged.isNotEmpty()
        }
    }

    /** 每个源单独缓存，换地址不会互相覆盖。前缀带版本：解析规则改了就让老缓存自然失效 */
    private fun cacheFile(context: Context, url: String): File =
        File(context.filesDir, "epg2_" + url.hashCode().toUInt().toString(16) + ".xml")

    fun clear() {
        table = emptyMap()
        loadedAt = 0
    }

    private fun download(url: String): String? = try {
        val client = HttpClient.client.newBuilder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            .build()
        val req = Request.Builder().url(url).header("User-Agent", HttpClient.UA).build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val bytes = resp.body?.bytes() ?: return@use null
            decodeBody(bytes)
        }
    } catch (_: Exception) {
        null
    }

    /**
     * 静态 `.xml.gz` 是**文件本身**被压缩，不是 HTTP 的 Content-Encoding，
     * OkHttp 不会替我们解。按 gzip 魔数判断，兼容三种情况：
     *  - 真 gz（恩山 gitee 镜像）→ 解压；
     *  - 服务端声明了 Content-Encoding 已被 OkHttp 解开 → 这里看到的就是 XML，不重复解；
     *  - 51zmt 官方 `e.xml.gz` 名字带 gz 但吐的是纯 XML → 按文本读。
     * 以前一律 `body.string()`，遇到 gz 就是一坨乱码，解析结果自然为空。
     */
    private fun decodeBody(bytes: ByteArray): String? {
        val isGzip = bytes.size >= 2 &&
                bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()
        return runCatching {
            if (isGzip) {
                java.util.zip.GZIPInputStream(java.io.ByteArrayInputStream(bytes))
                    .bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else {
                String(bytes, Charsets.UTF_8)
            }
        }.getOrNull()
    }

    /**
     * 单遍流式解析。
     * XMLTV 的结构天然是「先所有 channel，再所有 programme」，所以边读 channel 建 id→名字，
     * 边读 programme 时就能按 id 找到名字，不用两遍扫描。
     *
     * 注意：公共 EPG 里经常有非法字符（未转义的 &、控制字符），严格的解析器读到一半就会抛异常。
     * 这里整段 try/catch，出错时把**已经解析到的部分**照样返回 —— 总比一条都用不上强。
     */
    private fun parse(xml: String, nowMs: Long): Map<String, List<EpgProgram>> {
        val idToName = HashMap<String, String>(1024)
        // 先按 channel id 各自收节目，最后再挑「同一个台用哪个 id 的那一份」
        val byId = HashMap<String, MutableList<EpgProgram>>(1024)
        val from = nowMs - KEEP_BEFORE_MS
        val to = nowMs + KEEP_AFTER_MS

        var channelId: String? = null
        var inDisplayName = false
        var progChannel: String? = null
        var progStart = 0L
        var progStop = 0L
        var progTitle = ""
        var inTitle = false

        fun flush() {
            val ch = progChannel ?: return
            // 只留窗口内的（昨天 ~ 后天之后都丢掉），时间不合法的一律跳过
            if (progTitle.isBlank() || progStart <= 0 || progStop <= progStart) return
            if (progStop <= from || progStart >= to) return
            val list = byId.getOrPut(ch) { ArrayList(64) }
            if (list.size < MAX_PER_CHANNEL) {
                list.add(EpgProgram(progTitle, progStart, progStop))
            }
        }

        try {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(xml.reader())

            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> when (parser.name) {
                        "channel" -> channelId = parser.getAttributeValue(null, "id")
                        "display-name" -> if (channelId != null) inDisplayName = true
                        "programme" -> {
                            progChannel = parser.getAttributeValue(null, "channel")
                            progStart = parseTime(parser.getAttributeValue(null, "start"))
                            progStop = parseTime(parser.getAttributeValue(null, "stop"))
                            progTitle = ""
                        }
                        "title" -> if (progChannel != null) inTitle = true
                    }

                    XmlPullParser.TEXT -> {
                        val text = parser.text?.trim().orEmpty()
                        if (text.isNotEmpty()) {
                            if (inDisplayName && channelId != null) {
                                // 一个 id 可能有多个 display-name（中英文），以第一个为准
                                idToName.putIfAbsent(channelId!!, text)
                                inDisplayName = false
                            } else if (inTitle && progTitle.isEmpty()) {
                                progTitle = text
                            }
                        }
                    }

                    XmlPullParser.END_TAG -> when (parser.name) {
                        "display-name" -> inDisplayName = false
                        "title" -> inTitle = false
                        "programme" -> {
                            flush()
                            progChannel = null
                        }
                    }
                }
                event = parser.next()
            }
        } catch (_: Exception) {
            // 半路遇到非法 XML：保留已解析的内容
        }

        /*
         * 归并：一个台名在 EPG 里经常挂着好几个 channel id。
         *
         *  - 合库的重复：epgpw 里「云南卫视」4 个 id（其中一个只有 33 条、另一个 216 条），
         *    全并进一个列表就是几百条重复 + 日期在两三周之间乱跳；
         *  - 画质分身：e9 的「CCTV1 / CCTV1标清 / CCTV1高清」是**三份一模一样**的数据。
         *
         * 以前无论哪个 id 都往同一个桶里塞，节目单自然就乱了。现在每个归一化台名
         * 只认「窗口内条数最多的那一个 id」，其余整份丢弃 —— 只挑一份，绝不混拼。
         */
        val groups = HashMap<String, MutableList<String>>(1024)
        idToName.forEach { (id, raw) ->
            val list = byId[id]
            if (list.isNullOrEmpty()) return@forEach
            val key = LiveExtras.normalizeChannelName(raw)
            if (key.isBlank()) return@forEach
            groups.getOrPut(key) { ArrayList(4) }.add(id)
        }

        val out = HashMap<String, List<EpgProgram>>(groups.size)
        groups.forEach { (key, ids) ->
            val best = ids.maxByOrNull { byId[it]?.size ?: 0 } ?: return@forEach
            val sorted = byId[best].orEmpty().sortedBy { it.startAt }
            // 同一分钟只留一条；再把时间上重叠的清掉（后一条被前一条整个包住，合库里很常见）
            val cleaned = ArrayList<EpgProgram>(sorted.size)
            for (p in sorted) {
                val prev = cleaned.lastOrNull()
                when {
                    prev == null -> cleaned.add(p)
                    p.startAt / 60_000L == prev.startAt / 60_000L -> Unit
                    p.startAt >= prev.stopAt -> cleaned.add(p)
                    p.stopAt > prev.stopAt -> cleaned[cleaned.size - 1] = p
                }
            }
            if (cleaned.isNotEmpty()) out[key] = cleaned
        }
        return out
    }

    /**
     * XMLTV 时间 → 毫秒。
     *
     * 格式是 `20261108170000 +0800`，末尾时区有时是 `+08:00`、有时干脆没有。
     * 以前用共享的 SimpleDateFormat 解析，多线程并发时会算出完全错误的年份；
     * 现在手写拆字符串，无共享状态，也快得多。
     */
    private fun parseTime(raw: String?): Long {
        val s = raw?.trim().orEmpty()
        if (s.length < 12) return 0L
        val y = s.substring(0, 4).toIntOrNull() ?: return 0L
        val mo = s.substring(4, 6).toIntOrNull() ?: return 0L
        val d = s.substring(6, 8).toIntOrNull() ?: return 0L
        val h = s.substring(8, 10).toIntOrNull() ?: return 0L
        val mi = s.substring(10, 12).toIntOrNull() ?: return 0L
        val sec = if (s.length >= 14) s.substring(12, 14).toIntOrNull() ?: 0 else 0
        if (y < 2000 || y > 2100) return 0L
        if (mo !in 1..12 || d !in 1..31 || h !in 0..23 || mi !in 0..59 || sec !in 0..60) return 0L

        // 末尾时区：缺省按北京时间（国内 EPG 全是 +0800）
        var offsetMin = 8 * 60
        if (s.length > 14) {
            val tz = s.substring(14).trim()
            val digits = tz.filter { it.isDigit() }
            if (digits.length >= 4) {
                val oh = digits.substring(0, 2).toIntOrNull() ?: 0
                val om = digits.substring(2, 4).toIntOrNull() ?: 0
                val abs = oh * 60 + om
                offsetMin = if (tz.startsWith("-")) -abs else abs
            }
        }
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.clear()
        cal.set(y, mo - 1, d, h, mi, sec)
        return cal.timeInMillis - offsetMin * 60_000L
    }
}
