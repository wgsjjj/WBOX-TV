package com.libretv.tv.data

import org.json.JSONObject
import java.util.LinkedHashMap
import com.libretv.tv.data.spider.SpiderBridge

/**
 * Apple CMS 采集站 API 封装。
 * 标准接口(相对 apiUrl):
 *  - 分类:  ?ac=list          (可选)
 *  - 列表:  ?ac=videolist&t={typeId}&pg={page}
 *  - 搜索:  ?ac=videolist&wd={keyword}
 *  - 详情:  ?ac=videolist&ids={vodId}
 * 返回 JSON: { list: [ { vod_id, vod_name, vod_pic, vod_remarks, type_id, type_name } ] }
 */
object VodApi {

    /**
     * 源地址能不能用。
     *
     * 源列表为空、或者首选源还没选出来的时候 [apiUrl] 可能是空串，
     * 以前照样往下拼 `"$apiUrl?ac=list"` —— 最后得到的是 `?ac=list`，
     * 抛 `IllegalArgumentException: Expected URL scheme 'http' or 'https'`
     * （2026-11-14 用户日志里那条 1ms 就失败的请求就是这个）。
     * 异常虽然被兜住了，但界面白屏、日志还多一条误导性的报错。
     */
    private fun usable(apiUrl: String): Boolean =
        apiUrl.startsWith("http://") || apiUrl.startsWith("https://")

    /**
     * 搜索。
     *
     * [timeoutSec] > 0 时给这条请求加总耗时上限：搜索是用户按一下就得看到东西的操作，
     * 源站慢悠悠吐字节的时候不能跟着干等满 15 秒的 readTimeout。
     * 其它调用方不传，行为跟以前完全一样。
     */
    fun search(apiUrl: String, keyword: String, page: Int = 1, timeoutSec: Long = 0): List<VodItem> {
        /*
         * TVBox spider 站（api 是 `csp_xxx` 类名，不是 URL）走 jar 里的类去搜。
         *
         * 必须在 usable() 之前判：那个函数只认 http 开头，spider 站会被整条拒掉，
         * 表现就是「TVBox 的站永远搜不出东西」，日志里还看不出原因。
         */
        if (SpiderBridge.isSpider(apiUrl)) {
            if (page > 1) return emptyList()
            val ms = if (timeoutSec > 0) timeoutSec * 1000 else SpiderBridge.SEARCH_TIMEOUT_MS
            return runCatching { SpiderBridge.search(apiUrl, keyword, ms) }.getOrDefault(emptyList())
        }
        if (!usable(apiUrl)) return emptyList()
        // 站方换过域名的（暴风/樱花等）自动改写，用户不用重新导入源
        val base = com.libretv.tv.data.SourceFix.migrate(apiUrl)
        val url = "$base?ac=videolist&wd=${java.net.URLEncoder.encode(keyword, "UTF-8")}&pg=$page"
        val body = if (timeoutSec > 0) HttpClient.getWithCallTimeout(url, timeoutSec) else HttpClient.get(url)
        return parseList(body, apiUrl)
    }

    /**
     * [timeoutSec] > 0 时给这条请求加 OkHttp 层的总耗时上限（callTimeout）。
     *
     * 注意：外面套 `withTimeoutOrNull` 是**不管用**的 —— 这里的 execute() 是阻塞调用，
     * 协程被取消也不会中断它，请求照样跑到 readTimeout(15 秒)，连接也一直占着。
     * 首屏「转十六七秒」就是这么来的。要真正限时，只能用 callTimeout。
     */
    fun list(apiUrl: String, typeId: String, page: Int = 1, timeoutSec: Long = 0): List<VodItem> {
        if (!usable(apiUrl)) return emptyList()
        // typeId 为空时用 ac=list 获取最新影片(支持翻页)
        val url = if (typeId.isBlank()) {
            if (page <= 1) "$apiUrl?ac=list" else "$apiUrl?ac=list&pg=$page"
        } else {
            "$apiUrl?ac=videolist&t=$typeId&pg=$page"
        }
        val body = if (timeoutSec > 0) HttpClient.getWithCallTimeout(url, timeoutSec) else HttpClient.get(url)
        return parseList(body, apiUrl)
    }

