package com.libretv.tv.data

/**
 * 全局后台任务闸门。
 *
 * ## 为什么要它（用户 2026-11-28 要求）
 *
 * 「进入隐藏入口（体育）其他线程都应该停掉，专注解析探测线路」
 *
 * App 里有大量后台任务在跑：豆瓣榜单预取、分类列表刷新、海报预热、台标轮询、
 * 详情预取、jar 预热……平时这些任务不碍事，但体育页要**逐条嗅探线路**
 * （每个 WebView 要渲染 6 秒左右），这时候任何抢带宽/抢 CPU 的后台任务
 * 都会让线路加载明显变慢。
 *
 * 这个对象就是那个「总闸」：体育页面进入时调 [pause]，退出时调 [resume]。
 * 所有后台任务在启动前检查 [paused]，暂停期间直接跳过。
 *
 * ## 为什么不用「取消协程」那一套
 *
 * 那些任务分散在十几个文件里，各自有自己的 scope，没有统一的 parent Job 可以
 * 一口气 cancel。改成每个都接一个暂停开关是侵入最小的做法 ——
 * 只在**任务入口**加一个 `if (BgGate.paused) return`，不改它们内部的执行逻辑，
 * 恢复后下次调用照常工作。
 *
 * ## 边界
 *
 * - 已经在跑的任务**不会被打断**（那需要每个任务自己支持取消），
 *   但它们本来就快结束了；真正影响体验的是「不断有新任务冒出来抢资源」。
 * - 体育页自己的解析**不看这个开关** —— 它是被保护的对象，不是要暂停的对象。
 */
object BgGate {

    /**
     * 后台任务是否暂停。
     *
     * `@Volatile`：读取发生在各个线程（IO 池、协程、CoroutineDispatcher），
     * 写入来自主线程。不加这个字段可能读到旧值，导致暂停后任务还在跑。
     */
    @Volatile
    var paused: Boolean = false
        private set

    /** 谁让它暂停的（调试用：只允许体育页这个来源，避免互相覆盖） */
    private val holders = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * 申请暂停。
     *
     * 用「持有者集合」而不是单个布尔量：万一有两个页面同时要求暂停
     * （比如体育页里又嵌了别的重活页面），其中一个先退出就把闸门打开会导致另一个失效。
     * 现在只有所有持有者都释放了才真正 resume。
     *
     * @param tag 持有者标识，同 tag 重复调用是幂等的
     */
    fun pause(tag: String) {
        holders[tag] = System.currentTimeMillis()
        paused = true
        DebugLog.log("BgGate", "后台任务暂停（$tag 申请，当前持有者 ${holders.keys}）")
    }

    /** 释放暂停 */
    fun resume(tag: String) {
        holders.remove(tag)
        paused = holders.isNotEmpty()
        DebugLog.log(
            "BgGate",
            if (paused) "后台任务仍暂停（剩余持有者 ${holders.keys}）"
            else "后台任务恢复"
        )
    }

    /**
     * 后台任务入口处的快捷守卫。
     *
     * 用法：`suspend fun 某预取() { if (BgGate.skip()) return; ... }`
     *
     * 用函数而不是直接读 `paused`，是为了以后想在跳过时打点统计，
     * 不用把调用点全改一遍。
     */
    fun skip(): Boolean = paused
}
