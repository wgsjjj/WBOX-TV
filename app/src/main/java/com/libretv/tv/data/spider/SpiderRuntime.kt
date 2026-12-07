package com.libretv.tv.data.spider

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import dalvik.system.DexClassLoader
import com.libretv.tv.data.DebugLog
import java.io.File

/**
 * TVBox spider 运行时。
 *
 * 这里加载三个东西（同一个 [DexClassLoader]，`dexPath` 用路径分隔符拼起来，
 * 这样 jar 里的站类继承的 `Spider` 就是 dex 里那一个实例，不会出现
 * "同一个类被两个加载器各加载一份"导致的 `instanceof` 失效）：
 * - `assets/spider/catvod.dex`：**蜂蜜影视的整份 classes.dex**（8262 个类，10.4MB）。
 *   早期版本在这里放的是"只挑 `com.github.catvod.**` 的 1202 类子集"，那是错的：
 *   宿主的 catvod 代码被 R8 和 App 一起混淆过，里面直接引用了宿主的支撑类
 *   （默认包短名，如 `Loz1;`、`Lsz1;`、`Lta1;`、`Llv1;`……共 862 个），
 *   只挑 catvod 就等于把这些支撑抽走，一跑到日志/线程池/网络回调就
 *   `NoClassDefFoundError: Failed resolution of: Loz1;`。
 *   实测：从 catvod 的 113 个类出发做全引用闭包，能拉出 **7874 个类**（占宿主 74%），
 *   也就是说这个子集本身就是宿主的绝大部分，瘦不下来 —— 直接整份搬最省事也最可靠。
 * - `assets/spider/spider_666.jar`：配置里 `spider` 字段指向的那个 jar，内含 85 个站。
 * - `assets/spider/mergefix.dex`：1052 字节，**`merge/merge/b/Xd` 的真实副本**。
 *   666.jar 里 `merge/b/X.smali` 把包名多写了一层（`merge/merge/b/Xd`），
 *   全 jar 只有这一处。注意 `merge/b/Xd` 是 `PUBLIC FINAL`，**不能靠继承打别名**
 *   （上一版就是 `class Xd extends merge.b.Xd`，直接 `VerifyError: Superclass ...
 *   is final`），必须把这个类原样复制一份、改包名。
 *   它救回 8 个站（Pan/PanQuark/PanUC/Push/Proxy/Wogg/JjSou/PanWebShareHJ）。
 *
 * 其余结论（2026-11-11 用 dexdump + 调用图分析，别再按旧结论改注释）：
 * - 666.jar 共 4002 个类，其中 **2860 个是 `spider.merge.**`** —— 那套被重命名合并的
 *   解析库（jsoup/选择器/正则/集合）**本来就在 jar 里**，不缺。
 * - 真正缺的是 **129 个类**，全在 `merge/C0/...`（选择器、集合、正则）；公开的 5 份
 *   spider.jar 版本/混淆映射都对不上，补不齐。按方法级可达性分析，只有
 *   **XBPQ / XBPQa / XBPQb / XBPQc**（笔趣阁系列）4 个站会踩到，其余 179 站不受影响。
 * - 走 JS 的站需要 QuickJS 的 so，本项目没带，会失败。
 * - gson **必须是 2.10.x，别升 2.11**：2.11 把 JsonReader 默认 strictness 从 LENIENT
 *   改成 LEGACY_STRICT，站返回的脏 JSON（BOM、前导空行）会直接抛 MalformedJsonException。
 *   运行时 dex 里自带 gson 2.11，但双亲委派下生效的是 App 这份，所以要显式钉在 2.10.1。
 */
object SpiderRuntime {

    private const val TAG = "Spider"
    private const val ASSET_DEX = "spider/catvod.dex"
    /*
     * 干净版 catvod（2026-12-02 新增）。
     *
     * 用 FongMi 的 `catvod` 模块源码（分支 fongmi）编译：54 个 java 文件 → 230 个类，
     * **不含任何 `sun.misc.Unsafe` 引用**，`Spider` 的五个字段、`safeDns()`、
     * `init(Context,String)` 与旧版逐字一致。
     *
     * 它排在 dexPath 最前面：同名的类取这份干净实现，旧 `catvod.dex` 降级为「依赖库兜底」
     * （guava / sardine / smbj / brotli 等 8000 个类还在里面，我们没重编）。
     *
     * 目的：修 `csp_Apple4K` 的堆损坏崩溃 —— 详见 docs/APPLE4K-CRASH.md 第七节。
     */
    private const val ASSET_CLEAN = "spider/catvod-clean.dex"
    private const val ASSET_JAR = "spider/spider_666.jar"
    private const val ASSET_FIX = "spider/mergefix.dex"
    private const val KEY_VERSION = "spider_runtime_ver"

    @Volatile
    private var loader: DexClassLoader? = null

    /**
     * 当前 [loader] 是按哪批配置 jar 建的（文件名集合，文件名带 md5）。
     *
     * 用来识别「上游把 jar 换新了」——见 [ensure] 里的说明。
     * 空串表示还没建过加载器。
     */
    @Volatile
    private var loaderSig: String = ""

    /** 上次检查 jar 签名的时间（节流用，见 [ensure]） */
    @Volatile
    private var sigCheckedAt: Long = 0L

    /** jar 签名检查间隔：3 秒内不重复扫目录 */
    private const val SIG_CHECK_INTERVAL_MS = 3_000L

    @Volatile
    private var initError: String = ""

    @Volatile
    private var initDone = false

    /** Init.init 为什么没跑成（跑了但抛异常时才有值） */
    @Volatile
    private var initCallError: String? = null

    /** 上一次失败的原因；空串表示没失败过 */
    fun lastError(): String = initError

    fun isReady(): Boolean = loader != null

