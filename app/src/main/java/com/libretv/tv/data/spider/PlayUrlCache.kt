package com.libretv.tv.data.spider

import android.util.LruCache

/**
 * 换出来的播放地址缓存。
 *
 * ## 为什么需要
 *
 * `playerContent` 这类接口很不稳：同一个站同一集，这次 445ms 给地址，下次能卡满 30 秒
 * 连 TCP 都建不起来（日志里 connect 卡死的那种）。蜂蜜影视在这种情况下依然「秒播」，
 * 核心差异之一就是它把换出来的地址**记在了本地**，重播、重进页面都不再打接口。
 *
 * 我们原来是每次都重新换地址 —— 接口一抖，用户体验就是「时好时坏、经常放不了」。
 *
 * ## 策略
 *
 * - key = `api|线路|集参数`，命中就直接播，跳过换地址与嗅探
 * - TTL 30 分钟：m3u8 直链通常能活几小时，但站点会换 CDN，太久的地址可能失效；
 *   真失效了 ExoPlayer 会报错，用户再点一次就是新的一次换地址（会重新写缓存）
 * - 上限 300 条，LRU 淘汰
 */
object PlayUrlCache {

    private const val TTL_MS = 30 * 60 * 1000L

    private class Entry(
        val url: String,
        val headers: Map<String, String>,
        val at: Long = System.currentTimeMillis()
    ) {
        fun alive() = System.currentTimeMillis() - at < TTL_MS
    }

    private val cache = object : LruCache<String, Entry>(300) {}

    /**
     * 缓存版本盐。
     *
     * 2.9.52 那版曾经把「本地代理地址」改写成上游直连、并把直连地址写进了缓存；
     * 后来改回「代理优先」，可缓存里还是旧的直连地址 —— 代理那条路根本没被走到。
     * 加盐等于让旧缓存整体作废，换版本号就自动失效。
     */
    private const val CACHE_VER = "v2"

    private fun key(api: String, line: String, ep: String) =
        "$CACHE_VER|$api|$line|${ep.takeLast(24)}"

    fun get(api: String, line: String, ep: String): Pair<String, Map<String, String>>? {
        val e = cache.get(key(api, line, ep)) ?: return null
        if (!e.alive()) {
            cache.remove(key(api, line, ep))
            return null
        }
        return e.url to e.headers
    }

    fun put(api: String, line: String, ep: String, url: String, headers: Map<String, String>) {
        if (url.isBlank()) return
        cache.put(key(api, line, ep), Entry(url, headers))
    }

    /**
     * 单条失效。
     *
     * 以前只有 `clear()` 全清，于是出现一个很坑的循环：
     * 站点给的地址其实是「失效页」（HTTP 200 + 一段「链接失效了」的 HTML），
     * 我们照样把它写进缓存；播放器报 3002/3003 之后，缓存里那条死地址还在，
     * 30 分钟内**每次重试、每次自动换线路回来都还是它** —— 用户看到的就是
     * 「自动换线路一直失败，手动再点一次突然又能播」。
     *
     * 播放一失败就把这条删掉，下次必须重新向站点要地址，才有可能拿到新的。
     */
    fun remove(api: String, line: String, ep: String) {
        runCatching { cache.remove(key(api, line, ep)) }
    }

    /** 删掉所有「指向这个地址」的缓存（播放失败时按 URL 反查）。 */
    fun removeByUrl(url: String) {
        if (url.isBlank()) return
        runCatching {
            cache.snapshot().forEach { (k, v) ->
                if (v.url == url) cache.remove(k)
            }
        }
    }

    fun clear() = cache.evictAll()
}
