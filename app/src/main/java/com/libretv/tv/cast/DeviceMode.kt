package com.libretv.tv.cast

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 判断当前跑在电视上还是手机上。
 *
 * 最早的版本只看 `FEATURE_LEANBACK`，太窄：不少国产盒子（尤其是刷过机的）
 * 根本不声明这个 feature，于是被当成手机，装到电视上就出竖屏界面。
 *
 * 现在改成**打分制**，思路和 HGTV 那类双端 App 一致：
 * 每命中一条电视特征加几分，达到阈值就判电视；另外补一条「大屏 + 没有触摸」
 * 的兜底，专门覆盖那些什么特征都不声明、但确实是一块电视的老盒子。
 *
 * 用户还能手动覆盖（[setForm]）—— 判定再准也有例外，
 * 给个「强制按电视/手机显示」的开关，比让他重装一次强。
 */
object DeviceMode {

    const val FORM_AUTO = "auto"
    const val FORM_TV = "tv"
    const val FORM_PHONE = "phone"

    private const val PREFS = "libretv_ui"
    private const val KEY_FORM = "device_form"

    /** 判定结果，调试页和设置页都把 [hits] 打出来，判错时能一眼看出是哪条命中的 */
    data class Verdict(
        val score: Int,
        val hits: List<String>,
        val diagDp: Float,
        val hasTouch: Boolean
    ) {
        val isTv: Boolean
            get() = score >= 3 || (!hasTouch && diagDp >= 600f)
    }

    /** 用户手动指定的形态：auto / tv / phone */
    fun form(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_FORM, FORM_AUTO) ?: FORM_AUTO

    fun setForm(context: Context, form: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_FORM, form).apply()
    }

    /** 手动指定优先，auto 才走自动判定 */
    fun isTv(context: Context): Boolean = when (form(context)) {
        FORM_TV -> true
        FORM_PHONE -> false
        else -> detect(context).isTv
    }

    fun isPhone(context: Context): Boolean = !isTv(context)

    fun detect(context: Context): Verdict {
        val pm = context.packageManager
        var score = 0
        val hits = ArrayList<String>(6)

        // ① 系统自己说这是电视 —— 最硬的证据
        val uiMode = context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
        if (uiMode == Configuration.UI_MODE_TYPE_TELEVISION) {
            score += 4
            hits.add("uiMode=tv")
        }

        // ② 声明了 Leanback（Google 的电视规范）
        if (hasFeature(pm, PackageManager.FEATURE_LEANBACK)) {
            score += 4
            hits.add("leanback")
        }

        // ③ 老式电视 feature，很多国产盒子只声明这个
        if (hasFeature(pm, "android.hardware.type.television")) {
            score += 3
            hits.add("television")
        }

        // ④ 没有触摸屏：电视和盒子的共同特征
        val hasTouch = hasFeature(pm, PackageManager.FEATURE_TOUCHSCREEN) ||
                hasFeature(pm, "android.hardware.faketouch")
        if (!hasTouch) {
            score += 3
            hits.add("no-touch")
        }

        // ⑤ 设备名里带 tv / box / stb 这类词，弱证据，只加 1 分
        val brand = listOf(Build.DEVICE, Build.BOARD, Build.MODEL, Build.MANUFACTURER)
            .joinToString(" ").lowercase()
        if (TV_WORDS.any { brand.contains(it) }) {
            score += 1
            hits.add("brand")
        }

        val diagDp = diagonalDp(context)
        return Verdict(score = score, hits = hits, diagDp = diagDp, hasTouch = hasTouch)
    }

    private val TV_WORDS = listOf("ott", "tvbox", "stb", "tv", "box", "droidtv")

    private fun hasFeature(pm: PackageManager, name: String): Boolean =
        runCatching { pm.hasSystemFeature(name) }.getOrDefault(false)

    /**
     * 屏幕对角线（dp）。
     *
     * 用真实分辨率除密度算，不看 `densityDpi` 的归类 ——
     * 电视盒子经常把 density 报成 160 或 213 这种奇怪值，
     * 用它算出来的尺寸和实际差得远。xdpi/ydpi 缺失时退回 densityDpi。
     */
    fun diagonalDp(context: Context): Float {
        val dm = DisplayMetrics()
        runCatching {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
        }.onFailure {
            dm.setTo(context.resources.displayMetrics)
        }
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        if (w <= 0f || h <= 0f) return 0f
        val xdpi = if (dm.xdpi > 0f) dm.xdpi else dm.densityDpi.toFloat()
        val ydpi = if (dm.ydpi > 0f) dm.ydpi else dm.densityDpi.toFloat()
        if (xdpi <= 0f || ydpi <= 0f) return 0f
        // 英寸对角线 → dp（1 英寸 = 160dp）
        val inch = sqrt((w / xdpi) * (w / xdpi) + (h / ydpi) * (h / ydpi))
        return inch * 160f
    }

    /** 给设置页显示的一行说明，比如「电视 · uiMode=tv, leanback, no-touch」 */
    fun describe(context: Context): String {
        val v = detect(context)
        val head = if (v.isTv) "电视" else "手机"
        val detail = if (v.hits.isEmpty()) "未命中电视特征" else v.hits.joinToString(", ")
        val size = if (v.diagDp > 0f) " · ${v.diagDp.toInt()}dp" else ""
        return "$head · $detail$size"
    }

    /** 短边像素：判断是不是手机竖屏布局（横屏时也要算对） */
    fun shortSideDp(context: Context): Float {
        val dm = context.resources.displayMetrics
        val w = dm.widthPixels / dm.density
        val h = dm.heightPixels / dm.density
        return min(w, h)
    }
}
