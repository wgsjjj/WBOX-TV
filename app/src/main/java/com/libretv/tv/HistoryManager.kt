package com.libretv.tv.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 一条播放历史 */
data class PlayHistory(
    val vodId: String,
    val name: String,
    val pic: String,
    val episodeName: String,
    val episodeUrl: String,
    /** 播放到的位置(毫秒) */
    val positionMs: Long,
    /** 总时长(毫秒)，直播为0 */
    val durationMs: Long = 0,
    val updatedAt: Long = 0,
    /**
     * 这条记录是哪个采集源放出来的。
     *
     * 不记的话只剩 vodId —— 而 vodId 各家不通用。以前从「播放记录」点进去
     * 会拿这个 id 去首选源查，查不到就按片名在所有源里搜，搜到的常常是
     * 同一部片的另一个条目（比如「XX[电影解说]」），用户看到的就是「进错片了」。
     * 老记录没有这个字段，读出来是空串，走原来的兜底逻辑。
     */
    val sourceApi: String = ""
)

/**
 * 播放历史管理：最多保存 10 部影片，同一影片只保留最新一条(记录最后看的集数和进度)。
 */
class HistoryManager(context: Context) {

    private val prefs = context.getSharedPreferences("libretv_history", Context.MODE_PRIVATE)

    fun list(): List<PlayHistory> {
        val raw = prefs.getString("items", "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                PlayHistory(
                    vodId = o.optString("vodId"),
                    name = o.optString("name"),
                    pic = o.optString("pic"),
                    episodeName = o.optString("episodeName"),
                    episodeUrl = o.optString("episodeUrl"),
                    positionMs = o.optLong("positionMs"),
                    durationMs = o.optLong("durationMs"),
                    updatedAt = o.optLong("updatedAt"),
                    sourceApi = o.optString("sourceApi")
                )
            }.sortedByDescending { it.updatedAt }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** 保存/更新一条历史(同一影片覆盖)，最多保留 10 条 */
    fun save(item: PlayHistory) {
        if (item.name.isBlank() || item.episodeUrl.isBlank()) return
        val others = list().filter { it.name != item.name }
        val newList = (listOf(item) + others).take(10)
        val arr = JSONArray()
        newList.forEach { h ->
            arr.put(JSONObject().apply {
                put("vodId", h.vodId)
                put("name", h.name)
                put("pic", h.pic)
                put("episodeName", h.episodeName)
                put("episodeUrl", h.episodeUrl)
                put("positionMs", h.positionMs)
                put("durationMs", h.durationMs)
                put("updatedAt", h.updatedAt)
                put("sourceApi", h.sourceApi)
            })
        }
        prefs.edit().putString("items", arr.toString()).apply()
    }

    fun remove(name: String) {
        val newList = list().filter { it.name != name }
        val arr = JSONArray()
        newList.forEach { h ->
            arr.put(JSONObject().apply {
                put("vodId", h.vodId)
                put("name", h.name)
                put("pic", h.pic)
                put("episodeName", h.episodeName)
                put("episodeUrl", h.episodeUrl)
                put("positionMs", h.positionMs)
                put("durationMs", h.durationMs)
                put("updatedAt", h.updatedAt)
                put("sourceApi", h.sourceApi)
            })
        }
        prefs.edit().putString("items", arr.toString()).apply()
    }

    fun clear() {
        prefs.edit().remove("items").apply()
    }
}
