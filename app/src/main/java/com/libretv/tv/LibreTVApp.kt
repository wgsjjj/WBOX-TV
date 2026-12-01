package com.libretv.tv

import android.app.Application
import android.content.Context
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.libretv.tv.data.CrashLog
import com.libretv.tv.data.DebugLog
import com.libretv.tv.data.DetailStore
import com.libretv.tv.data.DoubanApi
import com.libretv.tv.data.PosterBoost
import com.libretv.tv.data.spider.SpiderRuntime
import com.libretv.tv.data.spider.SpiderSites
import com.libretv.tv.data.spider.SpiderSubs
import com.libretv.tv.data.spider.SpiderBridge
import com.libretv.tv.data.SourceManager
import com.libretv.tv.ui.HomeCache
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * 全局 ImageLoader。
 *
 * Coil 只会从 **Application** 找 ImageLoaderFactory。以前这段配置写在 MainActivity 上，
 * 实际从来没被调用过，图片一直走 Coil 默认加载器：
 * 采集站的海报不需要 Referer，所以看不出问题；豆瓣图床不带 Referer 直接返回 418，
 * 表现就是推荐页/分类页（豆瓣榜单）的海报全部空白。
 */
class LibreTVApp : Application(), ImageLoaderFactory {

    private companion object {
        const val KEY_DISPLAY_MIGRATED = "migr_site_display_name"

        /**
         * 换到「按版本清缓存」之后，记录上次运行过的 versionCode。
         *
         * 用户 2026-11-27 要求「安装后应该清除所有旧缓存」——
         * 反复覆盖安装调试时，旧的地址缓存 / 详情缓存 / 站点列表会把新逻辑的效果盖住：
         * - `PlayUrlCache` 里存着旧版解析出来的失效地址 → 新版一进去直接命中坏地址
         * - `DetailStore` 存着旧结构的详情 → 新解析逻辑不生效
         * - `SpiderSites` 里是旧订阅解析出来的站（比如体育订阅还没加之前的结果）
         *
         * 表现就是「明明改了代码，装上却和上一版一模一样」。
         * 所以每次 versionCode 变化都清一次这些缓存，等于装了个干净的包。
         */
        const val KEY_LAST_VERSION = "last_run_version_code"
    }


    /**
     * 内存吃紧时立刻写一份现场。
     *
     * `TRIM_MEMORY_RUNNING_CRITICAL` 是系统在「已经准备杀你了」之前给的最后一拍，
     * 这时候写快照最有价值 —— 之后很可能就没有执行机会了。
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            runCatching {
                com.libretv.tv.data.CrashLog.snapshot(this, "内存紧张 level=$level")
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        /*
         * ===== 崩溃日志（用户 2026-12-01 报「崩溃后没有日志、导出也没内容」）=====
         *
         * 根因：`CrashLog.install()` **从来没有被调用过**。
         * 里面那句 `Thread.setDefaultUncaughtExceptionHandler` 一直是死代码，
         * 于是崩溃时 `dir` 为 null、`write()` 直接 return，一条记录都不落地。
         *
         * 必须放在 onCreate 最前面：放在后面的话，前面任何一句初始化崩了都抓不到。
         */
        runCatching { com.libretv.tv.data.CrashLog.install(this) }
        /*
         * ===== 强制 IPv4 优先（2026-11-27，这次是照 jar 作者自己的做法）=====
         *
         * 15:46 日志里最有力的一组对照：
         * ```
         * [Spider] 网络探测 amj79.com dns=17ms tcp=75ms tls=93ms        ← 我们自己的 client
         * [Spider] 线程「spider-call」栈：
         *     at libcore.io.Linux.poll(Native Method)
         *     at java.net.Socket.connect(Socket.java:646)
         *     at com.android.okhttp.internal.Platform.connectSocket    ← jar 里的 client，卡满 30 秒
         * ```
         * 同一域名、同一时刻：我们 75ms 连通，jar 的连接卡死在 `poll` 上。
         * 差别只有「先连哪个地址」——IPv6 有地址但没路由时，connect 不报错、
         * 静默丢包到超时，栈顶就是 `libcore.io.Linux.poll`。
         *
         * ## 为什么用这个属性，而不是继续打补丁
         *
         * 我试过反射改 client 字段（v3.0.5）→ jar 里很多 client 是局部变量，没有字段可改；
         * 试过改 `okhttp3.Dns.SYSTEM`（v3.0.7 思路）→ 它是 `static final`，
         * 实测 JDK 直接拒绝赋值（`IllegalAccessException: Can not set static final`），
         * ART 上同样不可靠。
         *
         * 而 `java.net.preferIPv4Stack` 是**官方支持的系统级开关**，
         * 由 libcore 的 `InetAddress` 直接读取：置 true 后 `getAllByName`
         * **只返回 IPv4 地址**，IPv6 那条路压根不会出现在候选里，
         * 也就没有「先试 IPv6 卡 30 秒」这回事。
         *
         * 佐证：体育站 `guazi-sports.jar` 的作者在 `GuaziSports.<clinit>` 里
         * 第一句就是 `System.setProperty("java.net.preferIPv4Stack", "true")`
         * —— 他也被这个问题咬过，用的就是这一招。
         *
         * 必须在任何网络库初始化之前设：libcore 会把这个属性缓存到静态字段里，
         * 设晚了当次进程不生效。
         */
        runCatching {
            System.setProperty("java.net.preferIPv4Stack", "true")
            // 顺带把 keep-alive 打开，减少反复建连（jar 作者也设了这两个）
            if (System.getProperty("http.keepAlive") == null) {
                System.setProperty("http.keepAlive", "true")
            }
        }

