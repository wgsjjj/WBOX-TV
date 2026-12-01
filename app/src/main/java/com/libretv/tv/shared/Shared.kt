package com.libretv.tv.shared

/**
 * TV 版专用工程里，从原「手机端」代码中抽出来的几个**纯逻辑**工具。
 *
 * 背景：原工程是一套代码同时出手机端和电视端，手机端那 19 个文件里
 * 混着几样电视端也在用的东西（缓存、磁盘、偏好、版本号、其他站点缓存）。
 * 做 TV 专用包时把手机 UI 整个删掉，这几样就得单独搬出来，
 * 否则电视端会跟着一起编译不过。
 *
 * 这里只放**没有 Compose 界面**的代码，界面一律留在 `ui/` 下。
 */

// ==================== 版本号 ====================

/**
 * 形如 `1.0.0 (1)` 的版本串，用于崩溃报告和设置页展示。
 */
internal fun appVersion(context: android.content.Context): String = try {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    val code = if (android.os.Build.VERSION.SDK_INT >= 28) {
        info.longVersionCode
    } else {
        @Suppress("DEPRECATION")
        info.versionCode.toLong()
    }
    "${info.versionName} ($code)"
} catch (_: Exception) {
    "未知"
}

// ==================== 「其他站点也有这部片」的缓存 ====================

/**
 * 详情页会后台搜「还有哪些站有这部片」，结果按 `片名|站点` 缓存。
 *
 * 从详情页跳到播放页再返回时，组合会重建、这个搜索会重跑；
 * 有了缓存就能直接复用，不用再等一轮 6 秒的并行搜索。
 */
internal object OthersCache {
    private val map = java.util.concurrent.ConcurrentHashMap<
            String, List<Pair<String, com.libretv.tv.data.VodItem>>>()

    fun key(name: String, api: String) = "$name|$api"

    fun get(k: String) = map[k]

    fun put(k: String, v: List<Pair<String, com.libretv.tv.data.VodItem>>) {
        if (v.isNotEmpty()) map[k] = v
    }
}
