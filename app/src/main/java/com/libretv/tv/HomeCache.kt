package com.libretv.tv.ui

import android.content.Context
import com.libretv.tv.data.DebugLog
import com.libretv.tv.data.VodCategory
import com.libretv.tv.data.VodItem
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 推荐页本地缓存（落盘）。
 *
 * 以前每次冷启动都要先走一遍：选源 → 拉分类 → 拉豆瓣热榜（最长 2.5 秒）→ 才出海报，
 * 这段时间用户只能看「加载中...」。现在把上一次成功的推荐页整份存到 filesDir，
 * 打开 App 先用它把海报铺满（0 请求），后台再拉一次新的，只在内容真的变了才替换。
 *
 * 只缓存推荐页：分类页的数据是按筛选条件组合出来的，命中率低、体积大，
 * 用现有的 navCache（进程内）就够，不值得落盘。
 */
object HomeCache {

    data class Snapshot(
        /** 这份片单是哪个采集源拉回来的：换源之后必须用同源的接口去详情页查，否则串片 */
        val api: String,
        val categories: List<VodCategory>,
        val items: List<VodItem>,
        val savedAt: Long,
        /**
         * 四个大分类（热门电影/电视/动漫/综艺）的首屏片单。
         *
         * 以前只缓存推荐页，分类页每次冷启动都要重新拉：猫眼这类源一个分类要串
         * 5~8 个子类，用户切开就是十几秒转圈。存一份首屏，冷启动切过去直接用，
         * 后台再按常规流程刷新。
         */
        val navs: Map<String, List<VodItem>> = emptyMap()
    )

    private const val FILE_NAME = "home_recommend.json"
    /** 推荐页 + 四个大分类首屏，正常 100~300 KB；超过这个数说明文件坏了，直接当没有 */
    private const val MAX_BYTES = 3_000_000L
    private const val VERSION = 1

    @Volatile
    private var app: Context? = null

    @Volatile
    private var value: Snapshot? = null

    @Volatile
    private var loaded = false