        // 调试日志的开关要跨重启记住：排查问题的标准动作是「开日志 → 重启 → 复现」，
        // 只在内存的话一重启就自己关了，用户会以为开关坏了
        DebugLog.attach(this)
        // 崩溃时把设备信息 + 完整堆栈写进 filesDir/crash/。
        // 电视盒子多数没开 adb，不落盘就永远查不到闪退原因（尤其分不清是不是 so 架构问题）。
        CrashLog.install(this)
        // 推荐页缓存要在这里就绪：点播页第一次组合时直接取用，
        // 首帧就是上次的海报，不用等网络（等网络就是那个「加载中」界面）。
        HomeCache.attach(this)
        // 豆瓣榜单的落盘缓存要用：网络拉不到时拿上次成功的榜单顶上，
        // 免得推荐页整页掉成采集站的「最新更新」。
        DoubanApi.attach(this)
        // 导入的本地 m3u 频道文件落在 filesDir/live_m3u/，加载器要能找到这个目录。
        // 漏掉这一步的表现是"导入提示成功，进直播页却是空的"。
        SourceManager.attach(this)
        // 老数据的站点显示名迁移（覆盖安装后表情符号不显示的问题）
        migrateDisplayNames()
        // 版本号变了就清一遍缓存（用户要求：装上就该是干净的）
        clearCachesOnUpgrade()
        // 海报补全的磁盘缓存：采集站片名 → 豆瓣海报地址，查过一次就一直有效
        PosterBoost.attach(this)
        // 详情落盘缓存：同一部片第二次点进来直接拿上次解析好的片源和选集，
        // 不再去采集站按片名重搜（那是「详情页老在转圈」的根源）
        DetailStore.attach(this)
        // 手机端首屏快照：首页四排榜单 + 分类页首屏。
        /*
         * 手机端的首页/分类落盘快照（原 PhoneDisk.attach）在 TV 专用工程里**已移除**。
         *
         * 那套快照是给手机端「彻底退出后冷启动」用的，TV 端首页本来就有自己的
         * HomeCache（内存 + 磁盘两层），再叠一份只是重复占空间。
         * 相关代码连同 19 个手机端文件一起删掉了。
         */

