package com.libretv.tv.data

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * 详情页的落盘缓存：按**片名**存，只存「已经解析成功的详情」。
 *
 * 为什么非落盘不可：
 * 豆瓣榜单上的卡片只有片名和豆瓣 id，采集站的 vodId 完全是另一套编码，
 * 所以点进详情必须拿着片名去逐个采集站搜一遍（正常 1~2 秒，冷门片要等到预算用尽）。
 * 这个搜索再快也快不到「秒开」，除非不用搜 —— 用户第二次点同一部片，
 * 手里其实已经有上次的完整结果了，只是以前存在内存里，退出 App 就没了。
 *
 * 几条设计取舍：
 *  - **按片名做 key**：`item.vodId` 是豆瓣 id，同一部片在搜索页/详情页/推荐位
 *    可能拿到三种不同的 id，用不了；片名是唯一稳定的锚点。
 *  - **TTL 12 小时**：剧集更新是有时效的，放太久会出现「明明更新了还是老集数」。
 *    过期就老老实实重搜一次，用户感知也就是那一次慢。
 *  - **源删了就作废**：缓存里记着这份详情是从哪个采集源取的，用户把这个源删了
 *    就不要再拿它的选集出来放（直链早就失效了）。
 *  - 每条一个 JSON 文件：整份列表存一个大 JSON 的话，每次写都要重写全部，
 *    几百条下来会明显卡主线程。
 */
object DetailStore {

    private const val TTL_MS = 12 * 60 * 60 * 1000L
    private const val MAX_FILES = 240
    private const val VERSION = 1

    @Volatile
    private var dir: File? = null

    fun attach(context: Context) {
        val d = File(context.filesDir, "detail_cache")
        runCatching { d.mkdirs() }
        dir = d
    }

    private fun fileFor(name: String): File? {
        val d = dir ?: return null
        val key = name.trim()
        if (key.isEmpty()) return null
        val digest = MessageDigest.getInstance("MD5").digest(key.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return File(d, "$hex.json")
    }

    /**
     * @param sources 当前的点播源清单，用来判断缓存里的 sourceApi 是否还有效
     */
    fun get(name: String, sources: List<VodSource>): VodDetail? {
        val f = fileFor(name) ?: return null
        if (!f.isFile) return null
        return try {
            val o = JSONObject(f.readText(Charsets.UTF_8))
            if (o.optInt("v", 0) != VERSION) return null
            if (System.currentTimeMillis() - o.optLong("at", 0L) > TTL_MS) {
                runCatching { f.delete() }
                return null
            }
            // 片名对不上就当没有（md5 撞车概率可忽略，但防一手被人手工改文件）
            //
            // 比对的是「点进来时用的那个片名」（key），不是采集站返回的正式片名：
            // 豆瓣写「庆余年」、采集站写的是「庆余年第一季」，拿后者当索引，
            // 下次再点「庆余年」就永远命中不了。老缓存没有 key 字段，退回 name。
            val storedKey = o.optString("key").ifBlank { o.optString("name") }
            if (storedKey != name.trim()) return null
            /*
             * 再加一道片名校验。
             *
             * v2.8.1 及更早的匹配是「有结果就算命中」，可能把「小城良方」错存成
             * 另一部片；只比 key 的话这种错条目会一直被当成命中。名字对不上就当没有，
             * 并把这个文件删掉 —— 用户重新点一次会写入正确的那份。
             */
            val storedName = o.optString("name")
            if (storedName.isNotBlank() && !TitleMatch.same(storedName, name)) {
                runCatching { f.delete() }
                return null
            }
            val api = o.optString("sourceApi")
            if (sources.isNotEmpty() && api.isNotBlank() && sources.none { it.apiUrl == api }) {
                return null
            }
            val play = LinkedHashMap<String, String>()
            o.optJSONObject("playUrls")?.let { m ->
                m.keys().forEach { k -> play[k] = m.optString(k) }
            }
            VodDetail(
                vodId = o.optString("vodId"),
                name = o.optString("name"),
                pic = o.optString("pic"),
                content = o.optString("content"),
                playUrls = play,
                typeName = o.optString("typeName"),
                year = o.optString("year"),
                area = o.optString("area"),
                remarks = o.optString("remarks"),
                score = o.optString("score"),
                director = o.optString("director"),
                actor = o.optString("actor"),
                updateTime = o.optString("updateTime"),
                sourceApi = api
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 解析成功后调一次；失败/空结果不要写，免得把「没找到」也缓存成 12 小时。
     *
     * @param key 点进来时用的片名（豆瓣/列表上那个）。采集站返回的 [VodDetail.name]
     *            经常带季数后缀或副标题（「庆余年第一季」），拿它当索引，
     *            下次按「庆余年」点进来就命中不了。不传则退回用 detail.name。
     */
    fun put(detail: VodDetail, key: String = "") {
        if (detail.name.isBlank()) return
        if (detail.playUrls.isEmpty() && detail.vodId.isBlank()) return
        val cacheKey = key.trim().ifBlank { detail.name.trim() }
        val f = fileFor(cacheKey) ?: return
        try {
            val play = JSONObject()
            detail.playUrls.forEach { (k, v) -> play.put(k, v) }
            val o = JSONObject()
                .put("v", VERSION)
                .put("at", System.currentTimeMillis())
                .put("vodId", detail.vodId)
                .put("key", cacheKey)
                .put("name", detail.name.trim())
                .put("pic", detail.pic)
                .put("content", detail.content)
                .put("typeName", detail.typeName)
                .put("year", detail.year)
                .put("area", detail.area)
                .put("remarks", detail.remarks)
                .put("score", detail.score)
                .put("director", detail.director)
                .put("actor", detail.actor)
                .put("updateTime", detail.updateTime)
                .put("sourceApi", detail.sourceApi)
                .put("playUrls", play)
            f.writeText(o.toString(), Charsets.UTF_8)
            trim()
        } catch (_: Exception) {
            // 缓存写失败不影响主流程
        }
    }

    /** 文件数超上限时按最后修改时间丢掉最旧的一半（点播列表滑几屏就能攒满） */
    private fun trim() {
        val d = dir ?: return
        val files = d.listFiles() ?: return
        if (files.size <= MAX_FILES) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_FILES / 2)
            .forEach { runCatching { it.delete() } }
    }

    fun clear() {
        dir?.listFiles()?.forEach { runCatching { it.delete() } }
    }
}