    /**
     * 尽早调用（Application.onCreate）。
     *
     * 故意同步读：文件通常只有几十 KB，解析几毫秒，
     * 换来的是点播页第一次组合时 [peek] 就有值，首帧直接是海报而不是转圈。
     */
    fun attach(ctx: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            app = ctx.applicationContext
            value = runCatching { read(app!!) }.getOrNull()
            loaded = true
            DebugLog.log("推荐页缓存：${value?.let { "${it.items.size} 部" } ?: "无"}")
        }
    }

    /** 组合阶段同步取：拿不到就返回 null，调用方按"没有缓存"处理 */
    fun peek(): Snapshot? = value

    fun save(api: String, categories: List<VodCategory>, items: List<VodItem>) {
        if (api.isBlank() || items.isEmpty()) return
        // 同一个源重新保存时把上次存的分类首屏带上，不然一刷新就把它们冲掉了
        val keepNavs = value?.takeIf { it.api == api }?.navs ?: emptyMap()
        val snap = Snapshot(api, categories, items, System.currentTimeMillis(), keepNavs)
        value = snap
        val ctx = app ?: return
        // 写盘放后台：JSON 序列化几十毫秒，别卡在 UI 线程上
        Thread {
            runCatching { write(ctx, snap) }
        }.apply {
            priority = Thread.MIN_PRIORITY
            name = "home-cache-write"
            start()
        }
    }

    /**
     * 后台把四个大分类预加载完之后调用，把首屏片单补进已经存下的那份缓存。
     *
     * 只合并不覆盖：哪个分类这次没拉到（源站抽风）就保留上次的，别越刷越少。
     */
    fun updateNavs(api: String, navs: Map<String, List<VodItem>>) {
        if (api.isBlank() || navs.isEmpty()) return
        val cur = value ?: return
        if (cur.api != api) return
        val merged = LinkedHashMap(cur.navs)
        navs.forEach { (k, v) -> if (v.isNotEmpty()) merged[k] = v }
        if (merged == cur.navs) return
        val snap = cur.copy(navs = merged)
        value = snap
        val ctx = app ?: return
        Thread {
            runCatching { write(ctx, snap) }
        }.apply {
            priority = Thread.MIN_PRIORITY
            name = "home-cache-write"
            start()
        }
    }

    fun clear() {
        value = null
        val ctx = app ?: return
        Thread {
            runCatching { file(ctx).delete() }
        }.start()
    }

    // ===== 文件读写 =====

    private fun file(ctx: Context) = File(ctx.filesDir, FILE_NAME)

    private fun write(ctx: Context, snap: Snapshot) {
        val root = JSONObject()
        root.put("v", VERSION)
        root.put("api", snap.api)
        root.put("at", snap.savedAt)

        val cats = JSONArray()
        snap.categories.forEach { cats.put(JSONArray().put(it.typeId).put(it.typeName)) }
        root.put("cats", cats)

        root.put("items", itemsJson(snap.items))

        // 四个大分类的首屏。只存"不带筛选"的那一份：筛选组合有几十种，
        // 全存体积翻十倍，命中率还极低。
        if (snap.navs.isNotEmpty()) {
            val navsObj = JSONObject()
            snap.navs.forEach { (nav, list) ->
                if (list.isNotEmpty()) navsObj.put(nav, itemsJson(list))
            }
            root.put("navs", navsObj)
        }

        // 先写临时文件再改名：写到一半被断电/杀进程时，旧的缓存文件仍然完整，
        // 不会留下一份半截 JSON 让下次启动解析失败。
        val target = file(ctx)
        val tmp = File(ctx.filesDir, "$FILE_NAME.tmp")
        tmp.writeText(root.toString())
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) tmp.delete()
        }
    }

    private fun itemsJson(list: List<VodItem>): JSONArray {
        val arr = JSONArray()
        list.forEach { i ->
            arr.put(
                JSONObject().apply {
                    put("i", i.vodId)
                    put("n", i.name)
                    // 空字符串不写：海报/备注/评分为空的条目不少，省下来的体积很可观
                    if (i.pic.isNotEmpty()) put("p", i.pic)
                    if (i.remark.isNotEmpty()) put("r", i.remark)
                    if (i.typeId.isNotEmpty()) put("t", i.typeId)
                    if (i.typeName.isNotEmpty()) put("tn", i.typeName)
                    if (i.area.isNotEmpty()) put("a", i.area)
                    if (i.year.isNotEmpty()) put("y", i.year)
                    if (i.score.isNotEmpty()) put("s", i.score)
                    if (i.hits.isNotEmpty()) put("h", i.hits)
                    if (i.time.isNotEmpty()) put("tm", i.time)
                    if (i.sourceApi.isNotEmpty()) put("sa", i.sourceApi)
                }
            )
        }
        return arr
    }

    private fun itemsFrom(a: JSONArray?): List<VodItem> {
        if (a == null) return emptyList()
        val out = ArrayList<VodItem>(a.length())
        for (k in 0 until a.length()) {
            val o = a.optJSONObject(k) ?: continue
            val name = o.optString("n")
            if (name.isBlank()) continue
            out.add(
                VodItem(
                    vodId = o.optString("i"),
                    name = name,
                    pic = o.optString("p"),
                    remark = o.optString("r"),
                    typeId = o.optString("t"),
                    typeName = o.optString("tn"),
                    area = o.optString("a"),
                    year = o.optString("y"),
                    score = o.optString("s"),
                    hits = o.optString("h"),
                    time = o.optString("tm"),
                    sourceApi = o.optString("sa")
                )
            )
        }
        return out
    }

    private fun read(ctx: Context): Snapshot? {
        val f = file(ctx)
        if (!f.isFile || f.length() <= 0L || f.length() > MAX_BYTES) return null
        val root = JSONObject(f.readText())
        if (root.optInt("v", 0) != VERSION) return null
        val api = root.optString("api")
        if (api.isBlank()) return null

        val cats = ArrayList<VodCategory>()
        root.optJSONArray("cats")?.let { a ->
            for (k in 0 until a.length()) {
                val pair = a.optJSONArray(k) ?: continue
                val id = pair.optString(0)
                if (id.isNotBlank()) cats.add(VodCategory(id, pair.optString(1)))
            }
        }

        val items = itemsFrom(root.optJSONArray("items"))
        if (items.isEmpty()) return null

        val navs = LinkedHashMap<String, List<VodItem>>()
        root.optJSONObject("navs")?.let { o ->
            o.keys().forEach { nav ->
                val list = itemsFrom(o.optJSONArray(nav))
                if (list.isNotEmpty()) navs[nav] = list
            }
        }
        return Snapshot(api, cats, items, root.optLong("at"), navs)
    }
}
