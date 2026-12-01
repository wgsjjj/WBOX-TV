package com.libretv.tv.data

import java.io.File

/**
 * 运行时性能采样（CPU / 内存 / 线程数），给调试日志浮层用。
 *
 * 为什么自己读 `/proc/stat` 而不是用 `Debug.getCpuUsage()`：
 * 后者要传 pid 数组、返回的是「相对某个进程的百分比」，还得自己算差值；
 * `/proc/stat` 的第一行就是全机 jiffies 累计值，两次采样一减就是这段时间的占用率，
 * 逻辑简单、没有权限门槛。
 *
 * 注意这是**整机**占用（含系统和其他 App），不是本进程的。
 * 排查「播放卡」时整机数据反而更有用 —— 能看出是盒子被别的东西吃满了，还是只有我们慢。
 */
object PerfStats {

    private var lastTotal = 0L
    private var lastIdle = 0L

    /** 返回 0~100；第一次调用（没有上一次采样）返回 -1 */
    @Synchronized
    fun cpuPercent(): Int {
        val line = runCatching {
            File("/proc/stat").useLines { seq ->
                seq.firstOrNull { it.startsWith("cpu ") }
            }
        }.getOrNull() ?: return -1

        val parts = line.trim().split(Regex("\\s+"))
        // cpu user nice system idle iowait irq softirq steal ...
        val vals = parts.drop(1).mapNotNull { it.toLongOrNull() }
        if (vals.size < 4) return -1

        val idle = (vals.getOrNull(3) ?: 0L) + (vals.getOrNull(4) ?: 0L)
        val total = vals.sum()

        val dTotal = total - lastTotal
        val dIdle = idle - lastIdle
        lastTotal = total
        lastIdle = idle
        if (lastTotal == total && dTotal <= 0) return -1
        if (dTotal <= 0) return -1
        val busy = (dTotal - dIdle).coerceAtLeast(0)
        return ((busy * 100) / dTotal).toInt().coerceIn(0, 100)
    }

    /** 「已用/上限 MB」 */
    fun memSummary(): String {
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
        val maxMb = rt.maxMemory() / (1024 * 1024)
        return "${usedMb}/${maxMb}MB"
    }

    fun threadCount(): Int = runCatching { Thread.activeCount() }.getOrDefault(0)

    /** 一行摘要：CPU 37% · 内存 512/5800MB · 线程 42 */
    fun summary(): String {
        val cpu = cpuPercent()
        val cpuText = if (cpu < 0) "CPU --" else "CPU $cpu%"
        return "$cpuText · 内存 ${memSummary()} · 线程 ${threadCount()}"
    }
}
