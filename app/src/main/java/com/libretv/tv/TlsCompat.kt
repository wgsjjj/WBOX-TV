package com.libretv.tv.data

import okhttp3.OkHttpClient
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * 证书过期源的兼容层。
 *
 * 有些资源站服务是好的，只是 HTTPS 证书忘了续（巨量资源、暴风资源都是这样）。
 * 浏览器遇到过期证书会让用户点「继续前往」，点完就放行；App 的 OkHttp 没有这个交互，
 * 握手阶段直接抛异常，连接根本建不起来 —— 用户看到的就是「网页能看，App 用不了」。
 *
 * 这里不做全局放宽：只有**确实因为证书错误连不上的那个域名**才进白名单，
 * 之后对该域名的请求才走宽松校验。其他源仍严格验证，中间人该拦还是拦。
 * 白名单只活在进程里，重启 App 就清空，不会一直放着一个口子。
 */
object TlsCompat {

    /** 已经确认证书有问题的域名（小写、不带端口） */
    private val relaxedHosts: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun markBroken(host: String?) {
        val h = norm(host) ?: return
        if (relaxedHosts.add(h)) {
            DebugLog.log("证书异常，已对该域名放宽校验：$h")
        }
    }

    fun isRelaxed(host: String?): Boolean {
        val h = norm(host) ?: return false
        return relaxedHosts.contains(h)
    }

    /** 从 URL 里取域名；解析不出来返回 null */
    fun hostOf(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return runCatching { java.net.URI(url).host }.getOrNull()?.let { norm(it) }
    }

    private fun norm(host: String?): String? {
        val h = host?.trim()?.lowercase() ?: return null
        if (h.isEmpty()) return null
        // URI.host 不带端口，这里兜一下手动传进来的 "host:443"
        return h.substringBefore(":")
    }

    /** 只在这条链路上放行：证书链照收，主机名照收 */
    private val trustAll = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private val relaxedContext: SSLContext by lazy {
        SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<X509TrustManager>(trustAll), SecureRandom())
        }
    }

    private val anyHost: HostnameVerifier = HostnameVerifier { _, _ -> true }

    /** 把这些属性套到任意 builder 上，供播放器那边复用 */
    fun relax(builder: OkHttpClient.Builder): OkHttpClient.Builder =
        builder
            .sslSocketFactory(relaxedContext.socketFactory, trustAll)
            .hostnameVerifier(anyHost)

    /**
     * 起播前先探一下这家站的证书还在不在。
     *
     * 只对点播做（直播的地址对探测很敏感，见 beginPlay 里的说明），而且只探一次：
     * 探测结果只是「要不要放宽」，不影响播放本身 —— HEAD 被 405 拒绝说明证书是好的，
     * 只有握手阶段抛出来才算证书问题。
     */
    suspend fun probeAndMark(url: String?) {
        val u = url?.takeIf { it.startsWith("https", ignoreCase = true) } ?: return
        val host = hostOf(u) ?: return
        if (isRelaxed(host)) return
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val req = okhttp3.Request.Builder().url(u).head().build()
                HttpClient.client.newCall(req).execute().close()
            } catch (e: Exception) {
                if (isCertError(e)) markBroken(host)
            }
        }
    }

    /** 普通数据请求用的宽松客户端 */
    val relaxedClient: OkHttpClient by lazy {
        relax(
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
        ).build()
    }

    /**
     * 这个异常是不是「证书问题」。
     *
     * 只有这一类才值得降级重试：连不上、404、超时都跟证书无关，
     * 拿它们去放宽校验只会把真正的问题藏起来。
     */
    fun isCertError(t: Throwable?): Boolean {
        var e: Throwable? = t
        var depth = 0
        while (e != null && depth < 8) {
            when {
                e is javax.net.ssl.SSLHandshakeException -> return true
                e is javax.net.ssl.SSLPeerUnverifiedException -> return true
                e is java.security.cert.CertificateException -> return true
                e.javaClass.name.contains("CertPathValidatorException") -> return true
                e.message?.contains("CERTIFICATE_VERIFY_FAILED") == true -> return true
                e.message?.contains("certificate") == true &&
                        e.message?.contains("expired") == true -> return true
            }
            e = e.cause
            depth++
        }
        return false
    }
}