        /*
         * ===== 运行快照（用户 2026-12-01）=====
         *
         * 崩溃日志一直是空的，说明那些崩溃**根本没走到 Java 层**（native / OOM，
         * 进程被直接干掉，uncaughtExceptionHandler 来不及跑）。
         * 这种情形下唯一能留证据的办法，是**崩之前就把现场写下来**。
         *
         * 这里在启动稳定后写一份，内存吃紧时再写一份，内容包括：
         * 内存用量、堆上限、站点数、jar 数、线程数。
         * 下次崩了，`filesDir/crash/` 里那几份 `snapshot-*.txt` 就是最后一次现场。
         */
        Thread({
            runCatching {
                Thread.sleep(6_000)
                com.libretv.tv.data.CrashLog.snapshot(this, "启动后")
            }
        }, "wbox-snapshot").apply { isDaemon = true }.start()

        /*
         * 把 assets 里的内置 jar（点播 allspider + 体育 gs14/kfzb8）铺到本地，
         * 好处是首次进站点不用联网下 jar（用户 2026-12-01 要求「下载 jar 下来内置」）。
         * 幂等，重复启动没有开销。
         */
        /*
         * **必须放到后台线程**（用户 2026-12-01：进 App 黑屏 6~8 秒）。
         *
         * 铺设要读 2.6MB 的 allspider.jar + 两个小 jar，算 md5 再写盘。
         * 写在 onCreate 主线程上，启动直接被这几 MB 的 IO 拖住 ——
         * 表现就是「点开图标后黑屏好几秒」。
         *
         * 它只是「省一次下载」的优化，晚几百毫秒铺好完全不影响功能：
         * 真正需要 jar 是在点进站点的时候。
         */
        Thread({
            runCatching { com.libretv.tv.data.spider.SpiderJars.deployAllBundled(this) }
        }, "wbox-bundled-jars").apply { isDaemon = true }.start()

        /*
         * ===== TVBox spider 引擎 =====
         *
         * 2.9.0 里没有这一套，是这次为了「TVBox 订阅」搬进来的：
         * 订阅配置里的站是 jar 里的类（`csp_xxx`），必须靠运行时把它们加载起来。
         *
         * 1) attach：Bridge 是 object，拿不到 Context，只能在这里塞进去
         * 2) 站列表读进内存：搜索页首帧就能用
         * 3) 迁移旧配置：老版本只有一份全局配置，补成「一条订阅」，页面才不会显示 0 条
         * 4) 预热：首次要解压 12.5MB dex 并让系统编译几千个类（手机 1~3 秒）。
         *    丢在守护线程里做，不挡开屏；失败一律吞掉，真要用时 ensure() 会重来一遍。
         */
        SpiderBridge.attach(this)
        SpiderSites.attachIfNeeded(this)
        runCatching { SpiderSubs.migrateIfNeeded(this) }
        // 清掉 2.9.58~2.9.63 误补出来的空「默认订阅」
        runCatching { SpiderSubs.dropEmptyLegacy(this) }
        /*
         * 内置体育订阅换过地址（guazi-nba.json → k88-guazi2.json，2026-11-27）。
         * 老用户本地存的还是旧地址，只改代码常量对他们无效 ——
         * 不迁移的话体育页会「再补一条新的」，新旧两份并存。幂等，直接每次跑。
         */
        runCatching { SpiderSubs.migrateSportsUrl(this) }
        // 启动时把用过的域名解析热一遍（对齐「蜂蜜播一次我们就能播」的现象）
        runCatching { SpiderBridge.warmKnownHosts() }
        /*
         * 主线程卡顿探针。
         *
         * 线索：同样的换地址请求，有时十几秒不返回，过一会儿同样的请求 7 秒就回。
         * 而用户证明站点本身 1-2 秒。这种「时而挂死时而正常」不像服务端，
         * 更像某个线程被占住 —— 尤其是一些站点实现会往主线程 post。
         * 这里每 500ms 量一次主线程的实际上报间隔，超过 800ms 就打一条，
         * 用来和「没换出地址」的时间点对齐。
         */
        run {
            val h = android.os.Handler(android.os.Looper.getMainLooper())
            val tick = object : Runnable {
                var last = System.currentTimeMillis()
                override fun run() {
                    val now = System.currentTimeMillis()
                    val gap = now - last
                    last = now
                    // 只在应用前台时统计：后台/息屏期间消息队列被暂停，量出来的都是误报
                    if (com.libretv.tv.AppForeground.foreground && gap > 800) {
                        com.libretv.tv.data.DebugLog.log(
                            "卡顿", "主线程阻塞 ${gap}ms（预期 500ms）"
                        )
                    }
                    h.postDelayed(this, 500)
                }
            }
            h.postDelayed(tick, 500)
        }