    /**
     * 主加载器：`catvod.dex` + **配置 jar** + mergefix。
     *
     * 这是 2.9.13 那套能跑的组合，2.9.15 我照蜂蜜拆成「一 jar 一 loader」后
     * 站点基类换了来源，结果绝大部分站都不播了 —— 回退。
     *
     * 但也不完全回到从前：**站点级 jar 不再进主加载器**。
     * 之前把它们混进来，才出现「别的订阅里的旧 Proxy 顶掉配置 jar 里的新 Proxy」，
     * 咕噜4K 报 `NoSuchMethodError: getUrl()`。站点 jar 改成兜底用（见 [newSite]）。
     */
    @Synchronized
    fun ensure(context: Context): DexClassLoader? {
        /*
         * ===== 配置 jar 换了要重建加载器（2026-11-29 修）=====
         *
         * 用户反馈「上游脚本更新了，英超 埃弗顿 vs 利物浦 看不见，直播中也没有比赛」，
         * 卸载重装后就正常了 —— 正好证明问题在这句缓存上。
         *
         * 原来只有一句 `loader?.let { return it }`：**进程内建过一次就永远返回它**。
         * 上游把配置 jar 从 gs12 换成 gs14（新增英超/英超预告两个分类）后，
         * 订阅刷新明明把新 jar 下到了本地、`SpiderJars.list` 也能看到新文件，
         * 但只要 APP 没被杀掉，这里拿的还是**旧 loader**，加载的仍是旧 jar 的类，
         * 新分类自然永远不会出现。用户只能卸载重装 —— 体感就是「更新了也没用」。
         *
         * 现在用「配置 jar 文件名集合」当签名（`SpiderJars` 的文件名带 md5，
         * 内容变了文件名就变）。签名不一致时丢掉旧 loader 重建：
         * - 新 jar 的类立刻生效，不用重启/卸载
         * - 同时把站点实例也清掉 —— 那些实例是旧 jar 的类建的，
         *   留着会让 `newSite` 命中旧对象（成员变量里还是旧逻辑）
         *
         * ## 为什么要节流
         *
         * `SpiderJars.list` 每次都扫目录（还会顺手删残留文件），而 `ensure` 调用很频繁
         * （建站、搜索、详情、播放都要走）。每次扫盘在低端盒子上会明显拖慢，
         * 所以 3 秒内不重复检查 —— jar 换新最多延迟 3 秒生效，体感无差异。
         */
        if (loader != null) {
            val now = System.currentTimeMillis()
            if (now - sigCheckedAt >= SIG_CHECK_INTERVAL_MS) {
                sigCheckedAt = now
                val sig = runCatching {
                    SpiderJars.list(context).filter { !it.name.startsWith("s_") }
                        .joinToString(",") { it.name }
                }.getOrDefault(loaderSig)
                if (sig != loaderSig) {
                    DebugLog.log(TAG, "配置 jar 已变化（$loaderSig → $sig），重建加载器")
                    loader = null
                    /*
                     * `initError` 也要清：它可能是**旧 jar 加载失败**留下的。
                     * 不清的话下面那句 `if (initError.isNotBlank()) return null`
                     * 会把新 jar 一并挡住，新 jar 明明没问题却永远用不上。
                     */
                    initError = ""
                    instances.clear()
                    locks.clear()
                    jarLoaders.clear()
                    loaderSig = sig
                }
            }
            loader?.let { return it }
        }
        if (initError.isNotBlank()) return null
        return try {
            val dir = File(context.filesDir, "spider").apply { mkdirs() }
            val dex = copyAsset(context, ASSET_DEX, File(dir, "catvod.dex"))
            val clean = copyAsset(context, ASSET_CLEAN, File(dir, "catvod-clean.dex"))
            val fix = copyAsset(context, ASSET_FIX, File(dir, "mergefix.dex"))
            val odex = File(dir, "odex").apply { mkdirs() }

            /*
             * **内置 666 jar 必须保留**。
             *
             * 2.9.16 我为了「不让站点 jar 污染」把它整个去掉了，结果爱美剧这类
             * 站点的换地址代码去调一个只在内置 jar 里存在的类时，直接卡死在请求链路上
             * （实测 30 秒 Socket.connect 超时，2.9.13 含内置 jar 时只要 4 秒）。
             *
             * 顺序：配置 jar 在前（它的 Proxy 等辅助类是新版，咕噜4K 需要 getUrl），
             * 内置 jar 在后兜底缺失的类。
             */
            // 第一次读列表就会把旧版本残留的 jar 清掉（见 SpiderJars.list 的注释）
            val cfgJars = SpiderJars.list(context).filter { !it.name.startsWith("s_") }
            val bundled = if (cfgJars.isEmpty()) bundledJar(context) else null
            /*
             * ===== 顺序：catvod.dex 必须排最前（2026-12-01 实测确认）=====
             *
             * 曾经怀疑「catvod.dex 的 Spider 有 5 个字段、allspider.jar 里那个一个字段都没有
             * → 子类字段偏移错位 → 堆损坏」，于是把配置 jar 提到前面试了一次。
             * **结论是错的，而且装机就崩**：
             *
             * ```
             * NoSuchMethodError: No static method safeDns()Lokhttp3/Dns;
             *   in class Lcom/github/catvod/crawler/Spider;
             *   at com.github.catvod.spider.Init$2.run
             * ```
             *
             * 说明 allspider.jar 里那个 0 字段的 `Spider` 只是**残缺的诱饵类**
             * （合并工程时被打进去的旧壳），jar 里真正的代码（`Init` + 4948 个站点类）
             * 全是按 catvod.dex 那份「5 字段 + 静态 safeDns()」编译的。
             * catvod.dex 排第一，两边才是同一世代。
             *
             * 所以「字段偏移错位」不是堆损坏的原因 —— 这条线到此排除，别再试了。
             */
            val dexPath = (listOf(clean, dex) + cfgJars + listOfNotNull(bundled) + listOf(fix))
                .joinToString(File.pathSeparator) { it.absolutePath }
            DebugLog.log(
                TAG,
                "主加载器：catvod.dex" +
                        (if (cfgJars.isEmpty()) " + 内置 666 jar" else " + ${cfgJars.size} 个配置 jar") +
                        (cfgJars.take(3).joinToString("") { " [${it.name}]" })
            )
            val cl = DexClassLoader(dexPath, odex.absolutePath, null, context.classLoader)
            callInit(cl, context)
            loader = cl
            // 记下这批 jar 的签名，下次 ensure 才知道有没有换新
            loaderSig = runCatching {
                cfgJars.joinToString(",") { it.name }
            }.getOrDefault("")
            sigCheckedAt = System.currentTimeMillis()
            cl
        } catch (e: Throwable) {
            initError = describe(e)
            DebugLog.log(TAG, "运行时加载失败：$initError")
            null
        }
    }

