package com.libretv.tv.data

/**
 * 直播源解析器，兼容 TVBox 常见的几种写法：
 *
 *  - 标准 m3u：`#EXTINF:-1 tvg-name="xx" group-title="yy",频道名` + 下一行地址
 *  - 国标 txt：`分组名,#genre#` 分组、`频道名,地址` 列表
 *  - 多线路：`频道名,地址1#地址2#地址3`，拆成多个频道(名称带「线路2」后缀)
 *  - 附带请求头：`地址|User-Agent=xx&Referer=yy`，把 url 和请求头分开
 */
object M3uParser {

    /** 支持的播放协议。rtmp 这类 ExoPlayer 解不了，解析时保留、播放时明确提示（rtsp/rtp 已支持） */
    private val KNOWN_SCHEMES = listOf(
        "http://", "https://", "udp://", "rtp://", "rtsp://", "rtmp://", "rtmps://", "mms://"
    )

    /** 裸地址写法：239.1.1.1:1234 —— 运营商组播源里很常见，TVBox 会当 udp 处理 */
    private val BARE_IP_PORT = Regex("""^\d{1,3}(\.\d{1,3}){3}:\d{2,5}(/\S*)?$""")

    /**
     * 频道表顶部的元信息行（不是频道）：
     *  - `20261027 07:27`
     *  - `2026-10-27 07:27`
     *  - `2026/10/27`
     * 这类行通常是「更新时间」分组下的内容，点了也放不出来。
     */
    private val META_NAME = Regex(
        """^\d{8}\s*\d{1,2}[:：]\d{2}$|^\d{4}[-/.]\d{1,2}[-/.]\d{1,2}([ T]\d{1,2}[:：]\d{2})?$"""
    )

    fun parse(content: String): List<LiveChannel> {
        // 不少源文件带 UTF-8 BOM，不剥掉会让第一行(常是第一个频道或分组)解析失败
        val lines = content.removePrefix("\uFEFF").lines()
        val channels = mutableListOf<LiveChannel>()
        var pendingName: String? = null
        var pendingGroup = "未分组"
        var pendingLogo = ""
        // #EXTVLCOPT:http-user-agent=xx 这类「作用于下一个频道」的请求头
        val pendingHeaders = mutableMapOf<String, String>()

        for (raw in lines) {
            val line = raw.trim().removePrefix("\uFEFF").trim()
            if (line.isEmpty()) continue

            when {
                // 频道级请求头：#EXTVLCOPT:http-user-agent=xx / http-referrer=yy
                line.startsWith("#EXTVLCOPT") -> {
                    val kv = line.substringAfter(":", "").trim()
                    val eq = kv.indexOf('=')
                    if (eq > 0) {
                        val key = kv.substring(0, eq).trim().removePrefix("http-")
                        val value = kv.substring(eq + 1).trim()
                        if (key.isNotEmpty() && value.isNotEmpty()) pendingHeaders[key] = value
                    }
                }
                // 有的源用 #EXTGRP:分组 单独指定分组
                line.startsWith("#EXTGRP") -> {
                    pendingGroup = line.substringAfter(":", "").trim().ifEmpty { "未分组" }
                }
                // #EXTINF 行：频道名称和属性
                line.startsWith("#EXTINF") -> {
                    // tvg-name="" 这种空属性不能当名字用，要退回到逗号后面的显示名
                    val attrName = extractAttr(line, "tvg-name")?.trim().orEmpty()
                    pendingName = attrName.ifEmpty {
                        line.substringAfterLast(",", "").trim().ifEmpty { "未知频道" }
                    }
                    pendingGroup = extractAttr(line, "group-title")?.trim().orEmpty().ifEmpty { "未分组" }
                    pendingLogo = extractAttr(line, "tvg-logo") ?: ""
                }
                // 国标 txt 的分组行：分组名写在逗号前面 —— "央视,#genre#"
                // 以前只认独立一行的 #genre#，这种写法整行被丢掉，所有台都掉进「未分组」
                line.endsWith(",#genre#") || line.endsWith(",#group#") -> {
                    pendingGroup = line.substringBeforeLast(",").trim().ifEmpty { "未分组" }
                }
                // 独立一行的分组标记：#genre# / #genre#央视
                line.startsWith("#genre#") || line.startsWith("#group#") -> {
                    pendingGroup = line.removePrefix("#genre#").removePrefix("#group#").trim()
                        .ifEmpty { "未分组" }
                }
                // txt 格式：名称,地址(地址可多线路、可带请求头)
                line.contains(",") && !line.startsWith("#") && hasUrl(line.substringAfterLast(",")) -> {
                    val parts = line.split(",")
                    val name = parts.dropLast(1).joinToString(",").trim()
                    /*
                     * 国标 txt 顶部常带元信息：
                     *   更新时间,#genre#
                     *   20261027 07:27,http://…
                     * 这条「频道」点开必炸，收进列表只会让人以为源坏了，直接丢掉。
                     */
                    if (!META_NAME.matches(name)) {
                        addChannel(channels, name, parts.last(), pendingGroup, "")
                    }
                }
                // 普通地址行（跟在 EXTINF 后面）
                hasUrl(line) -> {
                    if (pendingName != null) {
                        addChannel(channels, pendingName, line, pendingGroup, pendingLogo, pendingHeaders)
                        pendingName = null
                        pendingHeaders.clear()
                    }
                }
            }
        }
        return channels
    }