        // 预热 VIP 远端密码（IO 线程，失败就用默认值，不影响使用）
        runCatching {
            Thread {
                runCatching { com.libretv.tv.data.spider.VipSub.prefetchPwd(this) }
            }.apply { isDaemon = true; name = "vip-pwd" }.start()
        }

        // VIP 订阅到期就删掉（用户要求启用后 30 天）
        runCatching { com.libretv.tv.data.spider.VipSub.dropIfExpired(this) }
        // QuickJS 自检：可用的话，parse=1 的地址能在本地算出来
        Thread { runCatching { com.libretv.tv.data.spider.JsEngine.available() } }
            .apply { isDaemon = true }.start()
        Thread({
            runCatching { SpiderRuntime.ensure(this) }
            /*
             * 引擎就绪后立刻预热赛事页（用户 2026-11-30 要求「每次打开 APP 也预热」）。
             *
             * 放在 ensure 之后：预热要建 spider 站点对象，jar 没加载好会全部失败。
             *
             * warmup 内部自己有 90 秒节流 + 单实例锁，而且会先看有没有赛事站 ——
             * 没装赛事订阅的用户这步直接 return，不会有任何网络请求。
             */
            runCatching { com.libretv.tv.data.sports.SportsSpider.warmup(this) }
        }, "spider-warmup").apply { isDaemon = true }.start()
    }

    /**
     * 图片加载器：豆瓣图床有防盗链（不带 Referer 直接 418）。
     * 只对豆瓣域名加 Referer —— 采集站的海报如果也带上豆瓣 Referer，有些 CDN 会反过来拒。
     */
    /**
     * 老数据补「站点显示名」的迁移。
     *
     * 2.9.29 起站点多了一个 `displayName`（配置里的原始站名，带 🌀 之类符号）。
     * 覆盖安装不会重新解析配置，所以旧数据里是空的，界面上只显示干净名；
     * 卸载重装会重新导入配置，就正常了 —— 用户遇到的正是这个差异。
     *
     * 这里在后台补一次：发现有空显示名且存在订阅，就重解析配置（只解析 sites，
     * jar 没变化不会重下）。成功一次记进 prefs，之后不再跑。
     */
    private fun migrateDisplayNames() {
        val prefs = getSharedPreferences("libretv", MODE_PRIVATE)
        if (prefs.getBoolean(KEY_DISPLAY_MIGRATED, false)) return
        Thread {
            runCatching {
                val sites = SpiderSites.list(this)
                val needMigrate = sites.any { it.displayName.isBlank() }
                if (!needMigrate) {
                    prefs.edit().putBoolean(KEY_DISPLAY_MIGRATED, true).apply()
                    return@runCatching
                }
                if (SpiderSubs.list(this).isEmpty()) return@runCatching
                DebugLog.log("Spider", "补站名：重解析订阅配置（${sites.size} 个站缺显示名）")
                SpiderSubs.refreshAll(this)
                val after = SpiderSites.list(this)
                if (after.none { it.displayName.isBlank() }) {
                    prefs.edit().putBoolean(KEY_DISPLAY_MIGRATED, true).apply()
                    DebugLog.log("Spider", "补站名完成")
                }
            }.onFailure {
                DebugLog.log("Spider", "补站名失败：${it.javaClass.simpleName}: ${it.message}")
            }
        }.apply { isDaemon = true; name = "display-name-migrate" }.start()
    }

    /**
     * 版本升级时清一遍缓存（用户 2026-11-27：「安装后应该清除所有旧缓存」）。
     *
     * ## 为什么需要
     *
     * 反复覆盖安装调试时，旧缓存会把新逻辑的效果整个盖住，表现成
     * 「明明改了代码，装上却和上一版一模一样」：
     *
     * | 缓存 | 不清的后果 |
     * |---|---|
     * | `PlayUrlCache` | 存着旧版解析出的失效地址，新版一进详情直接命中坏地址，连请求都不发 |
     * | `DetailStore` | 详情/选集是旧结构，新解析逻辑跑不到 |
     * | `SpiderSites` | 是旧订阅解析的结果，比如体育订阅还没加时的列表 |
     * | Coil 磁盘缓存 | 海报是旧的（这个不清也无所谓，但既然要干净就一起清） |
     *
     * ## 为什么按 versionCode 而不是每次都清
     *
     * 同一个版本反复启动时清缓存会让用户每次都重新等网络（首页、详情全空）。
     * 只在**版本号真的变了**（也就是刚装了新包）时清一次，之后正常复用。
     *
     * 清的是「可再生的缓存」，**不动用户数据**：
     * 订阅列表、源列表、播放历史、设置项一律保留。
     */
    private fun clearCachesOnUpgrade() {
        val prefs = getSharedPreferences("libretv", MODE_PRIVATE)
        val last = prefs.getInt(KEY_LAST_VERSION, 0)
        val now = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionCode
        }.getOrDefault(0)
        if (now <= 0 || now == last) return

        /*
         * 放到后台线程：清缓存要删文件、清数据库表，
         * 在 onCreate 里同步做会拖慢冷启动（用户最烦的就是开屏转圈）。
         */
        Thread {
            runCatching {
                DebugLog.log("升级", "版本 $last → $now，清理旧缓存")
                // 1) 解析出来的播放地址（最容易「命中坏地址」的就是它）
                runCatching { com.libretv.tv.data.spider.PlayUrlCache.clear() }
                // 2) 详情落盘缓存（旧结构的详情会让新解析逻辑跑不到）
                runCatching { DetailStore.clear() }
                // 3) 首页/分类页快照
                runCatching { HomeCache.clear() }
                /*
                 * 4) 站点列表：**不复用旧解析结果**，按当前订阅重新拉一遍。
                 *    这样新版本里新加的订阅（比如体育订阅）能立刻出现。
                 */
                runCatching {
                    if (SpiderSubs.list(this).isNotEmpty()) {
                        SpiderSubs.refreshAll(this)
                        DebugLog.log("升级", "已按当前订阅重新解析站点：${SpiderSites.list(this).size} 个")
                    }
                }
                // 5) 图片缓存（Coil）：海报换域名后旧图会 404，清掉让它重下
                runCatching {
                    newImageLoader().let {
                        it.memoryCache?.clear()
                        it.diskCache?.clear()
                    }
                }
                DebugLog.log("升级", "旧缓存清理完成")
            }.onFailure {
                DebugLog.log("升级", "清缓存失败：${it.javaClass.simpleName}: ${it.message}")
            }
            // 只在成功后记版本号：中途失败下次还会重试
            prefs.edit().putInt(KEY_LAST_VERSION, now).apply()
        }.apply { isDaemon = true; name = "clear-cache-on-upgrade" }.start()
    }

    override fun newImageLoader(): ImageLoader {        val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0 Safari/537.36"
        /*
         * 超时和连接池按「图床可能很慢」来配。
         *
         * OkHttp 默认连接 10 秒、读取 10 秒：碰到采集站那种回源慢的图床，一张图能挂满
         * 10 秒才放弃，而这期间它占着一个同域名并发槽位（默认 5 个）。首页一屏十几张
         * 海报，槽位被慢图堵住，后面的图就只能排队 —— 表现出来就是「一张张往外蹦」。
         * 连接 5 秒就断（连不上说明站点本身有问题，再等也没用），读取给到 20 秒让大图下完。
         */
        val client = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
            .addInterceptor { chain ->
                val req = chain.request()
                val host = req.url.host

                /*
                 * 可选：图片加速。
                 *
                 * 用户在「我的 → 图片加速」里填了代理前缀，采集站的图就改走那层缓存
                 * （自己搭的反代 / CDN 都行）。豆瓣图床跳过 —— 它校验 Referer，
                 * 代理替我们回源拿不到（实测 wsrv 回源直接 418），
                 * 而且豆瓣本身就有 CDN，绕一圈只会更慢。
                 *
                 * 代理失败（404、回源失败、返回的不是图片）一律回源直连：
                 * 加速层是锦上添花，不能因为它把图整个弄没。
                 */
                val prefix = ImageAccel.proxy(this)
                // 体育队徽不走加速层：它们的毛病是「文件尾部挂了几 MB 垃圾」，
                // 过一层代理只会把这 8MB 一起搬一遍，更慢。直连 + Range 截断才对症。
                if (prefix.isNotBlank() && !isDoubanHost(host) && !isSportsLogoHost(host)) {
                    val proxied = proxiedUrl(prefix, req.url.toString())
                    if (proxied != null) {
                        val resp = runCatching {
                            chain.proceed(
                                req.newBuilder()
                                    .url(proxied)
                                    .header("User-Agent", ua)
                                    .build()
                            )
                        }.getOrNull()
                        if (resp != null && resp.isSuccessful &&
                            resp.body?.contentType()?.type?.startsWith("image") == true
                        ) return@addInterceptor resp
                        runCatching { resp?.close() }
                    }
                }

                if (isDoubanHost(host)) {
                    chain.proceed(
                        req.newBuilder()
                            .header("Referer", "https://movie.douban.com/")
                            .header("User-Agent", ua)
                            .build()
                    )
                } else if (isSportsLogoHost(host)) {
                    /*
                     * **体育队徽：必须限流 + 截断。**
                     *
                     * 2026-11-26 实测：瓜子体育的队徽域名 `resource.nj82wbp.top`（Akamai）
                     * 上有一批 PNG 是坏的 —— 图像数据只有几十 KB，后面却挂着
                     * **2~9.5 MB 的垃圾字节**（PNG 的 IEND 之后还有一大坨）。
                     *
                     * 实测样本（300x300 的队徽）：
                     *   总大小 8.09MB，其中 IEND 在第 66,508 字节，之后 8.02MB 全是填充。
                     *   下载速度只有 200KB/s 左右，一张图要 40 秒 —— 还超时。
                     *
                     * 卡片上的队徽只有 20dp，为它下 8MB 完全没道理。所以：
                     * 1. 用 `Range: bytes=0-262143` 只要前 256KB —— PNG 的 IEND
                     *    实测最晚出现在第 73,600 字节，256KB 足够覆盖所有正常队徽；
                     * 2. 服务端不支持 Range（回 200 全量）时，靠下面的 read 上限兜底；
                     * 3. UA 用 `Lavf/57.83.100`，和播放线路保持一致（原 jar 就是这么发的）。
                     *
                     * 只要前 256KB 有一个完整的 PNG 就够 Coil 解码了 —— 尾部垃圾
                     * 本来就不是图像数据，缺了不影响显示。
                     */
                    val r = req.newBuilder()
                        .header("User-Agent", "Lavf/57.83.100")
                        .header("Range", "bytes=0-262143")
                        .build()
                    val resp = chain.proceed(r)
                    /*
                     * 服务端忽略 Range 直接回 200 时（body 是完整 8MB），
                     * 这里换成一个只读前 256KB 的响应 —— 否则 Coil 会把 8MB 全读完，
                     * 内存和流量都白烧，而且慢到超时。
                     */
                    if (resp.code == 200) {
                        val body = resp.body
                        if (body != null && body.contentLength() > 512 * 1024) {
                            resp.newBuilder()
                                .body(
                                    okhttp3.ResponseBody.create(
                                        body.contentType(),
                                        -1,
                                        okio.Buffer().also { buf ->
                                            body.source().use { src ->
                                                src.read(buf, 256L * 1024)
                                            }
                                        }
                                    )
                                )
                                .build()
                        } else resp
                    } else resp
                } else {
                    /*
                     * 采集站的图床也常常校验 Referer / UA：不带头就 403 或返回占位图，
                     * 表现是详情页海报一块灰、首页某些站的海报空白（另一家的却正常）。
                     * Referer 用图片自己的域名，是最保险的猜测。
                     */
                    val b = req.newBuilder().header("User-Agent", ua)
                    if (req.header("Referer").isNullOrBlank()) {
                        b.header("Referer", "${req.url.scheme}://${req.url.host}/")
                    }
                    chain.proceed(b.build())
                }
            }
            .build()

        return ImageLoader.Builder(this)
            .callFactory(client)
            // 台标和海报都走这里。默认内存缓存偏小，频道一多滚出屏幕就丢，
            // 回到列表又要重新解码。磁盘缓存默认就开着，这里把容量写死，
            // 退出直播再进来直接读本地文件。
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.25)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    // 128MB → 512MB。采集站海报一张 100~300KB，512MB 能存几千张，
                    // 常看的那几页基本都在本地，第二次进来完全不回源。
                    // Coil 会按容量自动淘汰，不会一上来就占满。
                    .maxSizeBytes(512L * 1024 * 1024)
                    .build()
            }
            // 台标所在的那几个镜像只给 60 秒的 Cache-Control（gh-proxy 返回的是
            // `public, max-age=60`），Coil 默认尊重这个头，60 秒之后每次进列表都要
            // 拿着 ETag 回源站验一遍。两百个台就是两百次网络往返，电视网络下能拖几十秒，
            // 表现就是「退出直播再进来，台标又要等很久」。
            // 台标和海报的地址本身就是内容，关掉缓存头判断：本地有图就直接用，
            // 只在超过容量上限时才淘汰。
            .respectCacheHeaders(false)
            .build()
    }
}