    /**
     * 兜底 jar（只在站点没有归属 jar 时用）。
     *
     * 2026-12-01 起 `spider_666.jar` 已从 assets 移除（用户要求删掉多余的）：
     * 现在点播配置只有一个顶层 `allspider.jar`，体育两个站各自带 jar，
     * 那份 666 的 85 站老 jar 已经没有调用场景，留着只是白占 2MB。
     *
     * 方法保留是为了「以后要加兜底 jar 时只改 ASSET_JAR 一处」，
     * 但**资产不存在时必须安静返回 null**，不能抛异常 ——
     * 否则每个没配 jar 的站点都会在加载器构建阶段失败。
     */
    private fun bundledJar(context: Context): File? = runCatching {
        val exists = runCatching { context.assets.open(ASSET_JAR).close() }.isSuccess
        if (!exists) return@runCatching null
        val dir = File(context.filesDir, "spider").apply { mkdirs() }
        copyAsset(context, ASSET_JAR, File(dir, "spider_666.jar"))
    }.getOrNull()

    /** each jar 一个加载器，缓存住（对应蜂蜜 qp1 里那个 map） */
    private val jarLoaders = java.util.concurrent.ConcurrentHashMap<String, DexClassLoader>()
    private val jarLock = Any()

    /**
     * 给某个 jar 建（或取）它自己的加载器。
     *
     * 和蜂蜜 `qp1.m(File)` 一一对应：parent 是宿主加载器，optDir 用 jar 所在目录。
     */
    private fun loaderFor(context: Context, jar: File?): DexClassLoader? {
        val host = ensure(context) ?: return null
        if (jar == null || !jar.isFile) return host
        // Android 14 起 DexClassLoader 不吃可写的 dex/jar
        runCatching { if (jar.canWrite()) jar.setReadOnly() }
        jarLoaders[jar.absolutePath]?.let { return it }
        synchronized(jarLock) {
            jarLoaders[jar.absolutePath]?.let { return it }
            val parentDir = jar.parentFile?.absolutePath.orEmpty()
            return try {
                val l = DexClassLoader(jar.absolutePath, parentDir, parentDir, host)
                // 蜂蜜每个 jar loader 都会自己跑一次 Init.init(App)
                callInit(l, context)
                jarLoaders[jar.absolutePath] = l
                DebugLog.log(TAG, "jar 加载器就绪：${jar.name}")
                l
            } catch (e: Throwable) {
                DebugLog.log(TAG, "jar 加载失败（${jar.name}）：${describe(e)}")
                host
            }
        }
    }

    /**
     * 拉起 `Init.init(Application)`。
     *
     * **必须传 applicationContext**：Init.init 反汇编第一件事就是
     * `check-cast v2, Landroid/app/Application;`，传 Activity 会 ClassCastException，
     * 再被反射包成 message 为 null 的 InvocationTargetException。
     */
    private fun callInit(cl: ClassLoader, context: Context) {
        val app = context.applicationContext
        try {
            val initCls = Class.forName("com.github.catvod.spider.Init", true, cl)
            initCls.getMethod("init", Context::class.java).invoke(null, app)
            initDone = true
        } catch (e: Throwable) {
            initCallError = describe(e)
            DebugLog.log(TAG, "Init.init 失败：$initCallError")
        }
    }