    /**
     * 详细列表(带地区/年份/评分等字段)，用于筛选和排序。
     *
     * area / year / by 是苹果CMS 的筛选参数，下发给源站比在本地过滤靠谱得多：
     * 本地只有拉回来的那几十条，选完「美国 + 2026」往往就剩几部；
     * 带参数让源站筛，同样的条件能出几百部。
     * 传空串表示不限。by 只认 hits / time / score。
     */
    fun listDetail(
        apiUrl: String,
        typeId: String,
        page: Int = 1,
        area: String = "",
        year: String = "",
        order: String = "",
        timeoutSec: Long = 0
    ): List<VodItem> {
        if (!usable(apiUrl)) return emptyList()
        val sb = StringBuilder(apiUrl).append("?ac=detail")
        if (typeId.isNotBlank()) sb.append("&t=").append(typeId)
        if (area.isNotBlank()) sb.append("&area=").append(java.net.URLEncoder.encode(area, "UTF-8"))
        if (year.isNotBlank()) sb.append("&year=").append(java.net.URLEncoder.encode(year, "UTF-8"))
        if (order.isNotBlank()) sb.append("&by=").append(order)
        sb.append("&pg=").append(page)
        val url = sb.toString()
        val body = if (timeoutSec > 0) HttpClient.getWithCallTimeout(url, timeoutSec) else HttpClient.get(url)
        return parseList(body, apiUrl)
    }

    /** 分类表缓存：分类几乎不变，但首页兜底、快捷入口、筛选项每次都要问一遍 */
    private const val CATS_TTL_MS = 10 * 60_000L
    private val catsCache = HashMap<String, Pair<Long, List<VodCategory>>>()

