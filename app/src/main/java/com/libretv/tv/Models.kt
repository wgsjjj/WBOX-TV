package com.libretv.tv.data

/** 直播频道 */
data class LiveChannel(
    val name: String,
    val url: String,
    val group: String,
    val logo: String = "",
    /** 源里用 `地址|User-Agent=xx&Referer=yy` 写法附带的请求头，播放和测速都要带上 */
    val headers: Map<String, String> = emptyMap(),
    /**
     * 这个台出现过的全部分组。
     *
     * 归并时同一个台往往横跨几个分组（「深圳卫视」同时在卫视频道和 4K频道），
     * 只留第一条的 group 会让另一个分组里少台。归并结果把两个都记下来，
     * 分组页按 [inGroup] 过滤 —— 列表里仍然只有一条，不会重复出现。
     */
    val groups: Set<String> = emptySet()
) {
    /** 是否属于某个分组 */
    fun inGroup(g: String): Boolean = if (groups.isEmpty()) group == g else groups.contains(g)
}

/** 点播源(Apple CMS 采集站) */
data class VodSource(
    val name: String,
    val apiUrl: String
)

/** 点播分类 */
data class VodCategory(
    val typeId: String,
    val typeName: String
)

/** 点播影片条目 */
data class VodItem(
    val vodId: String,
    val name: String,
    val pic: String = "",
    val remark: String = "",
    val typeId: String = "",
    val typeName: String = "",
    /** 地区，如"日本""美国" */
    val area: String = "",
    /** 年份，如"2026" */
    val year: String = "",
    /** 评分 */
    val score: String = "",
    /** 点击数(热度) */
    val hits: String = "",
    /** 更新时间，用于"首播时间"排序 */
    val time: String = "",
    /**
     * 这条数据是哪个采集源返回的。
     *
     * 分类页现在固定用暴风，但用户可能把「当前源」切到别的站：
     * 不记来源的话，点开详情会拿暴风的 vodId 去当前源查，轻则找不到，重则串到别的片。
     */
    val sourceApi: String = ""
)

/**
 * 一条播放线路。
 *
 * 采集站（CMS 接口）一般只有一条线路，[VodDetail.playUrls] 就够了；
 * TVBox 的 spider 站常常给 3~5 条（`4K线路$m3u8线路$网盘线路`），
 * 同名剧集在每条线路里的集数、能不能播都不一样 —— 只保留第一条时，
 * 碰上第一条全是网盘地址就整部片都放不了，明有线在手里。
 */
data class VodPlayLine(
    val name: String,
    val episodes: List<Pair<String, String>>
)

/** 点播详情 */
data class VodDetail(
    val vodId: String,
    val name: String,
    val pic: String = "",
    val content: String = "",
    /** 单个源的播放地址列表: mapOf("第1集" to "https://xxx.m3u8") */
    val playUrls: Map<String, String> = emptyMap(),
    /**
     * 全部线路。`playUrls` 只是其中一条（默认选中的那条）。
     *
     * 采集站基本只有一条，spider 站常有多条 —— 详情页要把线路列出来让用户切。
     */
    val lines: List<VodPlayLine> = emptyList(),
    val typeName: String = "",
    val year: String = "",
    val area: String = "",
    val remarks: String = "",
    val score: String = "",
    val director: String = "",
    val actor: String = "",
    /** 更新时间，原样保留接口里的字符串 */
    val updateTime: String = "",
    /**
     * 这份详情是从哪个采集源取回来的。
     *
     * 详情页的片源列表有 20 多个，必须知道「当前选集属于哪个源」：
     * 以前默认取列表第一个（暴风），从别的源点进来时，选集会被挂到暴风名下，
     * 自动测速结束后又切走，用户看到的就是「详情页要等十来秒才出选集」。
     */
    val sourceApi: String = ""
)

/** 多源详情：同一影片从多个源聚合的播放地址 */
data class MultiSourceDetail(
    val vodId: String,
    val name: String,
    val pic: String = "",
    val content: String = "",
    /** 每个源的播放地址: mapOf(源名 to mapOf(集名 to url)) */
    val sourcePlayUrls: Map<String, Map<String, String>> = emptyMap()
)