    /**
     * 注入 `siteKey / net / local`（对应蜂蜜 qp1.l 的三行赋值）。
     *
     * 全部反射 + runCatching：字段不存在、构造器签名不合、类缺失一律跳过，
     * 绝不能因为「注入失败」把本来能跑的站弄挂。
     */
    private fun injectSpiderFields(obj: Any, key: String, cl: ClassLoader) {
        /*
         * 三个字段分别用哪个类去注入。
         *
         * `net` / `siteKey` / `local` 声明在基类 `Spider` 上，但基类**可能不止一层**
         * （`Xxx extends Spider extends Base`）。以前只取 `obj.javaClass.superclass`
         * 这一层，字段在更上层时就 `NoSuchFieldException`，然后被 runCatching 静默吞掉 ——
         * 日志里「注入 net 一次都没有」就是这么来的。
         * 现在沿继承链往上找，直到找到声明该字段的那一层。
         */
        fun findField(name: String): java.lang.reflect.Field? {
            var c: Class<*>? = obj.javaClass
            var depth = 0
            while (c != null && c != Any::class.java && depth++ < 8) {
                val cur = c
                runCatching { cur.getDeclaredField(name) }.getOrNull()?.let { return it }
                c = cur.superclass
            }
            return null
        }

        fun setIfNull(name: String, value: Any?) {
            if (value == null) return
            val f = findField(name)
            if (f == null) {
                DebugLog.log(TAG, "注入 $name 失败：继承链上找不到这个字段")
                return
            }
            runCatching {
                f.isAccessible = true
                if (f.get(obj) == null) {
                    f.set(obj, value)
                    DebugLog.d(TAG) { "注入 $name 成功（${value.javaClass.simpleName}）" }
                } else {
                    // 已经有值：站自己初始化过，不动它，但要说清楚为什么没打「成功」
                    DebugLog.d(TAG) { "跳过注入 $name（字段已有值）" }
                }
            }.onFailure {
                DebugLog.log(TAG, "注入 $name 失败：${describe(it)}")
            }
        }

        setIfNull("siteKey", key)

        // Local(String)：站点自己的缓存目录
        runCatching { Class.forName("com.github.catvod.utils.Local", true, cl) }
            .getOrNull()
            ?.let { c ->
                runCatching { c.getConstructor(String::class.java).newInstance(key) }
                    .getOrNull()
                    ?.let { setIfNull("local", it) }
            }

        /*
         * Net(Cookies, String)：带 cookie 的请求封装。
         *
         * ## 之前为什么一直失败（2026-11-27 反编译定位）
         *
         * 日志里 `注入 siteKey` / `注入 local` 各 32 次，`注入 net` **一次都没有**，
         * 报的是 `NullPointerException: ... Reference.get() on a null object reference`。
         *
         * `Net(Cookies, String)` 的字节码第一步就是：
         * ```
         * invoke-static OkHttp.client() : Lokhttp3/OkHttpClient;
         * ```
         * 也就是**先取 catvod 的全局 OkHttp 单例**。而我们从来没有初始化过它 ——
         * 它内部依赖一个静态软引用（`Reference`），没被 `Init.init` 或
         * `Startup` 撑起来就是 null，于是 NPE 在构造器里就炸了。
         *
         * 蜂蜜的做法（`Startup.create`）：**主动跑一次**
         * `OkHttp.dns().setDoh(...)` 把 `OkHttp$Loader.INSTANCE` 的类初始化勾起来。
         * 我们这里取 `OkHttp.client()` 读一下，效果相同 —— 都是触发类初始化。
         *
         * Cookies 也不用再造空壳代理：`Net$Cookies` 自带静态常量 `NONE`
         * （`access: 0x0019 PUBLIC STATIC FINAL`），蜂蜜用的是自己实现的
         * `JsHost.INSTANCE`（多了 WebView cookie 能力），我们用内置的 `NONE` 足够。
         */
        runCatching {
            val netCls = Class.forName("com.github.catvod.net.Net", true, cl)
            val cookiesCls = Class.forName("com.github.catvod.net.Net\$Cookies", true, cl)

            // ① 先把 catvod 的 OkHttp 单例撑起来（缺这一步 Net 构造器必 NPE）
            runCatching {
                val okCls = Class.forName("com.github.catvod.net.OkHttp", true, cl)
                okCls.getMethod("client").invoke(null)
                DebugLog.d(TAG) { "catvod OkHttp 单例已初始化" }
            }.onFailure {
                DebugLog.log(TAG, "catvod OkHttp 初始化失败：${describe(it)}")
            }

            // ② 优先用内置的 Cookies.NONE，其次才退回动态代理
            val cookies: Any? = runCatching {
                cookiesCls.getField("NONE").get(null)
            }.getOrNull() ?: runCatching {
                java.lang.reflect.Proxy.newProxyInstance(cl, arrayOf(cookiesCls)) { _, m, _ ->
                    when {
                        m.returnType == Void.TYPE -> null
                        m.returnType == java.lang.Boolean.TYPE -> false
                        m.returnType == Integer.TYPE -> 0
                        m.returnType == String::class.java -> ""
                        else -> null
                    }
                }
            }.getOrNull()

            if (cookies == null) {
                DebugLog.log(TAG, "注入 net 失败：拿不到 Cookies 实现")
                return@runCatching
            }

            val ctor = netCls.constructors.firstOrNull {
                it.parameterTypes.size == 2 &&
                        it.parameterTypes[0].isAssignableFrom(cookiesCls) &&
                        it.parameterTypes[1] == String::class.java
            }
            if (ctor == null) {
                DebugLog.log(
                    TAG,
                    "注入 net 失败：Net 没有 (Cookies, String) 构造器，实际有 " +
                            netCls.constructors.joinToString(" / ") {
                                it.parameterTypes.joinToString(",") { p -> p.simpleName }
                            }.take(160)
                )
                return@runCatching
            }
            ctor.isAccessible = true
            val inst = ctor.newInstance(cookies, key)
            setIfNull("net", inst)
            DebugLog.d(TAG) { "注入 net 成功（${inst.javaClass.simpleName}）" }
        }.onFailure {
            /*
             * 降成 debug：这条失败和播放卡住无关，之前一直被我当成重要线索。
             *
             * 2026-11-27 用 dexdump 扫了 666.jar 全部 4002 个类：
             * 没有任何一处引用 com/github/catvod/net 这个包（出现 0 次）。
             * 也就是说这些站点的代码里根本没人读 spider.net —— 它只是
             * catvod 基类 Spider 上的一个字段，属于「有但不用」。
             *
             * 报错本身是 Net(Cookies,String) 构造器内部取静态软引用时 NPE，
             * 修不修都不影响播放，就别再让它刷屏误导排查方向了。
             */
            DebugLog.d(TAG) { "注入 net 跳过（${describe(it)}）—— 这些站不用这个字段，无影响" }
        }
    }

    /**
     * 丢掉宿主加载器、所有 jar 加载器和站实例，下次 [ensure] 重建。
     *
     * 换过引擎组件（订阅刷新下载了新 jar）之后必须调：旧实例对应的类来自旧加载器，
     * 和新加载器里的同名类不是同一个 Class，混用会 ClassCast。
     */
    @Synchronized
    fun reset() {
        loader = null
        // 顺便清签名：下次 ensure 重新记录，避免拿旧签名误判「没变化」
        loaderSig = ""
        sigCheckedAt = 0L
        initError = ""
        initDone = false
        initCallError = null
        instances.clear()
        locks.clear()
        jarLoaders.clear()
        DebugLog.log(TAG, "运行时已重置（引擎组件有更新）")
    }

    /** 同一个站类只建一个实例（站里常把 cookie/配置缓存在成员变量上） */
    private val instances = java.util.concurrent.ConcurrentHashMap<String, Any>()

    /**
     * 只清站点实例，不动加载器。
     *
     * 换线路时用：某条线路的 `playerContent` 超时后，站点对象内部可能还攥着
     * 类级锁或半截状态（jar 里的 `LOCK` 字段）。保留 jar 加载器（重新加载要几秒）
     * 但把实例扔掉，下一条线路会 `newSite` 出一个全新对象，锁和成员状态都是干净的。
     *
     * 和 [reset] 的区别：reset 连 dex/jar 加载器一起重建，代价大，适合「整站都废了」；
     * 这里只重建实例，几十毫秒，适合「换条线路再试」。
     */
    @Synchronized
    fun resetInstances() {
        val n = instances.size
        instances.clear()
        if (n > 0) DebugLog.log(TAG, "已清空 $n 个站点实例（换线重试用）")
    }