    fun categories(apiUrl: String, timeoutSec: Long = 0): List<VodCategory> {
        if (!usable(apiUrl)) return emptyList()
        synchronized(catsCache) {
            val hit = catsCache[apiUrl]
            if (hit != null && System.currentTimeMillis() - hit.first < CATS_TTL_MS && hit.second.isNotEmpty()) {
                return hit.second
            }
        }
        val url = "$apiUrl?ac=list"
        val json = if (timeoutSec > 0) HttpClient.getWithCallTimeout(url, timeoutSec)
        else HttpClient.get(url)
        if (json == null) return emptyList()
        val cats = try {
            val arr = JSONObject(json).getJSONArray("class")
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                VodCategory(obj.getString("type_id"), obj.getString("type_name"))
            }
        } catch (e: Exception) {
            emptyList()
        }
        if (cats.isNotEmpty()) {
            synchronized(catsCache) { catsCache[apiUrl] = System.currentTimeMillis() to cats }
        }
        return cats
    }

    /**
     * 详情短缓存。
     *
     * 源站一次往返在电视盒子上经常要 1~3 秒，退出详情再点回来、或者收藏里来回翻，
     * 每次都要重新等一遍。详情数据不会变得那么快，5 分钟内直接给缓存。
     * 只缓存详情本身：详情页的片源测速有自己的一套缓存（VodProbeCache），互不影响。
     */
    private const val DETAIL_TTL_MS = 5 * 60 * 1000L
    private val detailCache = object : LinkedHashMap<String, Pair<Long, VodDetail>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, VodDetail>>?): Boolean =
            size > 32
    }

    /**
     * 按片名索引的详情缓存。
     *
     * 推荐页是豆瓣条目，只有片名、没有采集站的 vodId，进详情必须先去源站搜一次。
     * 这一次搜索是「进详情要等好几秒」的大头，所以：
     *  - 焦点在卡片上停留一会儿就预取（见 HomeScreen 的 prefetchDetail），
     *  - 预取结果按「apiUrl|片名」存一份，真正按下确认时直接命中，不再搜第二次。
     */
    private const val NAME_TTL_MS = 5 * 60 * 1000L
    private val nameCache = object : LinkedHashMap<String, Pair<Long, VodDetail>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, VodDetail>>?): Boolean =
            size > 64
    }

    fun detail(apiUrl: String, vodId: String, timeoutSec: Long = 0): VodDetail? {
        if (SpiderBridge.isSpider(apiUrl)) {
            val ms = if (timeoutSec > 0) timeoutSec * 1000 else 12_000L
            return runCatching { SpiderBridge.detail(apiUrl, vodId, ms) }.getOrNull()
        }
        if (!usable(apiUrl)) return null
        val cacheKey = "$apiUrl|$vodId"
        synchronized(detailCache) {
            detailCache[cacheKey]?.let { (at, cached) ->
                if (System.currentTimeMillis() - at < DETAIL_TTL_MS) return cached
            }
        }
        val url = "$apiUrl?ac=videolist&ids=$vodId"
        val json = if (timeoutSec > 0) HttpClient.getWithCallTimeout(url, timeoutSec)
        else HttpClient.get(url)
        if (json == null) return null
        val detail = try {
            val list = JSONObject(json).getJSONArray("list")
            if (list.length() == 0) return null
            parseDetail(list.getJSONObject(0), apiUrl)
        } catch (e: Exception) {
            null
        }
        if (detail != null) putDetail(apiUrl, detail)
        return detail
    }

    /** 把一条 list 元素解析成详情。detail / searchDetails 共用同一套字段和证书放宽逻辑 */
    private fun parseDetail(obj: JSONObject, apiUrl: String): VodDetail {
        // vod_play_url 格式: "第1集$https://xxx.m3u8#第2集$https://yyy.m3u8"
        // vod_play_from 会说明有几组播放线路（$$$ 分隔），拆组要用它
        val playMap = parsePlayUrlsFor(apiUrl, obj.optString("vod_play_url"), obj.optString("vod_play_from"))
        return VodDetail(
            vodId = obj.optString("vod_id"),
            name = obj.optString("vod_name"),
            pic = picOf(obj),
            content = obj.optString("vod_content"),
            playUrls = playMap,
            typeName = obj.optString("type_name"),
            year = obj.optString("vod_year"),
            area = obj.optString("vod_area"),
            remarks = obj.optString("vod_remarks"),
            score = obj.optString("vod_score"),
            director = obj.optString("vod_director"),
            actor = obj.optString("vod_actor"),
            updateTime = obj.optString("vod_time"),
            // 记住这份详情来自哪个源：详情页靠它把选集挂到正确的片源按钮上
            sourceApi = apiUrl
        )
    }

    private fun putDetail(apiUrl: String, d: VodDetail) {
        if (d.vodId.isBlank()) return
        synchronized(detailCache) {
            detailCache["$apiUrl|${d.vodId}"] = System.currentTimeMillis() to d
        }
    }

    fun cachedByName(apiUrl: String, name: String): VodDetail? {
        if (name.isBlank()) return null
        synchronized(nameCache) {
            nameCache["$apiUrl|$name"]?.let { (at, d) ->
                if (System.currentTimeMillis() - at < NAME_TTL_MS) return d
            }
        }
        return null
    }

    /** 把「片名 → 详情」记进缓存。预取和正式打开都调它，两边命中同一份 */
    fun rememberName(apiUrl: String, name: String, d: VodDetail) {
        if (name.isBlank()) return
        synchronized(nameCache) {
            nameCache["$apiUrl|$name"] = System.currentTimeMillis() to d
        }
        putDetail(apiUrl, d)
    }

    /**
     * 搜索并把每条结果直接解析成详情。
     *
     * 苹果CMS 的 `ac=videolist&wd=` 返回的就是全字段（实测暴风 85 个字段、带 vod_play_url），
     * 所以搜索一次就够，不必再按 vod_id 补一次 `ids=` 详情请求 —— 少了整整一次往返，
     * 电视盒子上这一趟通常就是 1~2 秒。
     *
     * 少数源搜索只回列表字段（play_url 为空），这种情况由调用方对「最终选中的那一条」
     * 调一次 [detail] 补齐 —— 不要在这里对 20 条结果逐条补，那是 20 次串行往返。
     */
    fun searchDetails(apiUrl: String, keyword: String, page: Int = 1, timeoutSec: Long = 0): List<VodDetail> {
        // spider 站：一次搜索就带回线路和集数，不用再补详情请求
        if (SpiderBridge.isSpider(apiUrl)) {
            if (page > 1) return emptyList()
            val ms = if (timeoutSec > 0) timeoutSec * 1000 else SpiderBridge.SEARCH_TIMEOUT_MS
            return runCatching { SpiderBridge.searchDetails(apiUrl, keyword, ms) }
                .getOrDefault(emptyList())
        }
        val url = "$apiUrl?ac=videolist&wd=${java.net.URLEncoder.encode(keyword, "UTF-8")}&pg=$page"
        val json = if (timeoutSec > 0) HttpClient.getWithCallTimeout(url, timeoutSec)
        else HttpClient.get(url)
        if (json == null) return emptyList()
        val parsed = try {
            val list = JSONObject(json).getJSONArray("list")
            (0 until list.length()).map { parseDetail(list.getJSONObject(it), apiUrl) }
        } catch (e: Exception) {
            return emptyList()
        }
        parsed.filter { it.playUrls.isNotEmpty() }.forEach { putDetail(apiUrl, it) }
        return parsed
    }

    /**
     * 按片名在指定源搜索并返回详情(用于多源切换)。
     * 返回该源下匹配片名的第一个结果的播放地址，找不到返回 null。
     */
    fun detailByName(apiUrl: String, name: String, timeoutSec: Long = 0): VodDetail? {
        // 预取/上一次进详情可能已经按片名存过这一源的详情
        cachedByName(apiUrl, name)?.let { return it }
        // 搜索一次就带播放地址，不用再补一次详情请求
        val results = searchDetails(apiUrl, name, timeoutSec = timeoutSec)
        if (results.isEmpty()) return null
        // 必须真的对上片名：以前这里 `?: results.first()` 会把任何一条结果当目标，
        // 采集站搜偏了就会拿别的片去播（详情页标题和点进来的不是同一部）。
        val target = TitleMatch.pick(results, name) { it.name } ?: return null
        val full = if (target.playUrls.isEmpty() && target.vodId.isNotBlank()) {
            detail(apiUrl, target.vodId, timeoutSec) ?: target
        } else target
        if (full.playUrls.isNotEmpty()) rememberName(apiUrl, name, full)
        return full
    }

    /**
     * 采集站的封面字段很乱：`vod_pic` / `vod_pic_thumb` / `vod_pic_slide` 三种混着来，
     * 有的站主字段留空、只在缩略图字段里给地址。
     *
     * 列表页只看主字段，就会「详情页有图、列表页一片灰」—— 详情接口是另一个站
     * 或者另一份字段，能拿到图；列表这条却空着。三个字段依次兜一遍就都没了。
     */
    private fun picOf(obj: JSONObject): String =
        obj.optString("vod_pic").asPicUrl()
            .ifEmpty { obj.optString("vod_pic_thumb").asPicUrl() }
            .ifEmpty { obj.optString("vod_pic_slide").asPicUrl() }

    private fun parseList(json: String?, apiUrl: String): List<VodItem> {
        if (json == null) return emptyList()
        return try {
            val list = JSONObject(json).getJSONArray("list")
            (0 until list.length()).map { i ->
                val obj = list.getJSONObject(i)
                VodItem(
                    vodId = obj.optString("vod_id"),
                    name = obj.optString("vod_name"),
                    pic = picOf(obj),
                    remark = obj.optString("vod_remarks"),
                    typeId = obj.optString("type_id"),
                    typeName = obj.optString("type_name"),
                    area = obj.optString("vod_area"),
                    year = obj.optString("vod_year"),
                    score = obj.optString("vod_score"),
                    hits = obj.optString("vod_hits"),
                    time = obj.optString("vod_time"),
                    // 记住来源：分类页固定暴风，当前源可能是别的站，
                    // 详情必须按条目自己的 apiUrl 去查，不能拿当前源硬套 vodId
                    sourceApi = apiUrl
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * 解析 vod_play_url。
     *
     * 苹果CMS 有两种塞法，`$$$` 的含义完全不同，拆错顺序就会把网页播放页当成视频地址：
     *
     * 1) 多播放组（`vod_play_from = "jlm3u8$$$jlplayer"`，巨量资源就是这种）：
     *    `第1集$m3u8#…#第30集$m3u8$$$第1集$网页分享页#…#第30集$网页分享页`
     *    `$$$` 分的是「组」，组内才用 `#` 分集，两组集名一一对应。
     * 2) 同集备用线路：`20261028$直链$$$20261028$分享页`，`$$$` 分的是同一集的两条线路。
     *
     * 以前一律先按 `#` 拆：遇到格式 1，组边界那一段还能挑对，之后第二组的第 2~30 集
     * 会按同名把第一组的 m3u8 逐个覆盖成 HTML 分享页。播放器拿到网页自然报
     * 「播放列表格式不对」，而且只有第 1 集（和最后一集）能播，很难看出规律。
     *
     * 现在用 vod_play_from 的组数识别格式 1，整组比较后挑「直连地址最多」的那组；
     * 其它情况沿用原来的逐集挑线路逻辑，并把 `/s/` 这类分享页也排除掉。
     */
    /**
     * 解析播放地址 + 顺带做证书放宽。
     *
     * [SourceProbe] 测速时按片名搜到的那条结果本身已经带 vod_play_url（实测暴风
     * `ac=detail&wd=` 返回 85 个字段），把地址一并带回来，详情页自动切到最快源时
     * 就能直接用，不用再发一次详情请求。
     */
    internal fun parsePlayUrlsFor(
        apiUrl: String,
        playUrl: String,
        playFrom: String
    ): Map<String, String> {
        val map = parsePlayUrls(playUrl, playFrom)
        /*
         * 有一类站（巨量资源就是）API 域名和播放域名挂的是同一张过期证书：
         * 数据请求已经被 TlsCompat 放宽过，但播放链路是另一套 DataSource，
         * 起播前那次 HEAD 探测万一被 CDN 拦掉/超时就漏标，播放器又去严格握手。
         * 既然这个源的 API 证书已确认有问题，把它给出的播放域名一起放宽。
         */
        val apiHost = TlsCompat.hostOf(apiUrl)
        if (apiHost != null && TlsCompat.isRelaxed(apiHost)) {
            map.values.forEach { u -> TlsCompat.hostOf(u)?.let { TlsCompat.markBroken(it) } }
        }
        return map
    }

    private fun parsePlayUrls(playUrl: String, playFrom: String = ""): Map<String, String> {
        if (playUrl.isBlank()) return emptyMap()
        val groupCount = if (playFrom.isBlank()) 0 else playFrom.split("$$$").size
        val urlGroups = playUrl.split("$$$")
        val looksLikeGroups = groupCount > 1 && urlGroups.size == groupCount &&
                urlGroups.any { it.split("#").size >= 2 }

        if (looksLikeGroups) {
            // 评分先比直连条数、再比总集数：宁可少几集，也不要一整组网页
            val best = urlGroups.map { parseEpisodeGroup(it) }
                .maxByOrNull { eps -> eps.values.count { isDirectStream(it) } * 1_000_000 + eps.size }
            if (best != null && best.isNotEmpty()) return best
        }
        return parseLegacyPlayUrls(playUrl)
    }

    /** 一组完整的分集串：`第1集$地址#第2集$地址#…` */
    private fun parseEpisodeGroup(group: String): Map<String, String> {
        val out = linkedMapOf<String, String>()
        group.split("#").forEach { seg ->
            val idx = seg.indexOf('$')
            if (idx <= 0 || idx >= seg.length - 1) return@forEach
            val name = seg.substring(0, idx).trim().ifBlank { "正片" }
            val url = seg.substring(idx + 1).trim()
            if (!url.startsWith("http", ignoreCase = true)) return@forEach
            val old = out[name]
            // 同名集又来一条备用线路时，直连的优先
            if (old == null || (!isDirectStream(old) && isDirectStream(url))) out[name] = url
        }
        return out
    }

    /** 同集多线路的老格式：先按 # 拆集，再在集内按 $$$ 挑线路 */
    private fun parseLegacyPlayUrls(playUrl: String): Map<String, String> {
        val result = linkedMapOf<String, String>()
        playUrl.split("#").forEach { seg ->
            // 显式标注类型：不然 mapNotNull 里 Pair 和 null 混着返回时会被推断成 Serializable
            val candidates: List<Pair<String, String>> = seg.split("$$$").mapNotNull { part ->
                val idx = part.indexOf('$')
                if (idx <= 0 || idx >= part.length - 1) return@mapNotNull null
                val name = part.substring(0, idx).trim()
                val url = part.substring(idx + 1).trim()
                if (url.startsWith("http", ignoreCase = true)) Pair(name, url) else null
            }
            if (candidates.isEmpty()) return@forEach
            val picked = candidates.firstOrNull { isDirectStream(it.second) }
                ?: candidates.firstOrNull { !isWebPage(it.second) }
                // 整集都是网页播放页：交给播放器只会报「播放列表格式不对」，不如留空
                ?: return@forEach
            result[picked.first.ifBlank { "正片" }] = picked.second
        }
        return result
    }

    /** 能直接交给播放器的流地址（网页分享页不算） */
    private fun isDirectStream(url: String): Boolean {
        val path = url.substringBefore("?").lowercase()
        return path.endsWith(".m3u8") || path.endsWith(".mp4") ||
                path.endsWith(".ts") || path.endsWith(".flv") || path.contains(".m3u8")
    }

    /** 明显是网页而不是流：`/s/xxx`、`/share/xxx`、`/play/xxx.html` 这类 */
    private fun isWebPage(url: String): Boolean {
        val path = url.substringBefore("?").lowercase()
        if (isDirectStream(path)) return false
        return path.endsWith(".html") || path.endsWith(".htm") || path.endsWith(".php") ||
                path.endsWith(".shtml") || path.contains("/s/") ||
                path.contains("/share/") || path.contains("/play/") ||
                path.contains("/detail/")
    }
}
