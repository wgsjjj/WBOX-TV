package com.libretv.tv.data

import org.json.JSONObject
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * 海报地址清洗 + 请求头还原。
 *
 * ## 为什么需要这一层
 *
 * TVBox 的 spider 早就把「图片要什么请求头」塞进了 URL 里，格式是
 * `地址@Referer=xxx@User-Agent=yyy`（官方实现见 FongMi/TV 的 `ImgUtil.getUrl()`）。
 * 真实例子（直接从 spider.jar 的常量池里挖出来的）：
 *
 * ```
 * https://img.xxx.com/a.jpg@Referer=https://api.douban.com/@User-Agent=Mozilla/5.0 (Windows NT 10.0; Win64; x64) ...
 * ```
 *
 * 这串东西**不是合法 URL**：带空格、带 `@` 参数，OkHttp 的 `HttpUrl.get()` 解析时
 * 直接抛 `IllegalArgumentException`。Coil 的 AsyncImage 不设 onError 就什么都不显示，
 * 界面上就是一块底色 —— 看起来像"这个源没海报"，实际是地址压根没被拆过。
 *
 * 对采集站（苹果CMS）没这个问题，它们的 `vod_pic` 是干净地址；所以故障只在
 * 导入 TVBox spider 站之后才出现，非常容易被当成"网盘站就是没图"。
 *
 * ## 怎么修
 *
 * 数据层把地址洗成干净的，同时把后缀里的请求头**按 host 记下来**，
 * 再由全局 OkHttp 拦截器在真正发请求时补上。这样：
 * - 干净地址可以正常进 Coil 的磁盘缓存（脏地址每次 key 都不一样）；
 * - UI 层 20 多个 AsyncImage 一个都不用改；
 * - 同一站点的几十张海报只学一次头。
 */
object SpiderPic {

    /**
     * spider 支持的四种后缀。顺序无所谓，解析时会按出现位置排序。
     *
     * 注意 `@Headers=` 是 JSON（`{"Referer":"...","User-Agent":"..."}`），
     * 另外三种是裸值。
     */
    private val KEYS = listOf("@Headers=", "@Cookie=", "@Referer=", "@User-Agent=")

    /** host → 请求头。spider 是逐图带的，但同站图片头基本一致，按 host 收敛。 */
    private val hostHeaders = ConcurrentHashMap<String, Map<String, String>>()

    fun headersFor(host: String): Map<String, String> = hostHeaders[host] ?: emptyMap()

    /**
     * 洗地址。
     *
     * @param raw  spider / 采集站给的原始 `vod_pic`
     * @param base 用来补相对路径的接口地址（spider 站传 `csp_xxx` 这种非 URL 即可，补不了就原样返回）
     * @return 可以直接交给 Coil 的地址；拿不到有效地址时返回空串，由 UI 走首字兜底
     */
    fun clean(raw: String, base: String = ""): String {
        var s = raw.trim()
        if (s.isEmpty()) return ""

        // 被引号/反引号包了一层（少数站会这么给）
        if (s.length > 1) {
            val a = s.first()
            val b = s.last()
            if ((a == '"' && b == '"') || (a == '\'' && b == '\'') || (a == '`' && b == '`')) {
                s = s.substring(1, s.length - 1).trim()
            }
        }
        if (s.isEmpty()) return ""

        // base64 内联图：Coil 2.5 没有 data: 的 Fetcher，直接放弃走首字兜底，
        // 不要发给网络层（那会是一个必然失败的请求，还会污染日志）
        if (s.startsWith("data:", ignoreCase = true)) return ""

        // 拆 "地址@Referer=...@User-Agent=..." 后缀
        var extra: Map<String, String> = emptyMap()
        val cut = KEYS.map { s.indexOf(it) }.filter { it > 0 }.minOrNull()
        if (cut != null) {
            extra = parseTail(s.substring(cut))
            s = s.substring(0, cut).trim()
        }
        if (s.isEmpty()) return ""

        // 补协议 / 补相对路径
        val lower = s.lowercase()
        s = when {
            lower.startsWith("http://") || lower.startsWith("https://") -> s
            s.startsWith("//") -> "https:" + s
            else -> {
                val origin = originOf(base) ?: return ""
                if (s.startsWith("/")) origin + s else "$origin/$s"
            }
        }

        // 后缀里的中文/空格常常是半角，先去掉首尾空白；地址中间的空格必须编码，
        // 否则 OkHttp 一样解析不了（这种情况一般说明这地址本身就是坏的，交给兜底）
        s = s.trim()
        if (s.contains(' ')) return ""

        val host = hostOf(s) ?: return ""
        if (extra.isNotEmpty()) {
            // 后到的覆盖先到的：同一 host 如果两个 spider 给了不同 Referer，
            // 用最新的那个，总比一直用第一次的死值强
            hostHeaders[host] = hostHeaders[host].orEmpty() + extra
        }
        return s
    }

    /** 从 `@Referer=xxx@User-Agent=yyy` 里抠出请求头 */
    private fun parseTail(tail: String): Map<String, String> {
        val marks = ArrayList<Pair<Int, String>>()
        for (k in KEYS) {
            var p = tail.indexOf(k)
            while (p >= 0) {
                marks.add(p to k)
                p = tail.indexOf(k, p + 1)
            }
        }
        if (marks.isEmpty()) return emptyMap()
        marks.sortBy { it.first }

        val out = HashMap<String, String>()
        for ((i, mark) in marks.withIndex()) {
            val (pos, key) = mark
            val start = pos + key.length
            val end = if (i + 1 < marks.size) marks[i + 1].first else tail.length
            var v = tail.substring(start, end).trim()
            if (v.endsWith("@")) v = v.dropLast(1).trim()
            if (v.isEmpty()) continue
            when (key) {
                "@Headers=" -> out.putAll(parseHeaderJson(v))
                "@Cookie=" -> out["Cookie"] = v
                "@Referer=" -> out["Referer"] = v
                "@User-Agent=" -> out["User-Agent"] = v
            }
        }
        return out
    }

    /**
     * `{"Referer":" https://x.com","User-Agent":"Mozilla"}`
     *
     * 值前面带空格是常态（spider 作者手写的），这里统一 trim；
     * 有的站 key 写成小写 `referer` / `ua`，统一归一化。
     */
    private fun parseHeaderJson(s: String): Map<String, String> {
        val o = runCatching { JSONObject(s) }.getOrNull() ?: return emptyMap()
        val out = HashMap<String, String>()
        val it = o.keys()
        while (it.hasNext()) {
            val rawKey = it.next()
            val v = o.optString(rawKey).trim()
            if (v.isEmpty()) continue
            val k = when (rawKey.lowercase()) {
                "ua", "user-agent" -> "User-Agent"
                "referer", "referrer" -> "Referer"
                "cookie" -> "Cookie"
                else -> rawKey
            }
            out[k] = v
        }
        return out
    }

    private fun originOf(apiUrl: String): String? = runCatching {
        val u = URI(apiUrl)
        val a = u.authority
        if (u.scheme.isNullOrBlank() || a.isNullOrBlank()) null else "${u.scheme}://$a"
    }.getOrNull()

    private fun hostOf(url: String): String? = runCatching {
        URI(url).host?.takeIf { it.isNotBlank() }
    }.getOrNull() ?: runCatching {
        // URI 对个别畸形地址会抛，退回正则兜底
        Regex("^https?://([^/:?#]+)", RegexOption.IGNORE_CASE).find(url)?.groupValues?.get(1)
    }.getOrNull()
}
