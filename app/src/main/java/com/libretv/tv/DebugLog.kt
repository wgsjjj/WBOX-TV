package com.libretv.tv.data

import android.app.Application
import android.os.Build
import android.os.Process
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * 轻量运行日志，给「调试浮层」用。
 *
 * 只在 [enabled] 为 true 时记录，默认关闭 —— 平时零开销；
 * 出问题时在设置里打开，浮层里就能看到实时的网络请求、播放失败、源加载结果。
 * 只保留最近 [MAX_LINES] 条，环形覆盖，不会占内存。
 */
object DebugLog {

    /*
     * 300 条太少：一次「加订阅 → 预热 → 点播放」就会把启动阶段的预热日志顶掉，
     * 排查时经常「明明有日志却看不到」。放宽到 2000 条（字符串而已，几十 KB）。
     */
    private const val MAX_LINES = 2000
    private const val PREFS = "libretv_debug"
    private const val KEY_ENABLED = "log_enabled"

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val lines = ArrayDeque<String>()

    private var prefs: android.content.SharedPreferences? = null

    @Volatile
    var enabled: Boolean = false
        private set

    /**
     * 恢复上次的开关状态。
     *
     * 为什么要把开关落盘：查问题时最常见的一步就是「打开日志 → 重启 App → 复现」，
     * 开关只在内存的话，一重启日志自己就关了，用户回到设置页发现是关的、
     * 以为没生效，实际什么也没记到。
     */
    fun attach(context: android.content.Context) {
        val p = context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
        prefs = p
        if (p.getBoolean(KEY_ENABLED, false)) {
            enabled = true
            log("日志已开启（从上次的设置恢复）")
        }
    }

    fun enable() {
        enabled = true
        prefs?.edit()?.putBoolean(KEY_ENABLED, true)?.apply()
        log("日志已开启")
    }

    /** 关掉悬浮窗时一起停掉记录，别让它在后台空跑（日志内容保留，下次打开还在） */
    fun disable() {
        enabled = false
        prefs?.edit()?.putBoolean(KEY_ENABLED, false)?.apply()
    }

    fun log(message: String) {
        if (!enabled) return
        val line = timeFormat.format(Date()) + "  " + message.replace("\n", " ").take(320)
        synchronized(lines) {
            lines.addLast(line)
            while (lines.size > MAX_LINES) lines.removeFirst()
        }
    }

    fun log(tag: String, message: String) = log("[$tag] $message")

    /**
     * 延迟拼接版：日志关着的时候连字符串都不会拼。
     *
     * 高频路径（播放进度轮询、SSDP 收包、代理转发）必须用这个 ——
     * `log("CAST", "位置 $pos / $dur")` 这种写法即使日志关着也要每次拼一次字符串，
     * 一秒几次看不出来，400ms 一次的轮询跑两小时就是几万次无用分配。
     */
    inline fun d(tag: String, msg: () -> String) {
        if (enabled) log("[$tag] " + msg())
    }

    /**
     * 把异常打成人能看懂、且能定位的几行。
     *
     * 为什么需要它：media3 把渲染器里抛的 RuntimeException 统一包成
     * `ERROR_CODE_FAILED_RUNTIME_CHECK`，文案只有一句 "Unexpected runtime error"，
     * 真正的原因藏在 cause 链里（比如 IllegalStateException: Surface 已释放）。
     * 只打最外层等于什么都没打。
     *
     * 输出三段：
     *  1. 外层：类名 + message
     *  2. cause 链逐层往下（最多 5 层，每层截断，避免一行塞不下）
     *  3. 最深层的前 8 帧堆栈 —— 一眼看出是哪个库/哪一步炸的
     */
    fun throwable(tag: String, t: Throwable?) {
        if (!enabled || t == null) return
        log("[$tag] 异常 ${t.javaClass.name}: ${(t.message ?: "(无 message)").take(200)}")
        var cause = t.cause
        var depth = 1
        while (cause != null && depth <= 5) {
            if (cause !== t) {
                log("[$tag]   ↳ 原因$depth ${cause.javaClass.name}: ${(cause.message ?: "(无 message)").take(200)}")
            }
            cause = cause.cause
            depth++
        }
        // 最深层才有真正的出错点，外层通常只是包装
        var deepest: Throwable = t
        while (deepest.cause != null && deepest.cause !== deepest) deepest = deepest.cause!!
        deepest.stackTrace.take(8).forEach { log("[$tag]   at $it") }
    }

    /** 网络请求：成功/失败都记一条，带耗时 */
    fun net(url: String, code: Int, costMs: Long) =
        log("HTTP $code ${costMs}ms ${shortUrl(url)}")

    fun netFail(url: String, e: Exception, costMs: Long) =
        log("HTTP 失败 ${costMs}ms ${shortUrl(url)} ${e.javaClass.simpleName}: ${(e.message ?: "").take(80)}")

    fun linesSnapshot(): List<String> = synchronized(lines) { lines.toList() }

