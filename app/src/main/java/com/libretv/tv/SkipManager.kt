package com.libretv.tv.data

import android.content.Context
import org.json.JSONObject

/**
 * 一部影片的片段跳过设置（毫秒）。
 *
 * 两套数据并存：
 *  - introEndMs / outroStartMs：**绝对播放位置**。旧版「标记片头/标记片尾」留下的，
 *    以及按 OK 跳过片头贴片广告时自动记下的位置，读取时继续生效。
 *  - introSkipMs / outroSkipMs：**跳过时长**。新版功能栏里用 ↑/↓ 选「片头跳过多少秒」、
 *    「片尾还剩多少秒就自动下一集」，比等到那一刻去标记好用得多。
 *
 * 0 表示没设置。
 */
data class SkipMark(
    /** 片头结束位置：下次开播直接从这儿开始 */
    val introEndMs: Long = 0,
    /** 片尾开始位置：播到这儿就接下一集 */
    val outroStartMs: Long = 0,
    /** 片头跳过时长：起播 seek 到这个位置 */
    val introSkipMs: Long = 0,
    /** 片尾跳过时长：播到 duration - 这个值就接下一集 */
    val outroSkipMs: Long = 0
) {
    val hasIntro: Boolean get() = introEndMs > 0 || introSkipMs > 0
    val hasOutro: Boolean get() = outroStartMs > 0 || outroSkipMs > 0
    val isEmpty: Boolean get() = !hasIntro && !hasOutro

    /** 起播该跳到哪儿：旧标记与新时长取更靠后的那个（别倒退） */
    val introStartMs: Long get() = maxOf(introEndMs, introSkipMs)

    /**
     * 本集该在什么位置触发「片尾 → 下一集」。
     * 两套设置都有的话取更早触发的那个，避免漏跳。
     */
    fun outroTriggerMs(durationMs: Long): Long {
        val byDuration = if (outroSkipMs > 0 && durationMs > outroSkipMs) {
            durationMs - outroSkipMs
        } else 0L
        return listOf(outroStartMs, byDuration).filter { it > 0 }.minOrNull() ?: 0L
    }
}

/**
 * 片段跳过设置，按影片名存。
 *
 * 每部剧片头长短差得远，一集一个片头、有的还带前情提要，所以**按片名记**而不是全局秒数。
 * 用 SharedPreferences 直接以片名为 key，不搞 JSON 数组（省得每次全量解析）。
 */
class SkipManager(context: Context) {

    private val prefs = context.getSharedPreferences("libretv_skip", Context.MODE_PRIVATE)

    fun get(name: String): SkipMark {
        if (name.isBlank()) return SkipMark()
        val raw = prefs.getString(name, null) ?: return SkipMark()
        return try {
            val o = JSONObject(raw)
            SkipMark(
                introEndMs = o.optLong("intro", 0),
                outroStartMs = o.optLong("outro", 0),
                // 旧数据没有这两个键，默认 0，老用户不会丢原标记
                introSkipMs = o.optLong("intro_skip", 0),
                outroSkipMs = o.optLong("outro_skip", 0)
            )
        } catch (e: Exception) {
            SkipMark()
        }
    }

    fun save(name: String, mark: SkipMark) {
        if (name.isBlank()) return
        if (mark.isEmpty) {
            prefs.edit().remove(name).apply()
            return
        }
        prefs.edit().putString(
            name,
            JSONObject().apply {
                put("intro", mark.introEndMs)
                put("outro", mark.outroStartMs)
                put("intro_skip", mark.introSkipMs)
                put("outro_skip", mark.outroSkipMs)
            }.toString()
        ).apply()
    }

    fun clear(name: String) {
        if (name.isBlank()) return
        prefs.edit().remove(name).apply()
    }
}
