package com.libretv.tv.data

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 上一次进程是**怎么死的** —— 直接问系统要记录。
 *
 * ## 为什么必须做这件事（2026-12-01）
 *
 * 症状：release 包搜索/详情会「闪退」，debug 包不崩，而且 `filesDir/crash/` 里
 * **一份报告都没有**。没有报告只有两种可能：
 *
 * 1. 异常没走到 Java 层（native SIGSEGV），`setDefaultUncaughtExceptionHandler` 根本没被调用；
 * 2. 进程被系统直接干掉（LMK 内存不足 / 被信号杀死），同样跑不到 handler。
 *
 * 这两种情况在 App 内部**无法**用 try/catch 观察，只能靠系统留的记录。
 * Android 11（API 30）起，`ActivityManager.getHistoricalProcessExitReasons()`
 * 会给出每次进程死亡的原因、信号值、PSS/RSS，甚至 **native 崩溃的 tombstone 栈**——
 * 正好就是我们要的「验尸报告」。
 *
 * 我们只读**自己包名**的记录，不需要任何权限。
 *
 * ## 判读
 *
 * | reason | 含义 | 下一步 |
 * |---|---|---|
 * | `REASON_LOW_MEMORY` (3) | 系统内存不足被 LMK 杀 | 不是代码抛异常，查大图/并发/内存峰值 |
 * | `REASON_CRASH_NATIVE` (5) | native 崩溃（.so / QuickJS / FFmpeg） | 看 tombstone 栈里的库名 |
 * | `REASON_SIGNALED` (2) | 被信号杀死，`status` 是信号号 | 6=SIGABRT 11=SIGSEGV 9=SIGKILL |
 * | `REASON_CRASH` (4) | Java 崩溃 | 这种情况本该有崩溃报告，没有说明写盘也失败了 |
 * | `REASON_ANR` (6) | 无响应被杀 | 看主线程栈 |
 *
 * 结果写进 `filesDir/crash/exit-*.txt`，和崩溃报告同目录 ——
 * 「设置 → 导出日志」会把它们一起带出来（`CrashLog.recentReports` 读的就是这个目录）。
 */
object ExitInfo {

    private const val TAG = "退出原因"
    private const val KEEP = 3
    private val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    private val fileStamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)

    /** 抓最近几次进程退出记录，落盘。**会读文件、解析 tombstone，请放后台线程。** */
    fun dump(context: Context) {
        // API 30 以下没有这个接口，直接跳过（老盒子本来也拿不到，只能靠内存快照）
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val text = runCatching { collect(context) }.getOrNull() ?: return
        if (text.isBlank()) return
        runCatching {
            val dir = File(context.filesDir, "crash").apply { mkdirs() }
            File(dir, "exit-${fileStamp.format(Date())}.txt").writeText(text)
            // 只留最近几份，别把磁盘占满
            dir.listFiles { f -> f.isFile && f.name.startsWith("exit-") }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(KEEP)
                ?.forEach { it.delete() }
            DebugLog.log(TAG, "已记录进程退出原因（${text.length} 字）")
        }
    }

    private fun collect(context: Context): String {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val list = am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
        if (list.isEmpty()) return ""

        val sb = StringBuilder()
        sb.appendLine("===== WBOX 进程退出记录（系统提供）=====")
        sb.appendLine("导出时间：${stamp.format(Date())}")
        sb.appendLine("设备：${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        sb.appendLine("ABI：${runCatching { Build.SUPPORTED_ABIS.joinToString(",") }.getOrDefault("?")}")
        sb.appendLine("应用版本：${versionName(context)}")
        sb.appendLine()

        list.forEachIndexed { i, e ->
            sb.appendLine("----- 记录 ${i + 1}（最近的在最上面）-----")
            sb.appendLine("时间：${stamp.format(Date(e.timestamp))}")
            sb.appendLine("进程：${e.processName}（pid ${e.pid}）")
            sb.appendLine("原因：${reasonName(e.reason)}（code=${e.reason}）")
            if (e.reason == ApplicationExitInfo.REASON_SIGNALED ||
                e.reason == ApplicationExitInfo.REASON_CRASH_NATIVE ||
                e.reason == ApplicationExitInfo.REASON_ANR
            ) {
                sb.appendLine("信号：${signalName(e.status)}（${e.status}）")
            }
            sb.appendLine("PSS：${e.pss} KB / RSS：${e.rss} KB")
            runCatching { sb.appendLine("系统描述：${e.description}") }
            sb.appendLine(">>> ${hint(e.reason, e.status)}")
            sb.appendLine()

            /*
             * native 崩溃的 tombstone 栈。这是唯一能看到「崩在哪个 .so」的东西，
             * 只取前 80 行 —— 完整栈动辄上千行，全塞进日志导出页反而没法看。
             */
            runCatching {
                e.traceInputStream?.use { input ->
                    input.bufferedReader().readLines().take(80).forEach { line ->
                        sb.appendLine("    $line")
                    }
                }
            }
            sb.appendLine()
        }
        return sb.toString()
    }

    private fun versionName(context: Context): String = runCatching {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
    }.getOrDefault("?")

    private fun reasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "主动退出"
        ApplicationExitInfo.REASON_SIGNALED -> "被信号杀死"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "内存不足被系统回收"
        ApplicationExitInfo.REASON_CRASH -> "Java 层崩溃"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native 崩溃"
        ApplicationExitInfo.REASON_ANR -> "ANR 无响应"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "初始化失败"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "权限变更"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "资源占用过高"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "用户操作"
        ApplicationExitInfo.REASON_USER_STOPPED -> "被强制停止"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "依赖进程死亡"
        ApplicationExitInfo.REASON_FREEZER -> "被系统冻结"
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> "包状态变化"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "应用被更新"
        else -> "其他（$reason）"
    }

    private fun signalName(sig: Int): String = when (sig) {
        4 -> "SIGILL（非法指令）"
        6 -> "SIGABRT（主动 abort / 断言失败）"
        7 -> "SIGBUS（总线错误，常见于 OOM 时的文件映射）"
        8 -> "SIGFPE（算术异常）"
        9 -> "SIGKILL（被强杀，通常是 LMK）"
        11 -> "SIGSEGV（段错误，空指针/野指针）"
        13 -> "SIGPIPE"
        15 -> "SIGTERM"
        else -> "信号 $sig"
    }

    private fun hint(reason: Int, status: Int): String = when (reason) {
        ApplicationExitInfo.REASON_LOW_MEMORY ->
            "结论：不是代码抛异常，是**系统内存不足**把进程杀了。方向 = 降内存峰值（大图、并发站点数、海报缓存）。"
        ApplicationExitInfo.REASON_CRASH_NATIVE ->
            "结论：**native 崩溃**。看上面 tombstone 里的库名（libquickjs / libffmpeg / lib*.so），" +
                    "定位到具体组件；这类问题 Java 层 try/catch 抓不到，只能从栈看。"
        ApplicationExitInfo.REASON_SIGNALED ->
            if (status == 9) "结论：被 SIGKILL，多半是低内存回收器（或被手动杀进程）。"
            else "结论：被信号杀死，看信号类型判断是野指针(SIGSEGV)还是断言失败(SIGABRT)。"
        ApplicationExitInfo.REASON_CRASH ->
            "结论：Java 层崩溃，但 crash 目录里没有报告 —— 说明写盘那一步也失败了（可能还是内存问题）。"
        ApplicationExitInfo.REASON_ANR ->
            "结论：主线程卡住被系统判 ANR。看是不是在等网络/同步锁。"
        else -> "结论：非常规退出，结合时间和用户操作排查。"
    }
}
