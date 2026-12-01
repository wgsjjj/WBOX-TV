package com.libretv.tv.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 收藏的一部影片 */
data class Favorite(
    val vodId: String,
    val name: String,
    val pic: String = "",
    val remark: String = "",
    /** 收藏时所在点播源的接口地址：当前源找不到这部片时拿它兜底 */
    val sourceApi: String = "",
    /** 收藏时所在源的名字，收藏页显示「来自 xxx」 */
    val sourceName: String = "",
    val addedAt: Long = 0
)

/**
 * 收藏管理。
 *
 * 用 SharedPreferences 存一份 JSON 数组，跟播放历史同一套思路，不引数据库。
 * **按片名去重**：同一个影片在不同采集站的 vodId 完全不同，只有名字对得上，
 * 所以判断「是不是收藏过」一律看 name。
 */
class FavoriteManager(context: Context) {

    private val prefs = context.getSharedPreferences("libretv_favorite", Context.MODE_PRIVATE)

    /** 上限。收藏不是历史，给宽一点，但也不能无限涨 */
    private val maxCount = 200

    fun list(): List<Favorite> {
        val raw = prefs.getString("items", "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val name = o.optString("name")
                if (name.isBlank()) return@mapNotNull null
                Favorite(
                    vodId = o.optString("vodId"),
                    name = name,
                    pic = o.optString("pic"),
                    remark = o.optString("remark"),
                    sourceApi = o.optString("sourceApi"),
                    sourceName = o.optString("sourceName"),
                    addedAt = o.optLong("addedAt")
                )
            }.sortedByDescending { it.addedAt }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun isFavorite(name: String): Boolean =
        name.isNotBlank() && list().any { it.name == name }

    /** 收藏（同名覆盖，相当于把它挪到最前面） */
    fun add(f: Favorite) {
        if (f.name.isBlank()) return
        val merged = listOf(f.copy(addedAt = System.currentTimeMillis())) +
                list().filter { it.name != f.name }
        write(merged.take(maxCount))
    }

    fun remove(name: String) {
        write(list().filter { it.name != name })
    }

    /** 点一下切换。返回 true 表示操作后是「已收藏」 */
    fun toggle(f: Favorite): Boolean {
        return if (isFavorite(f.name)) {
            remove(f.name)
            false
        } else {
            add(f)
            true
        }
    }

    fun clear() = write(emptyList())

    fun count(): Int = list().size

    private fun write(items: List<Favorite>) {
        val arr = JSONArray()
        items.forEach { f ->
            arr.put(JSONObject().apply {
                put("vodId", f.vodId)
                put("name", f.name)
                put("pic", f.pic)
                put("remark", f.remark)
                put("sourceApi", f.sourceApi)
                put("sourceName", f.sourceName)
                put("addedAt", f.addedAt)
            })
        }
        prefs.edit().putString("items", arr.toString()).apply()
    }
}
