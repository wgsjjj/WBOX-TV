package com.libretv.tv.data

/**
 * 豆瓣分类筛选结果的短时缓存（电视端用）。
 *
 * 「分类筛选点一下要转两秒」的根因不是豆瓣慢，是**每点一次都重新拉两页**：
 * `hotItems(type, tag, 20, 8, 0)` + `hotItems(..., 20)` 两个请求，
 * 加上往返和解析，换一次标签就是一次完整的网络往返。
 *
 * 而筛选条上的标签就那么几个（热门/最新/经典/高分…），排序也就三种 ——
 * 用户来回点的往往就是刚才点过的那几个组合。缓存住之后：
 *  · 回头点之前看过的标签 = 0 请求、立刻出图；
 *  · 第一次点的标签仍然要拉，但只等第一页回来就先把列表铺上（见 applyDoubanFilter）。
 *
 * 只放内存、TTL 10 分钟：榜单本身按热度排，放太久会出现「明明有新片却没更新」；
 * 电视盒子内存紧，也不适合为它落盘。
 */
object DoubanBrowseCache {

    private const val TTL_MS = 10 * 60 * 1000L
    private const val MAX_ENTRIES = 24

    private class Entry(val at: Long, val items: List<VodItem>)

    private val cache = object : LinkedHashMap<String, Entry>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean =
            size > MAX_ENTRIES
    }

    private fun keyOf(type: String, tag: String, sort: String) = "$type|$tag|$sort"

    fun get(type: String, tag: String, sort: String): List<VodItem>? {
        synchronized(cache) {
            val e = cache[keyOf(type, tag, sort)] ?: return null
            if (System.currentTimeMillis() - e.at > TTL_MS) {
                cache.remove(keyOf(type, tag, sort))
                return null
            }
            return e.items
        }
    }

    fun put(type: String, tag: String, sort: String, items: List<VodItem>) {
        if (items.isEmpty()) return
        synchronized(cache) {
            cache[keyOf(type, tag, sort)] = Entry(System.currentTimeMillis(), items)
        }
    }
}