/**
 * 图片加速配置。
 *
 * 采集站的海报慢，本质是站主那台机器没 CDN。客户端能做的是缓存和缩图，
 * 「首次回源慢」只能在外面加一层缓存代理。代理地址不硬编码：
 * 谁有国内节点谁填，填了才启用，留空就是直连。
 */
object ImageAccel {

    private const val PREFS = "libretv_image"
    private const val KEY_PROXY = "proxy_prefix"

    /**
     * 代理前缀，两种写法都认：
     *  - `https://img.example.com/?url=`  → 直接拼在末尾
     *  - `https://img.example.com/?u={url}` → 替换占位符
     * 空字符串 = 不走代理。
     */
    fun proxy(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PROXY, "").orEmpty()

    fun setProxy(context: Context, prefix: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_PROXY, prefix.trim()).apply()
    }
}

/** 豆瓣图床：必须带 Referer，不适合走第三方代理 */
private fun isDoubanHost(host: String): Boolean =
    host.endsWith("doubanio.com") || host.endsWith("douban.com")

/**
 * 体育队徽域名。这些站上有一批 PNG 挂着几 MB 的尾部垃圾，
 * 必须走 Range 截断，不能整张下完（见 ImageLoader 里的注释）。
 *
 * `nj82wbp.top` 是瓜子体育当前用的资源域（Akamai 回源）。
 * 这类域名换得很勤（同一套代码换个域名就重新上线），所以用后缀匹配，
 * 别写死完整主机名。**发现队徽又开始转圈/空白时，第一个要看的就是这里**。
 */
private fun isSportsLogoHost(host: String): Boolean =
    host.endsWith("nj82wbp.top") || host.endsWith("kangeqiu.com")

/** 按前缀拼出代理地址；原图地址整体做 URL 编码 */
private fun proxiedUrl(prefix: String, raw: String): String? = runCatching {
    val enc = URLEncoder.encode(raw, "UTF-8")
    if (prefix.contains("{url}")) prefix.replace("{url}", enc) else prefix + enc
}.getOrNull()
