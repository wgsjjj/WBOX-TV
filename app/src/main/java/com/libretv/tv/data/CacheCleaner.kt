package com.libretv.tv.data

import android.content.Context

/**
 * 一键清缓存。
 *
 * ## 用户 2026-11-29 要求
 *
 * 「设置里增加清除缓存按钮，一切回到初始状态」
 *
 * ## 清什么 / 不清什么
 *
 * 清（都是**可以重新拉回来**的派生数据）：
 * - 解析出来的播放地址（最容易命中坏地址）
 * - 详情落盘缓存
 * - 首页 / 分类页快照
 * - 图片缓存（海报、台标）
 * - 赛事页的分类缓存和比赛详情缓存
 * - 网页嗅探结果缓存
 * - spider 运行时（classloader 和站点实例）
 * - 搜索历史
 *
 * **不清**（用户自己攒的东西）：
 * - 订阅（影视 / 赛事）
 * - 点播源、直播源
 * - 收藏、播放历史
 * - 家长控制、播放设置等配置项
 *
 * 这样「回到初始状态」指的是**数据重新拉一遍**，而不是把用户配过的东西全清掉 ——
 * 后者一旦误点代价太大（订阅地址要重新找、收藏全丢）。
 */
object CacheCleaner {

    /** 清理结果：成功的项、失败的项（失败不阻断其余项） */
    data class Report(
        val ok: MutableList<String> = mutableListOf(),
        val failed: MutableList<String> = mutableListOf()
    ) {
        val summary: String
            get() = buildString {
                append("已清理 ${ok.size} 项")
                if (failed.isNotEmpty()) append("，${failed.size} 项失败（${failed.joinToString("、")}）")
            }
    }

    /**
     * 缓存占用快照（用户 2026-11-30 要求「实时显示已用缓存」）。
     *
     * @param items 各分类明细，按大小从大到小排好
     * @param totalBytes **可清理部分**的合计（不含引擎组件这类必需项）
     */
    data class Usage(
        val items: List<Item>,
        val totalBytes: Long
    ) {
        /**
         * 单项：名称 + 占用字节。
         *
         * @param clearable 清缓存时会不会被删掉。
         *   `false` 的是**必需组件**（订阅引擎 jar），界面要跟其它项区分显示 ——
         *   否则用户清完看到还剩几 MB，会以为没清干净。
         */
        data class Item(
            val name: String,
            val bytes: Long,
            val clearable: Boolean = true
        )

        /** 合计的易读形式，如 `12.3 MB` */
        val totalText: String get() = formatSize(totalBytes)

        /** 必需组件占用（不会被清掉的） */
        val keptBytes: Long get() = items.filterNot { it.clearable }.sumOf { it.bytes }
    }

    /**
     * 统计各个缓存当前占了多少空间。
     *
     * ## 为什么要分类统计
     *
     * 用户 2026-11-30 反馈「清除缓存弹窗做得不规范，需要实时显示已用缓存」。
     * 只说一句「会清空图片、详情…」用户没有概念 ——
     * 到底占了 2MB 还是 200MB？值不值得清？看不到数字就没法判断。
     *
     * 所以这里细分到每一项，弹窗里逐条列出来，用户能看到是哪块占地方。
     *
     * **会读磁盘、遍历目录**，调用方必须放在 IO 线程。
     *
     * 注意：只统计**有落盘**的东西。播放地址、嗅探结果、解析引擎都是纯内存，
     * 磁盘占用恒为 0，所以不列入（列个 0KB 只会让人困惑）。
     */
    fun usage(context: Context): Usage {
        val items = ArrayList<Usage.Item>()

        fun add(name: String, bytes: Long, clearable: Boolean = true) {
            if (bytes > 0) items.add(Usage.Item(name, bytes, clearable))
        }

        // 1) 详情缓存：filesDir/detail_cache 下的 json
        add("详情缓存", dirSize(java.io.File(context.filesDir, "detail_cache")))

        // 2) 首页快照：单个 json 文件
        add("首页快照", java.io.File(context.filesDir, "home_recommend.json").length())

        // 3) 图片缓存：Coil 的磁盘缓存目录
        val imageBytes = coilDiskSize(context)
        add("图片缓存", imageBytes)

        // 4) 订阅引擎 jar（`SpiderJars.dir()` = filesDir/spider/jars）。
        //    这些是**必需组件**，清缓存不会删（删了下次要重新下载 2.6MB）。
        //    标记 clearable = false，界面上单独区分。
        add(
            "引擎组件",
            dirSize(java.io.File(java.io.File(context.filesDir, "spider"), "jars")),
            clearable = false
        )

        /*
         * 5) 其余临时文件：整个 cacheDir **减去图片缓存那块**，
         *    否则图片会被算两遍，合计虚高。
         */
        val cacheAll = dirSize(context.cacheDir)
        add("临时文件", (cacheAll - imageBytes).coerceAtLeast(0L))

        items.sortByDescending { it.bytes }
        // 合计只算可清理的：用户关心的是「清一下能腾出多少」
        return Usage(items, items.filter { it.clearable }.sumOf { it.bytes })
    }

