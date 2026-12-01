package com.libretv.tv.shared

import android.content.Context

/**
 * 手机端自己的偏好设置。
 *
 * 和 TV 的 `libretv_settings` 分开存：手机和电视是两台设备，各存各的，
 * 用户在一台上关了网速显示，不该连带把另一台也关掉。
 */
object PhonePrefs {

    private const val PREFS = "libretv_phone"

    private const val KEY_PLAYER_CLOCK = "player_clock"
    private const val KEY_PLAYER_SPEED = "player_speed"
    private const val KEY_SEEK_STEP = "player_seek_step"
    private const val KEY_RATE = "player_rate"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 播放页右上角的时钟。默认开：横屏看片不看手机，抬头能看见几点 */
    fun clock(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PLAYER_CLOCK, true)

    fun setClock(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_PLAYER_CLOCK, on).apply()
    }

    /** 播放页右上角的实时网速。默认开：卡不卡一眼能看出是网还是源 */
    fun speed(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PLAYER_SPEED, true)

    fun setSpeed(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_PLAYER_SPEED, on).apply()
    }

    /** 快进/快退一次跳多少秒，默认 10 秒（和按钮上的图标一致） */
    fun seekStep(context: Context): Int =
        prefs(context).getInt(KEY_SEEK_STEP, 10).coerceIn(5, 60)

    fun setSeekStep(context: Context, seconds: Int) {
        prefs(context).edit().putInt(KEY_SEEK_STEP, seconds.coerceIn(5, 60)).apply()
    }

    /**
     * 播放倍速，默认 1.0。
     *
     * 记下来是有用的：追剧时用户往往整部都用 1.25 或 1.5 倍，
     * 每次进来都退回 1 倍、每次都要重设一遍很烦。
     */
    fun rate(context: Context): Float =
        prefs(context).getFloat(KEY_RATE, 1f).coerceIn(0.5f, 3f)

    fun setRate(context: Context, rate: Float) {
        prefs(context).edit().putFloat(KEY_RATE, rate.coerceIn(0.5f, 3f)).apply()
    }

    // ==================== 搜索页 ====================

    private const val KEY_SEARCH_HISTORY = "search_history"
    private const val KEY_HOT_WORDS = "search_hot_words"
    private const val KEY_HOT_WORDS_TS = "search_hot_words_ts"

    /** 搜索历史，最近搜的在前。片名里不会有换行，用 \n 拼串比 JSON 省事 */
    fun searchHistory(context: Context): List<String> =
        prefs(context).getString(KEY_SEARCH_HISTORY, "").orEmpty()
            .split("\n").filter { it.isNotBlank() }

    /** 记一条历史：去重后放最前，最多留 12 条（再多手机上一屏也放不下） */
    fun addSearchHistory(context: Context, word: String) {
        val w = word.trim()
        if (w.isEmpty()) return
        val list = (listOf(w) + searchHistory(context).filter { it != w }).take(12)
        prefs(context).edit().putString(KEY_SEARCH_HISTORY, list.joinToString("\n")).apply()
    }

    fun clearSearchHistory(context: Context) {
        prefs(context).edit().remove(KEY_SEARCH_HISTORY).apply()
    }

    /**
     * 搜索推荐词的池子（豆瓣 + 猫眼片名）。
     *
     * 落盘是为了「秒铺」：搜索页很可能是用户点进来就走的页面，
     * 每次都等两三秒网络才知道推荐什么，还不如先显示上一批。
     */
    fun hotWords(context: Context): List<String> =
        prefs(context).getString(KEY_HOT_WORDS, "").orEmpty()
            .split("\n").filter { it.isNotBlank() }

    fun hotWordsTime(context: Context): Long = prefs(context).getLong(KEY_HOT_WORDS_TS, 0L)

    fun setHotWords(context: Context, words: List<String>) {
        prefs(context).edit()
            .putString(KEY_HOT_WORDS, words.take(300).joinToString("\n"))
            .putLong(KEY_HOT_WORDS_TS, System.currentTimeMillis())
            .apply()
    }

    // ==================== 直播：记住上次能播的线路 ====================

    private const val KEY_LIVE_LAST_CHANNEL = "live_last_channel"
    private const val PREFIX_LIVE_LINE = "live_line_"
    private const val PREFIX_LIVE_BAD = "live_bad_"
    private const val MAX_BAD_LINES = 8

    /** 台名可能很长、也可能带换行，做 key 时统一截一下 */
    private fun lineKey(prefix: String, channel: String): String =
        prefix + channel.trim().take(80)

    /** 冷启动时回到上次看的台：liveState 是 remember，进程重建之后就是空的 */
    fun liveLastChannel(context: Context): String =
        prefs(context).getString(KEY_LIVE_LAST_CHANNEL, "").orEmpty()

    fun setLiveLastChannel(context: Context, channel: String) {
        if (channel.isBlank()) return
        prefs(context).edit().putString(KEY_LIVE_LAST_CHANNEL, channel.trim()).apply()
    }

    /**
     * 上次确认出过画面的线路，格式「序号\n地址」。
     * 存地址为主：直播源刷新之后线路顺序常变，光记序号会选错；
     * 序号留作地址带了动态 token、精确匹配不上时的兜底。
     */
    fun liveLine(context: Context, channel: String): String =
        prefs(context).getString(lineKey(PREFIX_LIVE_LINE, channel), "").orEmpty()

    fun setLiveLine(context: Context, channel: String, index: Int, url: String) {
        if (channel.isBlank() || url.isBlank()) return
        prefs(context).edit()
            .putString(lineKey(PREFIX_LIVE_LINE, channel), "$index\n$url")
            .apply()
    }

    fun clearLiveLine(context: Context, channel: String) {
        prefs(context).edit().remove(lineKey(PREFIX_LIVE_LINE, channel)).apply()
    }

    /** 最近试过但没画面 / 报错的线路，逗号不用，地址里可能带各种符号，统一用换行 */
    fun badLiveLines(context: Context, channel: String): Set<String> =
        prefs(context).getString(lineKey(PREFIX_LIVE_BAD, channel), "").orEmpty()
            .split("\n").filter { it.isNotBlank() }.toSet()

    fun addBadLiveLine(context: Context, channel: String, url: String) {
        if (channel.isBlank() || url.isBlank()) return
        // Set 没有 takeLast，先转 List；顺手把这次的地址挪到末尾（最近失败的排最后）
        val kept = (badLiveLines(context, channel).filter { it != url } + url)
            .takeLast(MAX_BAD_LINES)
        prefs(context).edit()
            .putString(lineKey(PREFIX_LIVE_BAD, channel), kept.joinToString("\n"))
            .apply()
    }

    /** 有一条线路稳定播出来之后，之前的失败记录就没意义了，全清掉 */
    fun clearBadLiveLines(context: Context, channel: String) {
        prefs(context).edit().remove(lineKey(PREFIX_LIVE_BAD, channel)).apply()
    }
}