    /**
     * 一个「地址」字段可能是：
     *  - 单条：http://a
     *  - 多线路：http://a#http://b
     *  - 带请求头：http://a|User-Agent=xx&Referer=yy
     * 多线路全部保留（TVBox 里就是多源，这里拆成多个频道，名称加后缀区分）
     */
    private fun addChannel(
        out: MutableList<LiveChannel>,
        name: String,
        rawUrlField: String,
        group: String,
        logo: String,
        extraHeaders: Map<String, String> = emptyMap()
    ) {
        if (name.isEmpty()) return
        val candidates = rawUrlField.split("#").map { it.trim() }.filter { hasUrl(it) }
        candidates.forEachIndexed { i, raw ->
            val (urlPart, headers) = splitHeaders(raw)
            // 先拆请求头再补协议：`239.1.1.1:1234|User-Agent=x` 这种写法也能认
            val url = normalize(urlPart)
            if (!hasUrl(url)) return@forEachIndexed
            val chName = if (candidates.size > 1) "$name 线路${i + 1}" else name
            out.add(LiveChannel(chName, url, group, logo, extraHeaders + headers))
        }
    }

    /** 裸 IP:端口 按运营商组播处理，补上 udp:// */
    private fun normalize(s: String): String {
        if (s.isEmpty()) return s
        if (KNOWN_SCHEMES.any { s.lowercase().startsWith(it) }) return s
        if (BARE_IP_PORT.matches(s)) return "udp://$s"
        return s
    }

    /** `地址|User-Agent=xx&Referer=yy` => (地址, {请求头}) */
    private fun splitHeaders(raw: String): Pair<String, Map<String, String>> {
        val bar = raw.indexOf('|')
        if (bar <= 0) return raw.trim() to emptyMap()
        val url = raw.substring(0, bar).trim()
        val params = raw.substring(bar + 1).trim()
        if (params.isEmpty()) return url to emptyMap()
        val headers = mutableMapOf<String, String>()
        params.split("&").forEach { kv ->
            val eq = kv.indexOf('=')
            if (eq > 0) {
                val k = kv.substring(0, eq).trim()
                val v = kv.substring(eq + 1).trim()
                if (k.isNotEmpty() && v.isNotEmpty()) headers[k] = v
            }
        }
        return url to headers
    }

    private fun hasUrl(s: String): Boolean {
        val raw = s.trim().substringBefore("|").substringBefore("#").trim()
        if (raw.isEmpty()) return false
        val t = raw.lowercase()
        if (KNOWN_SCHEMES.any { t.startsWith(it) }) return true
        return BARE_IP_PORT.matches(raw)
    }

    private fun extractAttr(line: String, key: String): String? {
        val regex = Regex("$key=\"([^\"]*)\"")
        return regex.find(line)?.groupValues?.get(1)
    }
}