    /**
     * IPv4 优先的 DNS。
     *
     * ## 为什么必须自己指定（2026-11-27，日志实证）
     *
     * 13:29 的日志里，所有卡住的线程栈顶都是同一个：
     * ```
     * at libcore.io.Linux.poll(Native Method)
     * at libcore.io.IoBridge.isConnected(IoBridge.java:326)   ← TCP 握手没完成
     * at java.net.Socket.connect(Socket.java:646)
     * at okhttp3.internal.platform.Platform.connectSocket(Platform.kt:128)
     * ```
     * 也就是说卡在**建连**，不是握手、不是读数据。而同一时刻我们对
     * `amj79.com` 的分层探测是 `dns=20ms tcp=80ms tls=102ms` —— 网络完全正常，
     * 用户也说「蜂蜜 App 那边正常秒播」。
     *
     * 差别在**连哪个地址**：OkHttp 默认按 `InetAddress.getAllByName` 的顺序逐个连，
     * 而 Android 常常把 AAAA（IPv6）排在前面。IPv6 **有地址但没有可用路由**时，
     * connect 不会立刻报错，而是**静默丢包直到超时**。
     * 这个坑项目里 [com.libretv.tv.data.DoubanApi] 和
     * [com.libretv.tv.data.sports.GuaziSports] 都踩过，各自写了注释 ——
     * 但他们都是给「自己的」client 配的，**jar 站点自建的 client 我们从来没管过**。
     *
     * 所以这里做两件事：IPv4 排前面；把每次解析结果打进日志（下次直接能看到连的是谁）。
     */
    private val ipv4FirstDns = object : okhttp3.Dns {
        override fun lookup(hostname: String): List<java.net.InetAddress> {
            val all = runCatching { java.net.InetAddress.getAllByName(hostname).toList() }
                .getOrElse { e ->
                    DebugLog.log(TAG, "DNS $hostname 失败：${describe(e)}")
                    return emptyList()
                }
            val v4 = all.filterIsInstance<java.net.Inet4Address>()
            val v6 = all.filterIsInstance<java.net.Inet6Address>()
            val ordered = v4 + v6
            if (ordered.size > 1) {
                // 多个地址时逐个连会成倍放大耗时，这条日志能直接看出重试预算够不够
                DebugLog.log(
                    TAG,
                    "DNS $hostname → ${ordered.joinToString(", ") { it.hostAddress.orEmpty() }} " +
                            "（v4=${v4.size} v6=${v6.size}，按这个顺序连）"
                )
            }
            return ordered.ifEmpty { all }
        }
    }

    /**
     * 换成「只解析 IPv4」的 DNS，并挂到**我们自己**的 client 上。
     *
     * ## 定位过程（2026-11-27，逐层排除）
     *
     * 15:46 日志里最有力的一组对照，同一域名、同一时刻：
     * ```
     * [Spider] 网络探测 amj79.com dns=17ms tcp=75ms tls=93ms        ← 我们的探测，75ms 通
     * [Spider] 线程「spider-call」栈：
     *     at libcore.io.Linux.poll(Native Method)
     *     at java.net.Socket.connect(Socket.java:646)
     *     at com.android.okhttp.internal.Platform.connectSocket    ← jar 的请求，卡满 30 秒
     * ```
     * 卡点在**建连**，不是握手、不是读数据。差别只剩「先连哪个地址」——
     * IPv6 有地址但没路由时 connect 不报错，静默丢包到超时，栈顶就是 `poll`。
     *
     * ## 为什么最终没有靠这里解决 jar 的问题
     *
     * 试过三条路，前两条都不通：
     * 1. 反射改 jar 站点里的 `OkHttpClient` 字段 → jar 里很多 client 是**局部变量**，
     *    建完就 `.newCall().execute()`，根本没有字段可改
     * 2. 改 `okhttp3.Dns.SYSTEM` → 它是 `static final`，
     *    实测 `IllegalAccessException: Can not set static final`（JDK 直接拒绝），
     *    ART 上同样不可靠
     *
     * 最终解在 `LibreTVApp.onCreate`：设系统属性
     * `java.net.preferIPv4Stack=true`，让 libcore 的 `getAllByName`
     * **只返回 IPv4**，IPv6 压根不进候选（这是 jar 作者自己在 `<clinit>` 里用的办法）。
     *
     * 这个 `ipv4FirstDns` 保留下来给**我们自己的** client（[com.libretv.tv.data.HttpClient]
     * 和 `GuaziSports`）用：它们能显式设 dns，多一层保险，也让日志能看到解析结果。
     */

    /**
     * 把 jar 站点**自建**的 OkHttpClient 统一打补丁：IPv4 优先 + 短连接超时。
     *
     * ## 为什么连超时也要改
     *
     * `XbJz.init()` 的字节码是 `connectTimeout(15, SECONDS)`（反编译实证）。
     * OkHttp 是**逐个地址**连的，一个域名有 3 个地址就是 45 秒 ——
     * 我们的 6 秒 / 20 秒预算全被第一个坏地址吃光，永远轮不到能用的那个。
     * 改成 4 秒后，20 秒内足够把三个地址都试一遍。
     *
     * `newBuilder()` 会保留站点自己设的一切（拦截器、trustAll、读写超时、连接池），
     * 只覆盖 dns 和 connectTimeout，语义上只是「换一种连法」，不改站点行为。
     */
    private fun patchHttpClients(site: Any, api: String) {
        val seen = java.util.Collections.newSetFromMap(
            java.util.IdentityHashMap<Any, Boolean>()
        )
        var patched = 0
        var failed = 0

        /*
         * 往 final 字段里塞值。
         *
         * `XbJz$Crypt.client` 字节码里是 `PRIVATE FINAL`，普通 `Field.set` 在部分
         * ART 版本上会抛 `IllegalAccessException: final field`。这里把 `modifiers`
         * 里的 FINAL 位去掉再 set —— 对这个用途（换一个同类实例）是安全的，
         * 字段类型没变，只是不让 JIT 把它当常量折叠。
         */
        fun forceSet(f: java.lang.reflect.Field, owner: Any, value: Any) {
            try {
                f.set(owner, value)
            } catch (e: IllegalAccessException) {
                val mf = java.lang.reflect.Field::class.java.getDeclaredField("modifiers")
                mf.isAccessible = true
                mf.setInt(f, f.modifiers and java.lang.reflect.Modifier.FINAL.inv())
                f.set(owner, value)
            }
        }

        fun patchFields(owner: Any, depth: Int) {
            if (!seen.add(owner)) return
            var c: Class<*>? = owner.javaClass
            var guard = 0
            while (c != null && c != Any::class.java && guard++ < 6) {
                for (f in c.declaredFields) {
                    runCatching {
                        when {
                            okhttp3.OkHttpClient::class.java.isAssignableFrom(f.type) -> {
                                f.isAccessible = true
                                val old = f.get(owner) as? okhttp3.OkHttpClient
                                    ?: return@runCatching
                                if (old.dns === ipv4FirstDns) return@runCatching  // 已经补过
                                val neo = old.newBuilder()
                                    .dns(ipv4FirstDns)
                                    .connectTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
                                    .build()
                                forceSet(f, owner, neo)
                                patched++
                            }
                            /*
                             * 再往下一层找：`XbJz.crypt`（Crypt）这类内部对象
                             * 自己也攥着一个 client，不补它等于没补。
                             */
                            depth < 2 && !f.type.isPrimitive && !f.type.isArray &&
                                    f.type.name.startsWith("com.github.catvod") -> {
                                f.isAccessible = true
                                f.get(owner)?.let { patchFields(it, depth + 1) }
                            }
                        }
                    }.onFailure {
                        failed++
                        DebugLog.log(TAG, "$api 的 client 补丁失败（${f.name}）：${describe(it)}")
                    }
                }
                c = c.superclass
            }
        }

        runCatching { patchFields(site, 0) }
        if (patched > 0) {
            DebugLog.log(
                TAG,
                "$api：${patched} 个 OkHttpClient 已改为 IPv4 优先 + 4 秒连接超时" +
                        (if (failed > 0) "（$failed 个失败）" else "")
            )
        } else {
            DebugLog.log(TAG, "$api：没有找到可补的 OkHttpClient 字段")
        }
    }

