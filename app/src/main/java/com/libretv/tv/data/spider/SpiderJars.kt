package com.libretv.tv.data.spider

import android.content.Context
import com.libretv.tv.data.DebugLog
import com.libretv.tv.data.HttpClient
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import java.io.File

/**
 * 订阅自带的 spider.jar。
 *
 * ## 为什么需要这一层
 *
 * 配置里的 `"spider": "http://xxx/spider.jar;md5;…"` 指的是**作者自己打包的那份站类**。
 * 我们安装包里内置的是 666 那一套（85 个站），两份 jar 的类名集合并不相同：
 * 实测 `171751.xyz` 那份配置里的 `csp_HeTun4K`（河豚4K）在内置 jar 里**一个字符串都搜不到**，
 * 只在它自己的 jar 里 —— 所以 App 能「识别」这个站（配置里有），但搜索永远空，
 * 同一个站在蜂蜜影视里却正常，因为人家用的是配置指定的那份 jar。
 *
 * 现在的做法：订阅刷新时把配置指定的 jar 下下来，和内置 dex 一起塞进同一个
 * [dalvik.system.DexClassLoader]。**内置的排前面**，同名的类仍用内置那份
 * （保证和宿主 SpiderApi 的协议一致），只在内置缺失时回落到订阅 jar ——
 * 正好就是「补上缺的那几个站」的效果。
 *
 * ## 校验
 *
 * `spider` 字段是 `地址;md5;哈希` 三段。哈希对不上时**仍然使用**，只记一条日志：
 * 作者换了 jar 却忘了改 md5 的情况很常见，硬拒绝会让用户看到「明明更新了配置还是搜不到」。
 */
object SpiderJars {

    private const val TAG = "订阅引擎"

    /**
     * APK 内置的 VIP 订阅引擎（`allspider.jar`，2.6MB）。
     *
     * 发版时从 Gitee 拉一份打进 `assets/spider/`，
     * 用户开启 VIP 后直接用这份，省掉 2.6MB 下载（实测 4.5 秒）。
     *
     * **只有 md5 和配置声明的一致时才会用它** —— 远端更新了就走下载，
     * 避免「新配置 + 旧引擎」的不兼容。
     */
    private const val ASSET_ALLSPIDER = "spider/allspider.jar"

    /** 每个 jar 多大心里有数：目前见到的都在 2~6MB */
    private const val MAX_BYTES = 32L * 1024 * 1024

    fun dir(context: Context): File =
        File(File(context.filesDir, "spider"), "jars").apply { mkdirs() }

    /**
     * 已在本地可用的 jar（按文件名排序，保证 dexPath 顺序稳定）。
     *
     * **顺手清掉旧版本留下的无前缀副本。**
     *
     * 2.9.16 起文件名加了 `c_`/`s_` 前缀，但老文件（`3c1e44…jar`）一直躺在同一个目录里。
     * 覆盖安装不会清 `filesDir`，于是加载时两份同名 jar 都在，而且
     * **按名字排序 `3c1e44…` 排在 `c_3c1e44…` 前面** —— 旧 jar 抢先生效，
     * 新下载的那份等于白下。表现就是：明明更新了/回退了版本，行为还是旧的，
     * 只能卸载重装才好（用户这次遇到的正是这个）。
     *
     * 另外按 md5 去重：同一份 jar 同时存在 `s_` 和 `c_` 两个副本时只留 `s_`。
     */
    fun list(context: Context): List<File> {
        val all = dir(context).listFiles()
            ?.filter { it.isFile && it.length() > 0 }
            .orEmpty()

        // 1) 删掉无前缀的老副本
        val legacy = all.filter { !it.name.startsWith("s_") && !it.name.startsWith("c_") }
        if (legacy.isNotEmpty()) {
            legacy.forEach { f ->
                DebugLog.log(TAG, "清理旧版本残留 jar：${f.name}")
                runCatching { f.delete() }
            }
        }

        // 2) 只保留带前缀的，并按 md5 去重（s_ 优先）
        val byId = LinkedHashMap<String, File>()
        for (f in all) {
            if (f.name.startsWith("s_") || f.name.startsWith("c_")) {
                val id = f.name.substring(2)
                val exist = byId[id]
                if (exist == null || (f.name.startsWith("s_") && !exist.name.startsWith("s_"))) {
                    byId[id] = f
                }
            }
        }
        return byId.values.sortedBy { it.name }
    }

