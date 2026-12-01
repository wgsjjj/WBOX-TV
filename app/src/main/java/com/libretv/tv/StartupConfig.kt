package com.libretv.tv.data

import android.content.Context

/**
 * 启动行为：启动页面 / 开机自启 / 上次看的直播频道。
 *
 * 单独一份 prefs（libretv_startup），不和源配置、播放配置混在一起 ——
 * 换源、清缓存都不该把「开机自启」这种偏好带走。
 */
class StartupConfig(ctx: Context) {

    private val prefs = ctx.applicationContext
        .getSharedPreferences("libretv_startup", Context.MODE_PRIVATE)

    /** 启动页面（冷启动 / 开机自启时决定先落到哪个 tab） */
    var page: StartupPage
        get() = StartupPage.of(prefs.getString(KEY_PAGE, null))
        set(v) {
            prefs.edit().putString(KEY_PAGE, v.key).apply()
        }

    /** 开机自启：开机后自动打开 App 并进入上次看的频道 */
    var bootAutoStart: Boolean
        get() = prefs.getBoolean(KEY_BOOT, false)
        set(v) {
            prefs.edit().putBoolean(KEY_BOOT, v).apply()
        }

    /** 上次看的频道名（给界面看，也是换源后找不到 url 时的兜底） */
    var lastChannelName: String
        get() = prefs.getString(KEY_CH_NAME, "").orEmpty()
        set(v) {
            prefs.edit().putString(KEY_CH_NAME, v).apply()
        }

    /** 上次看的频道地址（换台时记一份，下次开机按它精确定位） */
    var lastChannelUrl: String
        get() = prefs.getString(KEY_CH_URL, "").orEmpty()
        set(v) {
            prefs.edit().putString(KEY_CH_URL, v).apply()
        }

    /** 起播一个直播频道时调用：只记名字和地址，别的不碰 */
    fun rememberChannel(name: String, url: String) {
        if (name.isBlank() || url.isBlank()) return
        prefs.edit()
            .putString(KEY_CH_NAME, name)
            .putString(KEY_CH_URL, url)
            .apply()
    }

    fun clearChannel() {
        prefs.edit().remove(KEY_CH_NAME).remove(KEY_CH_URL).apply()
    }

    private companion object {
        const val KEY_PAGE = "page"
        const val KEY_BOOT = "boot"
        const val KEY_CH_NAME = "last_ch_name"
        const val KEY_CH_URL = "last_ch_url"
    }
}

/**
 * 启动页面。
 *
 * 只决定「打开 App 先看到什么」，不锁死导航：进直播之后照样能返回首页。
 * [LIVE] 会去找上次那个台，找不到（换源、下架）就退回第一个频道。
 */
enum class StartupPage(val key: String, val label: String, val desc: String) {
    HOME("home", "首页 · 推荐", "打开就是推荐片单"),
    LIVE("live", "直播 · 上次频道", "直接起播上次看的那个台"),
    LIVE_LIST("live_list", "直播 · 频道列表", "进直播页，自己挑台");

    companion object {
        // 不用 Kotlin 1.9 的 entries，这个工程还在老编译器上
        fun of(key: String?): StartupPage = values().firstOrNull { it.key == key } ?: HOME
    }
}