    /**
     * 每站一把锁。
     *
     * 早期这里是整个方法的 `@Synchronized`（对象锁），后果很严重：并发搜 8 个站时，
     * **8 个线程会排队串行建站**，而建站里要跑 `init(context, ext)` —— 网盘类站的 init
     * 经常发网络请求（拿 cookie、解密配置、探测可用线路）。只要有一个站卡住，
     * 其余 7 个全部堵在锁上，整个搜索永远出不来结果。
     * 改成每站一把锁：不同站并行，同一个站仍然只建一次。
     */
    private val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    /**
     * 建一个站对象并 `init(context, ext)`。
     * @param api 配置里 `api` 字段的原值，如 `csp_Douban`、`csp_AppYs`
     */
    fun newSite(context: Context, api: String, ext: String): Any? {
        /*
         * ===== 剥掉 `#key` 后缀（2026-11-29）=====
         *
         * 同一个 spider 类服务多个站时（`csp_AppGet` 同时给咕咕和茉莉用），
         * 调用方传进来的是 `csp_AppGet#茉莉` —— 后缀只是**站点标识**，
         * 用于让 `siteOf` 找到对应的 ext，不是类名的一部分。
         *
         * 不剥掉的话 `Class.forName("com.github.catvod.spider.AppGet#茉莉")` 直接失败。
         */
        val pure = api.substringBefore('#')
        val simple = pure.removePrefix("csp_")
        if (simple.isBlank()) return null
        /*
         * ===== 实例缓存 key 必须带 ext（2026-11-29 修）=====
         *
         * 原来 instances 只按类名缓存：`instances["AppGet"]`。
         * 而站点对象里会缓存 cookie、解析结果、配置等**成员变量**，
         * 咕咕和茉莉虽然用同一个类，但完全是两个站 —— 共用实例 =
         * 茉莉拿到咕咕的 cookie 和已解析状态，搜索/详情必然串。
         *
         * 现在 key 用 `类名|ext的哈希`：ext 相同才是同一个站（同一份配置重复导入），
         * ext 不同就当两个独立实例。
         */
        val instKey = simple + "|" + ext.hashCode()
        /*
         * **先让 [ensure] 检查一次 jar 有没有换新**（2026-11-29）。
         *
         * 原来是直接 `instances[instKey]?.let { return it }` —— 实例一旦建过就直接返回，
         * 根本走不到下面的 `ensure`，于是「配置 jar 换新了要重建加载器 / 清实例」
         * 那套逻辑永远不会触发。用户必须卸载重装才能看到上游新加的分类。
         *
         * ensure 内部有 3 秒节流，不会每次都扫目录。
         */
        ensure(context)
        instances[instKey]?.let { return it }
        val lock = locks.computeIfAbsent(instKey) { Any() }
        synchronized(lock) {
            instances[instKey]?.let { return it }
            /*
             * 用**这个站自己那份 jar** 建类（蜂蜜的 `qp1.l(api, key, loader)` 也是这么做的）：
             * 站点级 jar 优先，其次配置顶层 jar，最后内置 666 jar 兜底。
             */
            val primary = ensure(context) ?: return null
            val fqn = "com.github.catvod.spider.$simple"
            /*
             * 先问主加载器 —— 绝大多数站都在配置 jar 里，走这条（2.9.13 验证过的那条）。
             * 只有**主加载器里真没这个类**时（独立 jar 站点），才单独为它这份 jar 建加载器。
             * 这样既不会让站点 jar 的旧类污染主加载器，又能补上只在站点 jar 里的站。
             */
            val cls = try {
                Class.forName(fqn, true, primary)
            } catch (e: ClassNotFoundException) {
                var jar = runCatching { SpiderSites.jarFor(context, api) }.getOrNull()  // jarFor 内部已按 siteOf 解析
                /*
                 * 懒加载：刷新时站点 jar 改成后台下了，可能还没下完就已经点了这个站。
                 * 这里现场补一次（有 12 秒调用超时，不会卡太久）。
                 */
                if (jar == null) {
                    val site = runCatching {
                        SpiderSites.siteOf(context, api)
                    }.getOrNull()
                    if (site != null && site.jarUrl.isNotBlank()) {
                        DebugLog.log(TAG, "第一次用到 $simple，现场下载它的 jar")
                        jar = runCatching {
                            SpiderJars.ensure(context, site.jarUrl, site.jarMd5, kind = "s")
                        }.getOrNull()
                    }
                }
                val fallback = if (jar != null) loaderFor(context, jar) else null
                if (fallback == null || fallback === primary) {
                    DebugLog.log(TAG, "类缺失且无兜底 jar：$simple")
                    throw e
                }
                DebugLog.log(TAG, "主加载器没有 $simple，回退到 ${jar?.name}")
                Class.forName(fqn, true, fallback)
            }
            val obj = cls.getDeclaredConstructor().newInstance()
            /*
             * ===== init 的签名要跟着基类版本走（2026-12-01）=====
             *
             * 两个世代的 `Spider` 基类，init 签名不一样：
             * - catvod.dex 那版：`init(Context, String)`
             * - 配置 jar（allspider）那版：`init(String)`，个别站还重载 `init(Context)`
             *
             * 现在加载器把配置 jar 排在前面（修字段偏移错位那件事，见 [ensure]），
             * 基类换成了 `init(String)` 那版 —— 还只试 `init(Context, String)` 的话，
             * 每个站都会 `NoSuchMethodException`，ext 传不进去，搜索自然全空。
             *
             * 所以三个签名依次试，**哪个存在用哪个**。传 applicationContext 而不是
             * Activity：不少站会把 context 存下来当全局用，Activity 销毁后就是失效引用。
             */
            val app = context.applicationContext
            val initTries: List<Pair<Array<Class<*>>, Array<Any?>>> = listOf(
                arrayOf<Class<*>>(Context::class.java, String::class.java) to arrayOf<Any?>(app, ext),
                arrayOf<Class<*>>(String::class.java) to arrayOf<Any?>(ext),
                arrayOf<Class<*>>(Context::class.java) to arrayOf<Any?>(app)
            )
            var initDone = false
            var initErr: String? = null
            for ((types, args) in initTries) {
                val m = runCatching { cls.getMethod("init", *types) }.getOrNull() ?: continue
                val r = runCatching { m.invoke(obj, *args) }
                if (r.isSuccess) {
                    initDone = true
                    initErr = null
                    break
                }
                initErr = describe(r.exceptionOrNull() ?: RuntimeException())
            }
            if (!initDone) {
                DebugLog.log(
                    TAG,
                    if (initErr != null) "$simple.init 失败：$initErr"
                    else "$simple 没有可用的 init 签名（不影响建站，可能缺少 ext）"
                )
            }
            /*
             * 注入基类字段 —— 这一步是照蜂蜜 `qp1.l` 补的：
             *   spider.siteKey = key
             *   spider.net     = new Net(cookies, key)
             *   spider.local   = new Local(key)
             *
             * 我们的基类来自 catvod.dex，这三个字段存在但从来没人赋值。
             * 有的站 playerContent 里要用 `net`（带 cookie 的请求）或 `local`（站点缓存目录），
             * 为空时轻则异常、重则一直等 —— 实测「片帝4K / 新咕噜4K / 瓜子」都是 30 秒不返回。
             *
             * 只在字段当前为 null 时注入：已经在构造里初始化好的站不受影响。
             */
            // 2.9.18 就是带着这步跑的，保持原样
            runCatching { injectSpiderFields(obj, simple, cls.classLoader ?: primary) }

            /*
             * 给站点自建的 OkHttpClient 打补丁（IPv4 优先 + 4 秒连接超时）。
             *
             * 必须放在 `init()` 之后：`XbJz.init()` 里现场 `new OkHttpClient.Builder()`
             * 并把 client 存进字段（反编译实证），构造完才有东西可补。
             *
             * 2026-12-01 排查「搜索崩」时关过一轮：关掉照样崩，
             * 说明不是它。已恢复 —— 真正的原因是 `csp_Apple4K`，见 `SpiderSites.CRASH_SITES`。
             */
            runCatching { patchHttpClients(obj, simple) }

            instances[instKey] = obj
            return obj
        }
    }