    /**
     * 导出成纯文本，给「导出日志」按钮写文件用。
     *
     * [header] 塞设备/版本/解码方式这类信息 —— 单独发一份日志出来时，
     * 没有这些参数基本没法判断问题出在哪。
     */
    fun exportText(header: String = ""): String {
        val sb = StringBuilder()
        sb.appendLine("===== WBOX 调试日志 =====")
        sb.appendLine("导出时间：" + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
        if (header.isNotBlank()) {
            sb.appendLine()
            sb.appendLine(header)
        }
        val snapshot = synchronized(lines) { lines.toList() }
        sb.appendLine()
        sb.appendLine("----- 日志（旧 → 新，共 ${snapshot.size} 条）-----")
        if (snapshot.isEmpty()) {
            sb.appendLine("（无。运行日志需要在「设置 → 调试」里打开后才记录，崩溃报告不受此影响）")
        }
        snapshot.forEach { sb.appendLine(it) }

        /*
         * 合并崩溃报告（用户 2026-12-01：「崩溃后没有日志、导出也没内容」）。
         *
         * 崩溃报告是**常驻磁盘**的，和「是否开过调试」无关；
         * 原来导出只吐内存缓冲，等于把最有价值的那份丢了。
         */
        CrashLog.recentReports(3).forEachIndexed { i, report ->
            sb.appendLine()
            sb.appendLine("----- 崩溃报告 ${i + 1} -----")
            sb.appendLine(report)
        }
        return sb.toString()
    }

    fun clear() = synchronized(lines) { lines.clear() }

    /** URL 太长，只留 host + 路径前 70 字，query 直接丢掉 */
    private fun shortUrl(url: String): String {
        val noQuery = url.substringBefore("?")
        val host = noQuery.substringAfter("://", "")
        return host.take(90)
    }
}

/**
 * 崩溃日志落盘。
 *
 * 电视盒子上闪退最难查：多数人没开 adb，DebugLog 又是纯内存的环形缓冲，
 * 进程一死就什么都没了。这里接管未捕获异常，把设备信息 + 完整堆栈写进
 * filesDir/crash/，下次启动在「设置 → 调试」里能直接导出成 txt。
 *
 * 只做记录和交还，不改变崩溃行为（交给系统默认 handler 继续走闪退流程）。
 */
object CrashLog {

    private const val MAX_FILES = 5
    private const val MAX_CHARS = 120_000
    private val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    private val fileStamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)

    @Volatile
    private var dir: File? = null
    private var appVersion: String = "?"

    /**
     * 读最近几份崩溃报告（新 → 旧），给「导出日志」合并用。
     *
     * 用户 2026-12-01 反馈「设置里的崩溃日志导出没内容」：
     * 导出的实现只读内存环形缓冲，而缓冲**只有开启调试时才记录** ——
     * 崩溃发生前用户根本不会去开调试，导出自然是空的。
     * 崩溃文件是常驻磁盘的，必须合并进来。
     */
    fun recentReports(limit: Int = 3): List<String> {
        val d = dir ?: return emptyList()
        return runCatching {
            d.listFiles { f -> f.isFile && f.name.endsWith(".txt", true) }
                ?.sortedByDescending { it.lastModified() }
                ?.take(limit)
                ?.mapNotNull { f -> runCatching { f.readText() }.getOrNull() }
                .orEmpty()
        }.getOrDefault(emptyList())
    }

    /**
     * 运行现场快照。
     *
     * 为什么需要：native 崩溃 / OOM 时进程被系统直接干掉，
     * `Thread.setDefaultUncaughtExceptionHandler` 一行都跑不到，
     * 磁盘上什么都不会留下。这种情形只有**提前写**才有证据。
     */
    fun snapshot(app: Application, reason: String) {
        runCatching {
            val rt = Runtime.getRuntime()
            val usedMb = (rt.totalMemory() - rt.freeMemory()) / 1024 / 1024
            val totalMb = rt.totalMemory() / 1024 / 1024
            val maxMb = rt.maxMemory() / 1024 / 1024
            val sb = StringBuilder()
            sb.appendLine("===== WBOX 运行快照 =====")
            sb.appendLine("时间：${stamp.format(Date())}")
            sb.appendLine("原因：$reason")
            sb.appendLine()
            sb.appendLine("已用堆：$usedMb MB / 当前堆 $totalMb MB / 上限 $maxMb MB")
            sb.appendLine("可用处理器：${Runtime.getRuntime().availableProcessors()}")
            sb.appendLine("活跃线程：${Thread.activeCount()}")
            sb.appendLine("Android：${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            sb.appendLine("机型：${Build.MANUFACTURER} ${Build.MODEL}")
            sb.appendLine()
            runCatching {
                sb.appendLine("TVBox 站点：${com.libretv.tv.data.spider.SpiderSites.list(app).size} 个")
                sb.appendLine("订阅：${com.libretv.tv.data.spider.SpiderSubs.list(app).size} 条")
            }
            runCatching {
                val jars = com.libretv.tv.data.spider.SpiderJars.dir(app)
                    .listFiles()?.count { it.name.endsWith(".jar") } ?: 0
                sb.appendLine("本地 jar：$jars 个")
            }

            val d = dir ?: File(app.filesDir, "crash").apply { mkdirs() }
            d.mkdirs()
            val f = File(d, "snapshot-${fileStamp.format(Date())}.txt")
            f.writeText(sb.toString())
            // 只留最近 3 份，别把磁盘占满
            d.listFiles { x -> x.isFile && x.name.startsWith("snapshot-") }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(3)
                ?.forEach { it.delete() }
        }
    }

    fun install(app: Application) {
        dir = File(app.filesDir, "crash")
        appVersion = runCatching {
            @Suppress("DEPRECATION")
            app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "?"
        }.getOrDefault("?")
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, ex ->
            runCatching { write(thread, ex) }
            if (previous != null) {
                previous.uncaughtException(thread, ex)
            } else {
                Process.killProcess(Process.myPid())
                kotlin.system.exitProcess(10)
            }
        }
    }

