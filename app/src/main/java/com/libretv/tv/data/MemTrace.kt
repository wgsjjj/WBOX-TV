package com.libretv.tv.data

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 搜索过程的内存/线程轨迹 —— **崩之前**就把现场留在磁盘上。
 *
 * ## 为什么需要
 *
 * release 包搜索会闪退，但 `filesDir/crash/` 里没有崩溃报告：
 * 说明进程是被系统直接干掉的（native 崩溃或 LMK 回收），
 * `Thread.setDefaultUncaughtExceptionHandler` 一行都跑不到。
 *
 * 这种死法在 App 内部**抓不到异常**，唯一能做的是「边跑边记」：
 * 每完成一个站就记一次堆用量、线程数、当前站点，写到磁盘。
 * 下次崩了，这份文件的最后几行就是死亡瞬间的现场 ——
 * 如果最后一行是 `堆 248/256 MB`，那就是 OOM；如果堆还很宽松就没了，
 * 那就是 native 崩溃（配合 [ExitInfo] 的 tombstone 一起看）。
 *
 * ## 写盘开销
 *
 * 一轮搜索最多几十次记录，按 250ms 去抖，实际写盘 5~10 次，
 * 每次几百字节，对闪存没有压力。文件固定一个（`trace-last.txt`，覆盖写），
 * 永远不会越攒越多。
 */
object MemTrace {

    private const val TAG = "内存轨迹"
    private const val MAX_LINES = 240
    private const val FLUSH_INTERVAL_MS = 250L
    private val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    @Volatile
    private var dir: File? = null

    private val lines = ArrayDeque<String>()
    private var lastFlushAt = 0L

    fun init(context: Context) {
        dir = File(context.filesDir, "crash").apply { mkdirs() }
    }

    /** 开始一轮记录：清空缓冲，写标题。 */
    @Synchronized
    fun begin(context: Context, title: String) {
        if (dir == null) init(context)
        lines.clear()
        lines.addLast("===== $title =====")
        lines.addLast("开始：${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}")
        lines.addLast("设备：${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} / SDK ${android.os.Build.VERSION.SDK_INT}")
        lines.addLast(usage())
        flush(force = true)
    }

    /** 记一行（带当前内存状态）。 */
    @Synchronized
    fun step(message: String) {
        val sb = StringBuilder()
        sb.append('[').append(stamp.format(Date())).append("] ")
        sb.append(message)
        sb.append("  |  ")
        sb.append(usage())
        append(sb.toString())
    }

    /** 结束一轮。 */
    @Synchronized
    fun end(message: String = "本轮结束") {
        append("[$  ${stamp.format(Date())}] $message")
        flush(force = true)
    }

    private fun append(line: String) {
        lines.addLast(line)
        while (lines.size > MAX_LINES) lines.removeFirst()
        val now = System.currentTimeMillis()
        if (now - lastFlushAt >= FLUSH_INTERVAL_MS) flush()
    }

    private fun usage(): String = runCatching {
        val rt = Runtime.getRuntime()
        val used = (rt.totalMemory() - rt.freeMemory()) / 1024 / 1024
        val total = rt.totalMemory() / 1024 / 1024
        val max = rt.maxMemory() / 1024 / 1024
        "堆 $used/$total MB（上限 $max）  线程 ${Thread.activeCount()}"
    }.getOrDefault("堆 ?")

    private fun flush(force: Boolean = false) {
        val d = dir ?: return
        if (!force && System.currentTimeMillis() - lastFlushAt < FLUSH_INTERVAL_MS) return
        lastFlushAt = System.currentTimeMillis()
        runCatching {
            d.mkdirs()
            // 固定文件名 + 覆盖写：文件只有一个，不会越攒越多，
            // 和崩溃报告同目录，「导出日志」会一起带出来
            File(d, "trace-last.txt").writeText(lines.joinToString("\n"))
        }.onFailure {
            DebugLog.log(TAG, "轨迹写盘失败：${it.javaClass.simpleName}")
        }
    }
}
