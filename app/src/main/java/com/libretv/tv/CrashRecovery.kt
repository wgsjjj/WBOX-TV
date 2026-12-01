package com.libretv.tv

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.libretv.tv.data.CrashLog
import com.libretv.tv.data.SourceManager
import com.libretv.tv.shared.appVersion

/**
 * 启动崩溃自愈页。
 *
 * 为什么要有：手机端一旦「崩了就闪退、点开又闪退」，用户根本进不了 App，
 * 既看不到调试日志，也没法把崩溃报告导出来 —— 只能看着图标反复弹回来。
 * 这里在界面起来之前先检查上一份崩溃报告，如果是刚写下的，就直接用
 * **纯 Android View**（不碰 Compose，Compose 崩了就救不回来）把它摊开给用户看：
 * 能复制、能清掉脏源自救、也能硬着头皮继续进。
 *
 * 用原生 View 而不是 Compose 是有意的：这条路径本身可能就是因为 Compose 崩了才走到。
 */
internal fun MainActivity.showCrashRecoveryIfNeeded(): Boolean {
    val file = CrashLog.latestFile() ?: return false
    // 只拦「刚崩过」的。十分钟之前的那是旧账，用户可能已经重启过、也可能换了包，
    // 再拦住只会让人莫名其妙。
    if (System.currentTimeMillis() - file.lastModified() > 10 * 60_000L) return false

    // 崩溃发生在「装上当前这个包之前」的话直接放过。
    // 版本号经常不升（比如同一个 2.6.1 热修了几次），靠报告里的版本名分不清新旧包，
    // 但安装时间是不会骗人的：装了新包还留着旧包的崩溃记录，那份账已经翻篇了。
    val installedAt = runCatching {
        packageManager.getPackageInfo(packageName, 0).lastUpdateTime
    }.getOrDefault(0L)
    if (installedAt > 0L && file.lastModified() < installedAt) return false

    val sp = getSharedPreferences(CRASH_PREFS, Context.MODE_PRIVATE)
    // 同一份报告只展示一次：用户点过「继续使用」之后再启动就不能再拦，
    // 否则会出现「点不掉的自愈页」，比崩溃本身还难受。
    if (sp.getString(KEY_HANDLED, "") == file.name) return false

    val report = runCatching { file.readText() }.getOrNull() ?: return false
    // 先记账再渲染：万一渲染过程中又挂了，下次也不会陷入无限循环
    sp.edit().putString(KEY_HANDLED, file.name).apply()
    setContentView(buildCrashView(report))
    return true
}

private const val CRASH_PREFS = "libretv_crash"
private const val KEY_HANDLED = "handled"

/**
 * 从崩溃报告里抠出最有信息量的几行：
 *  - 异常头（`java.lang.Xxx: 消息`）
 *  - 前两条 `Caused by:`（真正的根因常常在这里）
 *  - 第一处 `com.libretv` 的栈帧（我们自己代码崩在哪一行）
 */
private fun crashSummary(report: String): String {
    val body = report.substringAfter("----- 异常 -----", report)
    val lines = body.lines().map { it.trim() }.filter { it.isNotEmpty() }
    if (lines.isEmpty()) return ""
    val out = mutableListOf<String>()
    lines.firstOrNull { !it.startsWith("at ") }?.let { out.add(it) }
    lines.filter { it.startsWith("Caused by:") }.take(2).forEach { out.add(it) }
    lines.firstOrNull { it.startsWith("at com.libretv") }?.let { out.add(it) }
    return out.distinct().joinToString("\n")
}

private fun MainActivity.buildCrashView(report: String): LinearLayout {
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()

    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Color.parseColor("#14181F"))
        setPadding(dp(18), dp(46), dp(18), dp(20))
    }

    root.addView(TextView(this).apply {
        text = "上次启动异常退出"
        setTextColor(Color.WHITE)
        textSize = 19f
        setTypeface(typeface, Typeface.BOLD)
    })

    root.addView(TextView(this).apply {
        text = "版本 ${appVersion(this@buildCrashView)}。下面是崩溃报告，" +
            "点「复制」发给我就能定位。如果一直起不来，可以清空已导入的源后再进。"
        setTextColor(Color.parseColor("#9AA6B8"))
        textSize = 12.5f
        setLineSpacing(dp(4).toFloat(), 1f)
        setPadding(0, dp(8), 0, dp(12))
    })

    /*
     * 摘要置顶。
     *
     * 崩溃报告动辄几百行，用户举着手机拍屏幕时往往只拍到中间那段框架栈
     * （全是没有信息量的 android.view / androidx.compose 调用），
     * 真正说明问题的就三行：异常类型+消息、Caused by、以及第一处 com.libretv 的代码位置。
     * 所以先把这三行抠出来钉在标题下面，怎么拍都拍得到。
     */
    val summary = crashSummary(report)
    if (summary.isNotBlank()) {
        root.addView(TextView(this).apply {
            text = summary
            setTextColor(Color.parseColor("#FFB4A6"))
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setBackgroundColor(Color.parseColor("#1E2735"))
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).also { it.setMargins(0, 0, 0, dp(10)) })
    }

    val body = TextView(this).apply {
        text = report
        setTextColor(Color.parseColor("#CBD5E1"))
        textSize = 10.5f
        typeface = Typeface.MONOSPACE
        setTextIsSelectable(true)
    }
    val scroll = ScrollView(this).apply {
        addView(body, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        setBackgroundColor(Color.parseColor("#0D1117"))
        setPadding(dp(10), dp(10), dp(10), dp(10))
    }
    root.addView(
        scroll,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
    )

    fun action(text: String, filled: Boolean, onClick: () -> Unit): TextView {
        val tv = TextView(this).apply {
            this.text = text
            gravity = Gravity.CENTER
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(if (filled) Color.parseColor("#0B0F16") else Color.parseColor("#E6ECF4"))
            setBackgroundColor(
                if (filled) Color.parseColor("#E6ECF4") else Color.parseColor("#242C3A")
            )
            setPadding(0, dp(11), 0, dp(11))
            isClickable = true
            setOnClickListener { onClick() }
        }
        root.addView(
            tv,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .also { it.topMargin = dp(9) }
        )
        return tv
    }

    action("复制崩溃报告", filled = true) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        runCatching {
            cm?.setPrimaryClip(ClipData.newPlainText("WBOX 崩溃报告", report))
            Toast.makeText(this, "已复制，粘贴到聊天窗口发给我", Toast.LENGTH_SHORT).show()
        }
    }

    action("继续使用（可能还会崩）", filled = false) {
        recreate()
    }

    action("清空已导入的源并重进", filled = false) {
        // 首页一旦有源就会去渲染海报网格/分类入口，崩溃点常常就在那条路径上。
        // 清空后首页回到「还没有添加点播源」的空态，是能保证进得去的最小配置。
        val sm = SourceManager(this)
        sm.saveVodSources(emptyList())
        sm.saveLiveSources(emptyList())
        Toast.makeText(this, "已清空点播源和直播源，重启后请重新导入", Toast.LENGTH_LONG).show()
        recreate()
    }

    return root
}