    /**
     * 自检：加载运行时 → 建一个不依赖 merge 的站 → 拉首页。
     * 返回人类可读的多行结果，直接打到调试页上。
     */
    suspend fun selfTest(context: Context, api: String = "csp_Douban"): String = kotlinx.coroutines.withContext(
        kotlinx.coroutines.Dispatchers.IO
    ) {
        val sb = StringBuilder()
        val t0 = System.currentTimeMillis()
        val cl = loaderFor(context, bundledJar(context))
        if (cl == null) {
            return@withContext "✗ 运行时加载失败\n$initError"
        }
        sb.append("✓ 运行时加载成功（${System.currentTimeMillis() - t0}ms）\n")
        sb.append("  Init 已调用：${if (initDone) "是" else "否"}")
        if (!initDone) initCallError?.let { sb.append("（").append(it).append("）") }
        sb.append('\n')

        // 关键类逐个探测。这一行能把「dex 没被加载」和「类真的缺失」分开：
        // 前者说明 DexClassLoader 没吃到这个文件（裸 dex？只读？），后者才是 jar 里真没有。
        val keyClasses = linkedMapOf(
            "crawler.Spider" to "com.github.catvod.crawler.Spider",
            // SpiderDebug 是上一版崩溃的现场：它内部调宿主的 Loz1;（日志门面），
            // 只放 catvod 子集时这里必炸，而且是在 Activity.onResume 主线程上炸
            "crawler.SpiderDebug" to "com.github.catvod.crawler.SpiderDebug",
            "spider.Init" to "com.github.catvod.spider.Init",
            "net.OkHttp" to "com.github.catvod.net.OkHttp",
            "Douban" to "com.github.catvod.spider.Douban",
            "merge.b.Xd" to "com.github.catvod.spider.merge.b.Xd",
            "别名merge/b/Xd" to "com.github.catvod.spider.merge.merge.b.Xd"
        )
        val notFound = mutableListOf<String>()
        sb.append("  关键类：")
        for ((label, cn) in keyClasses) {
            val r = runCatching { Class.forName(cn, false, cl) }
            if (r.isSuccess) {
                sb.append("$label✓ ")
            } else {
                sb.append("$label✗ ")
                notFound += "$label ← ${describe(r.exceptionOrNull()!!)}"
            }
        }
        sb.append('\n')
        notFound.forEach { sb.append("    ").append(it).append('\n') }

        // ① 类加载 + 构造（不联网）—— 这一步才是「引擎能不能用」的判据。
        //    抽样覆盖四种依赖层级：纯净站 / 普通采集站 / 网盘站 / 依赖别名补丁的站。
        val probes = listOf("Douban", "AppYs", "PanQuark", "Wogg")
        var ok = 0
        val failed = mutableListOf<String>()
        for (name in probes) {
            val r = runCatching {
                Class.forName("com.github.catvod.spider.$name", true, cl)
                    .getDeclaredConstructor().newInstance()
            }
            if (r.isSuccess) ok++ else {
                failed += "$name ← ${describe(r.exceptionOrNull()!!)}"
            }
        }
        sb.append("  抽样建站：$ok/${probes.size}")
        if (failed.isEmpty()) sb.append('\n')
        else failed.forEach { sb.append("\n    ").append(it) }
        if (failed.isNotEmpty()) sb.append('\n')

        // ② 真拉一次首页（要联网）。失败必须区分「网络问题」和「引擎问题」——
        //    以前只打 e.message，而反射调用抛的 InvocationTargetException message 恒为 null，
        //    用户看到的就是一串 null，既不知道是机顶盒没网还是引擎坏了。
        val obj = try {
            newSite(context, api, "")
        } catch (e: Throwable) {
            sb.append("✗ 建站失败 ${describe(e)}\n")
            return@withContext sb.toString()
        }
        if (obj == null) {
            sb.append("✗ 建站返回 null\n")
            return@withContext sb.toString()
        }
        sb.append("✓ 建站成功：${api.removePrefix("csp_")}\n")

        val home = try {
            val r = obj.javaClass.getMethod("homeContent", Boolean::class.javaPrimitiveType)
                .invoke(obj, false) as? String
            if (r.isNullOrBlank()) "（空）" else "返回 ${r.length} 字节：${r.take(120)}"
        } catch (e: Throwable) {
            when (val root = rootCause(e)) {
                is java.net.UnknownHostException -> "✗ 域名解析失败（${root.message}）— 是网络，不是引擎"
                is java.net.SocketTimeoutException -> "✗ 连接超时 — 是网络，不是引擎"
                is java.io.IOException -> "✗ IO 异常 ${describe(e)} — 多半是网络"
                else -> "✗ ${describe(e)}"
            }
        }
        sb.append("homeContent → $home\n")
        sb.append("总耗时 ${System.currentTimeMillis() - t0}ms")
        sb.toString()
    }