    private fun write(thread: Thread, ex: Throwable) {
        val d = dir ?: return
        d.mkdirs()
        val stack = StringWriter().also { ex.printStackTrace(PrintWriter(it)) }.toString()
        val abis = runCatching { Build.SUPPORTED_ABIS.joinToString(",") }.getOrDefault("?")
        val is64 = runCatching {
            Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()
        }.getOrDefault(false)

        val text = buildString {
            appendLine("===== WBOX 崩溃报告 =====")
            appendLine("时间：${stamp.format(Date())}")
            appendLine("线程：${thread.name}")
            appendLine()
            appendLine("----- 设备 -----")
            appendLine("厂商/型号：${Build.MANUFACTURER} / ${Build.MODEL} / ${Build.DEVICE}")
            appendLine("主板/硬件：${Build.BOARD} / ${Build.HARDWARE}")
            appendLine("Android：${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("支持的 ABI：$abis")
            appendLine("64 位：$is64")
            appendLine("应用版本：$appVersion")
            appendLine()
            // 原生库加载失败一眼就能看出来，不用用户自己猜是不是 ARM 不兼容
            if (ex is UnsatisfiedLinkError || stack.contains("UnsatisfiedLinkError")) {
                appendLine(">>> 结论提示：出现 UnsatisfiedLinkError，是 .so 原生库加载失败（架构/解码库问题）。")
            } else if (ex is OutOfMemoryError || stack.contains("OutOfMemoryError")) {
                appendLine(">>> 结论提示：OutOfMemoryError，内存不足，多为海报缓存或大图解码撑爆。")
            } else {
                appendLine(">>> 未见原生库加载失败 / OOM 标志，多半是代码逻辑异常，不是架构不兼容。")
            }
            appendLine()
            appendLine("----- 异常 -----")
            appendLine(stack.take(MAX_CHARS))
            appendLine()
            appendLine("----- 崩溃前运行日志（需先打开调试日志才有内容）-----")
            DebugLog.linesSnapshot().forEach { appendLine(it) }
        }

        File(d, "crash-${fileStamp.format(Date())}.txt").writeText(text)
        // 只留最近几份，别把盒子的小存储写满
        d.listFiles()?.filter { it.isFile && it.name.startsWith("crash-") }
            ?.sortedByDescending { it.name }
            ?.drop(MAX_FILES)
            ?.forEach { runCatching { it.delete() } }
    }

    /** 最近一份崩溃报告全文；没有就返回 null */
    fun latest(): String? {
        val f = dir?.listFiles()
            ?.filter { it.isFile && it.name.startsWith("crash-") }
            ?.maxByOrNull { it.name } ?: return null
        return runCatching { f.readText() }.getOrNull()
    }

    /**
     * 最近一份崩溃报告的文件。
     *
     * 启动时靠它的 lastModified 判断「是不是刚刚崩过」——
     * 崩了就闪退的机器，用户连界面都进不去，只能让下次启动先把报告摆出来。
     */
    fun latestFile(): File? = dir?.listFiles()
        ?.filter { it.isFile && it.name.startsWith("crash-") }
        ?.maxByOrNull { it.lastModified() }

    /** 给设置页显示的一行摘要：异常类型 + 时间 */
    fun summary(): String? {
        val t = latest() ?: return null
        val first = t.lineSequence()
            .firstOrNull { it.startsWith("java.") || it.startsWith("kotlin.") || it.contains("Error:") || it.contains("Exception:") }
            ?.trim().orEmpty()
        val time = t.lineSequence().firstOrNull { it.startsWith("时间：") }?.removePrefix("时间：").orEmpty()
        return "$time  $first".take(160)
    }

    fun clear() {
        dir?.listFiles()?.filter { it.name.startsWith("crash-") }
            ?.forEach { runCatching { it.delete() } }
    }
}
