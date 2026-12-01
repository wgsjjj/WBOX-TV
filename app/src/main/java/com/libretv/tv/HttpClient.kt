package com.libretv.tv.data

import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** 网络请求封装 */
object HttpClient {
    /** 不少源站只认浏览器 UA，默认的 okhttp/x 会被 403 */
    const val UA = "Mozilla/5.0 (Linux; Android 9) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0 Safari/537.36"

    val client: OkHttpClient = OkHttpClient.Builder()
        // 连不上就别拖 10 秒：电视上点一下要等这么久，体感就是「软件卡死」。
        // 6 秒还没建立连接基本可以判定这个源这次不可用，详情页另有 6 秒总超时兜底。
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        /*
         * 默认带浏览器 UA。
         *
         * 以前只有 getWithUa 才设 UA，其它请求发出去是 "okhttp/x.x.x"，
         * 不少源站看到这个直接 403（无尽资源、樱花资源就是这样），
         * 表现成「源挂了」，其实是客户端自报家门太诚实。
         * 调用方显式设了 UA 的（豆瓣）不覆盖。
         */
        .addInterceptor { chain ->
            val req = chain.request()
            val builder = req.newBuilder()
            if (req.header("User-Agent") == null) builder.header("User-Agent", UA)
            chain.proceed(builder.build())
        }
        /*
         * TVBox 的海报地址会把「要什么请求头」塞在 URL 后缀里
         * （`…jpg@Referer=xxx@User-Agent=yyy`），[SpiderPic] 拆完地址后按 host 记住这些头，
         * 在这里补上。不补的话这类图全部 403，界面上一块底色 ——
         * 看起来像「这个源没海报」，其实是请求头没带。
         */
        .addInterceptor { chain ->
            val req = chain.request()
            val extra = com.libretv.tv.data.SpiderPic.headersFor(req.url.host)
            if (extra.isEmpty()) {
                chain.proceed(req)
            } else {
                val b = req.newBuilder()
                extra.forEach { (k, v) -> if (req.header(k) == null) b.header(k, v) }
                chain.proceed(b.build())
            }
        }
        .build()

    fun get(url: String): String? = fetch(url, null)

    /** 带自定义 User-Agent 的请求(部分站点如豆瓣需要) */
    fun getWithUa(url: String, ua: String): String? = fetch(url, ua)

    /**
     * 带「总耗时」上限的请求。
     *
     * 全局 client 只限了连接和读，源站慢慢吐字节时照样能拖满 15 秒；
     * 搜索首屏、热搜这类「慢一点就别要了」的场景需要的是硬截止 ——
     * callTimeout 到点直接掐断这条 call，不会干等。
     */
    fun getWithCallTimeout(url: String, seconds: Long, ua: String? = null): String? {
        val started = System.nanoTime()
        val budgetNanos = TimeUnit.SECONDS.toNanos(seconds)
        val host = TlsCompat.hostOf(url)
        val alreadyRelaxed = TlsCompat.isRelaxed(host)
        val base = if (alreadyRelaxed) TlsCompat.relaxedClient else client
        val fast = base.newBuilder().callTimeout(seconds, TimeUnit.SECONDS).build()
        val (body, err) = attempt(url, ua, fast)
        if (err == null) return body

        if (!alreadyRelaxed && host != null && TlsCompat.isCertError(err)) {
            TlsCompat.markBroken(host)
            val remainingNanos = budgetNanos - (System.nanoTime() - started)
            if (remainingNanos <= 0) return null
            val relaxed = TlsCompat.relaxedClient.newBuilder()
                .callTimeout(remainingNanos, TimeUnit.NANOSECONDS).build()
            val retry = attempt(url, ua, relaxed)
            if (retry.second == null) return retry.first
        }
        return null
    }

    /**
     * 发请求，遇到「证书过期」自动降级重试一次。
     *
     * 只在证书类错误时降级，并且只对这一个域名放宽（见 [TlsCompat]）。
     * 别的失败（连不上、404、超时）原样返回 null，不拿它当借口去跳过校验。
     */
    private fun fetch(url: String, ua: String?): String? {
        val host = TlsCompat.hostOf(url)
        val alreadyRelaxed = TlsCompat.isRelaxed(host)

        val first = attempt(url, ua, if (alreadyRelaxed) TlsCompat.relaxedClient else client)
        if (first.second == null) return first.first

        if (!alreadyRelaxed && host != null && TlsCompat.isCertError(first.second)) {
            TlsCompat.markBroken(host)
            val retry = attempt(url, ua, TlsCompat.relaxedClient)
            if (retry.second == null) return retry.first
            DebugLog.netFail(url, retry.second as Exception, 0L)
        }
        return null
    }

    /** 返回 (响应体, 抛出的异常)，两者只有一个非空 */
    private fun attempt(url: String, ua: String?, c: OkHttpClient): Pair<String?, Throwable?> {
        val t0 = System.currentTimeMillis()
        return try {
            val b = Request.Builder().url(url)
            if (ua != null) b.header("User-Agent", ua)
            c.newCall(b.build()).execute().use { resp ->
                DebugLog.net(url, resp.code, System.currentTimeMillis() - t0)
                if (resp.isSuccessful) resp.body?.string() to null else null to null
            }
        } catch (e: Exception) {
            DebugLog.netFail(url, e, System.currentTimeMillis() - t0)
            null to e
        }
    }
}