    /** 剥掉反射包装，拿到真正抛出来的那个异常 */
    private fun rootCause(e: Throwable): Throwable {
        var t = e
        var guard = 0
        while (t.cause != null && t.cause !== t && guard++ < 8) t = t.cause!!
        return t
    }

    /**
     * 把异常链展开成可读文本。
     *
     * 反射调用（`Method.invoke`）抛的永远是 `InvocationTargetException`，它的
     * `message` 恒为 **null** —— 只打 `e.message` 等于什么都没打，这就是上一版
     * 自检日志里全是 `null` 的原因。这里沿 cause 链往下走，并且带上第一帧
     * `com.github.catvod.**` 的位置，一眼能看出是哪个类的哪个方法炸的。
     */
    private fun describe(e: Throwable): String {
        val sb = StringBuilder()
        var t: Throwable? = e
        var depth = 0
        while (t != null && depth < 4) {
            if (depth > 0) sb.append(" ← ")
            sb.append(t.javaClass.simpleName)
            val msg = t.message
            if (!msg.isNullOrBlank()) sb.append(": ").append(msg.take(160))
            if (depth == 0) {
                t.stackTrace.firstOrNull { it.className.startsWith("com.github.catvod") }?.let {
                    sb.append(" @")
                        .append(it.className.substringAfterLast('.'))
                        .append('.').append(it.methodName)
                        .append(':').append(it.lineNumber)
                }
            }
            t = t.cause
            depth++
        }
        return sb.toString()
    }

    /**
     * 把 assets 里的文件铺到私有目录；版本变了就重铺，避免换了 jar 还在跑老的。
     *
     * **必须走「临时文件 + 删旧 + 改名」，不能直接覆盖写。** 上次就是踩在这里：
     * 上一版把文件 `setReadOnly()` 成 0444（Android 14 要求，见下面的注释），
     * 新版版本戳变了要重铺，`dst.outputStream()` 去 open 一个 0444 文件——
     * 自己对自己没写权限，内核直接 EACCES：
     * ```
     * FileNotFoundException: .../spider/catvod.dex: open failed: EACCES (Permission denied)
     * ```
     * 症状是「每个新版本第一次启动，引擎必报加载失败」。
     * 而 `delete` / `rename` 只要求**父目录**可写，不受文件自身 0444 的影响，所以先写
     * 旁边的 `.new` 再替换。
     */
    private fun copyAsset(context: Context, asset: String, dst: File): File {
        val ver = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull().orEmpty()
        val prefs = context.getSharedPreferences("libretv_sources", Context.MODE_PRIVATE)
        val stamp = "$ver:${asset.length}:${asset.hashCode()}"
        val ok = dst.isFile && dst.length() > 0 && prefs.getString(KEY_VERSION + asset, "") == stamp
        if (!ok) {
            try {
                val tmp = File(dst.parentFile, "${dst.name}.new")
                tmp.delete()
                context.assets.open(asset).use { input ->
                    tmp.outputStream().use { input.copyTo(it) }
                }
                if (dst.exists()) dst.delete()
                if (!tmp.renameTo(dst)) {
                    // rename 极少失败（跨挂载点才会）；退回一次性拷贝，此时旧文件已删掉
                    tmp.copyTo(dst, overwrite = true)
                    tmp.delete()
                }
                prefs.edit().putString(KEY_VERSION + asset, stamp).apply()
            } catch (e: Throwable) {
                // 单独打一行，能和「DexClassLoader 建不起来」区分开
                DebugLog.log(TAG, "铺资源失败（$asset）：${describe(e)}")
                throw e
            }
        }
        // Android 14 起禁止 DexClassLoader 加载"可写"的 dex/jar，
        // 不置只读会在开机后第一次进调试页直接抛 SecurityException
        runCatching { dst.setReadOnly() }
        return dst
    }
}