    /** 递归统计目录大小（不抛异常），单位字节 */
    private fun dirSize(dir: java.io.File?): Long {
        if (dir == null || !dir.exists()) return 0L
        return runCatching {
            if (dir.isFile) dir.length()
            else dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }.getOrDefault(0L)
    }

    /**
     * Coil 图片磁盘缓存的大小。
     *
     * Coil 默认把缓存放在 `cacheDir/image_cache`，但版本不同路径可能变，
     * 所以这里直接扫 `cacheDir` 下所有名字带 image 的目录，兜底用默认目录。
     */
    private fun coilDiskSize(context: Context): Long = runCatching {
        val cd = context.cacheDir ?: return 0L
        val candidates = cd.listFiles()?.filter {
            it.isDirectory && it.name.contains("image", ignoreCase = true)
        }.orEmpty()
        if (candidates.isEmpty()) dirSize(java.io.File(cd, "image_cache"))
        else candidates.sumOf { dirSize(it) }
    }.getOrDefault(0L)

    /** 字节数转易读文本（B / KB / MB / GB，保留一位小数） */
    fun formatSize(bytes: Long): String {
        if (bytes <= 0L) return "0 KB"
        val kb = bytes / 1024.0
        return when {
            kb < 1.0 -> "$bytes B"
            kb < 1024.0 -> String.format("%.1f KB", kb)
            kb < 1024.0 * 1024 -> String.format("%.1f MB", kb / 1024.0)
            else -> String.format("%.2f GB", kb / 1024.0 / 1024.0)
        }
    }

    /**
     * 执行清理。
     *
     * **会阻塞**（要删文件、清数据库表），调用方必须放到 IO 线程。
     *
     * @param imageCacheClear 图片缓存清理器 —— 由调用方传进来，
     *   因为 Coil 的 ImageLoader 在 Application 里，这里拿不到（也不该反向依赖 UI 层）
     */
    fun clearAll(
        context: Context,
        imageCacheClear: (() -> Unit)? = null
    ): Report {
        val r = Report()
        fun step(name: String, block: () -> Unit) {
            runCatching { block() }
                .onSuccess { r.ok.add(name) }
                .onFailure {
                    r.failed.add(name)
                    DebugLog.log("清缓存", "$name 失败：${it.javaClass.simpleName}: ${it.message}")
                }
        }

        // 1) 播放地址：带时效签名，留久了必然失效
        step("播放地址") { com.libretv.tv.data.spider.PlayUrlCache.clear() }
        // 2) 详情落盘缓存
        step("详情缓存") { com.libretv.tv.data.DetailStore.clear() }
        // 3) 首页 / 分类页快照
        step("首页快照") { com.libretv.tv.ui.HomeCache.clear() }
        // 4) 图片（海报、台标）
        step("图片缓存") { imageCacheClear?.invoke() }
        // 5) 赛事页分类 + 比赛详情
        step("赛事缓存") {
            com.libretv.tv.data.sports.SportsSpider.clearCaches()
        }
        // 6) 网页嗅探结果
        step("嗅探缓存") {
            com.libretv.tv.data.spider.SpiderWebSniffer.clearCache()
        }
        // 7) spider 运行时：classloader + 站点实例
        //    清掉之后下次建站会重新加载 jar，等于「引擎重启」
        step("解析引擎") {
            com.libretv.tv.data.spider.SpiderRuntime.reset()
        }
        // 8) 搜索历史
        step("搜索历史") {
            context.getSharedPreferences("libretv_search", Context.MODE_PRIVATE)
                .edit().clear().apply()
        }

        DebugLog.log("清缓存", r.summary)
        return r
    }
}