    /**
     * 确保这个地址的 jar 已经落到本地，返回文件；失败返回 null（不抛）。
     *
     * @param md5 配置里给的第二段哈希，用来当文件名 + 做校验；空串时退回地址哈希
     */
    /**
     * 把 APK 内置的 allspider.jar 铺到 [dst]（VIP 订阅用的那份引擎）。
     *
     * 只有 `md5` 和内置文件**完全一致**时才铺，否则返回 false 让调用方走下载。
     *
     * 为什么必须校验 md5：内置的是发版那一刻的快照，远端随时可能更新。
     * 配置里声明的 md5 就是「当前应该用哪个版本」的唯一凭据 ——
     * 对不上说明内置的已经过期，硬用会造成「新配置 + 旧引擎」的
     * `NoSuchMethodError` 之类问题（这个坑之前踩过）。
     *
     * @param dst 目标文件（和下载路径使用同一命名规则 `c_<md5>.jar`）
     * @param expectedMd5 配置里声明的 md5（小写十六进制）
     */
    /**
     * ===== 把 assets 里所有内置 jar 一次性铺到本地（用户 2026-12-01）=====
     *
     * 之前只有 `allspider.jar` 一只是内置的，体育站的两个 jar（`gs14.jar`、
     * `kfzb8.jar`）每次都要联网下载 —— 用户明确要求「下载 jar 下来内置」。
     *
     * 做法上**不加新的查找逻辑**：assets 里的 jar 按内容算 md5，
     * 直接落成 `c_<md5>.jar`。后续无论是点播还是体育，按配置里声明的 md5
     * 去找文件时都会**自然命中**，走的还是原来那套「文件在就不下载」的路径。
     *
     * 这样做的两个好处：
     * - 一个函数管全部，新增内置 jar 只要往 assets/spider/ 里丢文件
     * - 不依赖配置里的 md5 是否写对：内置的是哪个版本，就落哪个版本的文件
     *
     * 幂等：目标文件已存在且大小一致就跳过，重复启动没有开销。
     */
    fun deployAllBundled(context: android.content.Context) {
        /*
         * 同一个版本只铺一次。
         *
         * 每次启动都重读 2.6MB 资源没有意义（内容跟着 APK 走，不会变），
         * 用「版本号 + 标记」短路掉，冷启动就只剩一次 prefs 读取。
         */
        val pref = context.getSharedPreferences("wbox_bundled", android.content.Context.MODE_PRIVATE)
        val stamp = "v" + runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        }.getOrDefault(0L)
        if (pref.getString("deployed", "") == stamp) return
        runCatching {
            val assets = context.assets.list("spider") ?: return@runCatching
            val dir = dir(context)
            var copied = 0
            assets.filter { it.endsWith(".jar", true) }.forEach { name ->
                runCatching {
                    val bytes = context.assets.open("spider/$name").use { it.readBytes() }
                    if (bytes.size < 512) return@runCatching
                    val md5 = md5Of(bytes)
                    val dst = File(dir, "c_$md5.jar")
                    if (dst.isFile && dst.length() == bytes.size.toLong()) return@runCatching
                    val tmp = File(dir, "${dst.name}.new")
                    tmp.delete()
                    tmp.writeBytes(bytes)
                    if (dst.exists()) dst.delete()
                    if (!tmp.renameTo(dst)) {
                        tmp.copyTo(dst, overwrite = true)
                        tmp.delete()
                    }
                    runCatching { dst.setReadOnly() }
                    copied++
                }
            }
            pref.edit().putString("deployed", stamp).apply()
            if (copied > 0) DebugLog.log(TAG, "内置 jar 已铺 $copied 个（共 ${assets.count { it.endsWith(".jar", true) }} 个）")
        }.onFailure {
            DebugLog.log(TAG, "内置 jar 铺设失败：${it.javaClass.simpleName}: ${it.message}")
        }
    }

    private fun deployBundledAllSpider(context: Context, dst: File, expectedMd5: String): Boolean =
        runCatching {
            val want = expectedMd5.trim().lowercase()
            if (want.isBlank()) return false
            val assetBytes = context.assets.open(ASSET_ALLSPIDER).use { it.readBytes() }
            if (assetBytes.size < 1024) {
                DebugLog.log(TAG, "内置 jar 太小，忽略")
                return false
            }
            val actual = md5Of(assetBytes)
            if (!actual.equals(want, ignoreCase = true)) {
                DebugLog.log(TAG, "内置 jar 版本不匹配（内置 $actual / 需要 $want），改走下载")
                return false
            }
            dst.parentFile?.mkdirs()
            val tmp = File(dst.parentFile, "${dst.name}.new")
            tmp.delete()
            tmp.writeBytes(assetBytes)
            if (dst.exists()) dst.delete()
            if (!tmp.renameTo(dst)) {
                tmp.copyTo(dst, overwrite = true)
                tmp.delete()
            }
            runCatching { dst.setReadOnly() }
            DebugLog.log(
                TAG,
                "用内置 jar（md5 匹配，省一次 2.6MB 下载）：${assetBytes.size / 1024}KB"
            )
            dst.isFile && dst.length() > 0
        }.getOrDefault(false)

    /**
     * 内置 jar：直接把 assets 里的文件铺到私有目录（不需要联网、也不会失败）。
     *
     * 用途：把「必须自带 jar 才能建站」的站点（瓜子影视）内置进 App，
     * 装好就能搜能播，不用先加订阅、也不用等下载。
     */
    fun builtin(context: Context, assetPath: String, fileName: String): File? {
        val dst = File(dir(context), fileName)
        if (dst.isFile && dst.length() > 0) return dst
        return runCatching {
            val bytes = context.assets.open(assetPath).use { it.readBytes() }
            if (bytes.size < 1024) return null
            val tmp = File(dst.parentFile, "${dst.name}.new")
            tmp.delete()
            tmp.writeBytes(bytes)
            if (dst.exists()) dst.delete()
            if (!tmp.renameTo(dst)) {
                tmp.copyTo(dst, overwrite = true)
                tmp.delete()
            }
            runCatching { dst.setReadOnly() }
            DebugLog.log(TAG, "已铺设内置 jar：$fileName（${bytes.size / 1024}KB）")
            dst
        }.getOrNull()
    }

    fun ensure(
        context: Context,
        url: String,
        md5: String = "",
        /**
         * `s` = 站点自带的 jar（最具体），`c` = 配置顶层的 spider jar。
         *
         * 加载顺序按这个来：站点 jar → 配置 jar → 内置 jar。同一份配置里
         * 站点 jar 通常比顶层 jar 新（作者改完单站先发那个），反过来会让老版本类先命中。
         */
        kind: String = "c"
    ): File? {
        val u = url.trim()
        if (u.isBlank() || !u.startsWith("http", ignoreCase = true)) return null
        val name = md5.trim().lowercase().takeIf { it.isNotBlank() }
            ?: Integer.toHexString(u.hashCode())
        val dst = File(dir(context), "${kind}_$name.jar")
        if (dst.isFile && dst.length() > 0) return dst
        // 老版本存的是不带前缀的名字，清掉免得同一份 jar 存两份、还打乱顺序
        runCatching { File(dir(context), "$name.jar").delete() }

        /*
         * ===== 优先用 APK 内置的 jar（用户 2026-11-30 要求）=====
         *
         * 内置的这份和配置里声明的那条**完全一致**（md5 校验过），
         * 直接铺到目标位置就能省掉 2.6MB 的下载（实测 4.5 秒）。
         *
         * ## 必须绑定 VIP 激活状态（用户 2026-11-30 明确提醒）
         *
         * 「内置的 jar 是要开启 VIP 订阅后才有用」——
         * 不加这个判断的话，等于谁都能用内置 jar 直接建站，
         * 密码验证就被绕过去了。
         *
         * 所以只有 `VipSub.isActive()` 为真时才允许铺内置 jar；
         * 未激活时老老实实走网络下载（而那条订阅本来就建不出来，
         * 因为启用流程要求先过密码校验）。
         *
         * 另外 `kind == "c"` 也限定死了：内置的是**配置顶层 spider jar**，
         * 站点自带的独立 jar（kind="s"）不适用。
         */
        if (md5.isNotBlank() && kind == "c" && VipSub.isActive(context)) {
            if (deployBundledAllSpider(context, dst, md5)) return dst
        }

        val bytes = download(u) ?: run {
            DebugLog.log(TAG, "下载失败：$u")
            return null
        }
        if (bytes.size < 1024) {
            DebugLog.log(TAG, "内容太小（${bytes.size}B），不像 jar：$u")
            return null
        }
        if (md5.isNotBlank()) {
            val actual = md5Of(bytes)
            if (!actual.equals(md5, ignoreCase = true)) {
                DebugLog.log(TAG, "md5 不一致（配置 $md5 / 实际 $actual），仍然使用")
            }
        }
        return runCatching {
            /*
             * 临时文件 + 删旧 + 改名：和 SpiderRuntime.copyAsset 同一个道理 ——
             * 旧文件是只读的（Android 14 要求），不能原地覆盖。
             */
            val tmp = File(dst.parentFile, "${dst.name}.new")
            tmp.delete()
            tmp.writeBytes(bytes)
            if (dst.exists()) dst.delete()
            if (!tmp.renameTo(dst)) {
                tmp.copyTo(dst, overwrite = true)
                tmp.delete()
            }
            // Android 14 起 DexClassLoader 不吃可写的 dex/jar
            runCatching { dst.setReadOnly() }
            DebugLog.log(TAG, "已缓存 jar：${dst.name}（${bytes.size / 1024}KB）")
            dst
        }.getOrElse {
            DebugLog.log(TAG, "落盘失败：${it.javaClass.simpleName}: ${it.message}")
            null
        }
    }

    /** 已经落盘的 jar（不触发下载）；找不到返回 null */
    fun fileFor(context: Context, url: String, md5: String = ""): File? {
        val u = url.trim()
        if (u.isBlank()) return null
        val base = md5.trim().lowercase().takeIf { it.isNotBlank() }
            ?: Integer.toHexString(u.hashCode())
        // 两种前缀都试：调用方不一定知道它是站点级还是配置级
        listOf("s_$base.jar", "c_$base.jar", "$base.jar").forEach { name ->
            val f = File(dir(context), name)
            if (f.isFile && f.length() > 0) return f
        }
        return null
    }

    /** 订阅被删时把它的 jar 一起删掉，避免越攒越多 */
    fun forget(context: Context, url: String, md5: String = "") {
        val u = url.trim()
        if (u.isBlank()) return
        val name = md5.trim().lowercase().takeIf { it.isNotBlank() }
            ?: Integer.toHexString(u.hashCode())
        runCatching { File(dir(context), "s_$name.jar").delete() }
        runCatching { File(dir(context), "c_$name.jar").delete() }
        // 没有 md5 的老记录可能用了地址哈希当名，一起清
        runCatching { File(dir(context), "${Integer.toHexString(u.hashCode())}.jar").delete() }
    }

    /** 清掉所有下载来的 jar（调试用） */
    fun clear(context: Context) {
        runCatching { dir(context).listFiles()?.forEach { it.delete() } }
        DebugLog.log(TAG, "已清空下载的 jar")
    }

    /**
     * 下载 jar：**原地址失败要换镜像重试**。
     *
     * 刚装好就"整片都放不了"的典型成因就是这个（用户重装后遇到的）：
     * 配置里的 jar 在 gitee / raw.githubusercontent 上拉不动，
     * `ensure` 返回 null，类就退回内置的老 jar —— 老 jar 里写死的接口早换了，
     * 于是所有站一起换不出地址。等网络好了、下次刷新下到新 jar 才恢复，
     * 表现就是"等一会儿自己好了"。
     *
     * 所以这里按「原地址 → gh-proxy → jsDelivr」依次试，每个再重试 2 次。
     */
    private fun download(url: String): ByteArray? {
        val candidates = buildList {
            add(url)
            // gitee 的 raw 走自家镜像很慢，优先 gh-proxy 兜底
            add("https://gh-proxy.com/$url")
            add("https://ghfast.top/$url")
            // GitHub raw 还有 jsDelivr 这条路（不支持 gitee）
            if (url.contains("raw.githubusercontent.com")) {
                runCatching {
                    val rest = url.substringAfter("raw.githubusercontent.com/")
                    val (path, file) = rest.substringBeforeLast("/") to rest.substringAfterLast("/")
                    val (user, repo, branch) = path.split("/", limit = 3)
                    add("https://cdn.jsdelivr.net/gh/$user/$repo@$branch/$file")
                }
            }
        }.distinct()

        /*
         * **总时间预算。**
         *
         * 订阅里可能有几十个站点级 jar，一个都拉不动时如果每个都试 4 地址 × 2 次，
         * 刷新就会一直「处理中」（用户实测）。这里给每个 jar 一个硬上限 25 秒，
         * 超了就返回 null —— 该站会在真正用到时再懒加载一次（见 SpiderRuntime.newSite）。
         */
        val deadline = System.currentTimeMillis() + 25_000L
        for (u in candidates) {
            if (System.currentTimeMillis() > deadline) {
                DebugLog.log(TAG, "下载超预算，先跳过（用到时再试）：${url.take(60)}")
                return null
            }
            repeat(2) { attempt ->
                val bytes = fetch(u)
                if (bytes != null && bytes.size >= 1024) {
                    if (u != url) DebugLog.log(TAG, "改用镜像下载成功：${u.take(60)}")
                    return bytes
                }
                if (attempt == 0) Thread.sleep(200)
            }
        }
        DebugLog.log(TAG, "下载失败（已试 ${candidates.size} 个地址）：$url")
        return null
    }

    /**
     * 下载用的 client：**调用级超时 12 秒**。
     *
     * 主 client 只管连接/读取超时，遇到「连上了但不给数据」的镜像能卡到 30 秒以上
     * （实测 gh-proxy 一次 32 秒），而订阅里有几十个 jar 要下 —— 用户看到的就是
     * 「一直处理中」。这里整次调用封顶 12 秒，卡住就换下一个镜像。
     */
    private val dlClient: OkHttpClient by lazy {
        HttpClient.client.newBuilder()
            .callTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    private fun fetch(url: String): ByteArray? = runCatching {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", HttpClient.UA)
            .build()
        dlClient.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return null
            val body = r.body ?: return null
            if (body.contentLength() > MAX_BYTES) return null
            body.bytes()
        }
    }.getOrNull()

    private fun md5Of(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("MD5")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
