package com.libretv.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * 单个采集源的连通性探测结果。
 *
 * @param ok        请求是否正常返回(未超时、未报错)
 * @param latencyMs 本次请求耗时(毫秒)，失败为 -1
 * @param vodId     该源里匹配到的影片 id，空表示该源没有这部片
 */
data class ProbeResult(
    val name: String,
    val ok: Boolean,
    val latencyMs: Long,
    val vodId: String = "",
    val vodName: String = "",
    val message: String = "",
    /**
     * 测速时顺带解析出来的播放地址。
     * 采集站的搜索结果本来就带 vod_play_url，带回来后详情页自动切到最快源
     * 可以直接用它，不必再发一次详情请求（切源因此几乎零等待）。
     */
    val playUrls: Map<String, String> = emptyMap()
) {
    val hasMovie: Boolean get() = vodId.isNotEmpty()
}

/**
 * 片源连通性探测：进入详情页时并发测每个采集站的响应速度，
 * 用于在片源按钮上显示绿点(低延迟)/红点(超时或无资源)。
 */
object SourceProbe {

    /**
     * 独立短超时客户端：探测必须在两秒内出结果，不能拖慢详情页。
     *
     * 这里是**真正**的封顶：probe() 里的 withTimeoutOrNull 只能打断挂起点，
     * 而 OkHttp 的 execute() 是阻塞调用，超时到了也不会被掐断 —— 以前 callTimeout
     * 是 6 秒，一个不响应的源就能把整轮排序拖 6 秒，用户看到的就是「测速卡住」。
     */
    private val probeClient: OkHttpClient = HttpClient.client.newBuilder()
        .connectTimeout(1500, TimeUnit.MILLISECONDS)
        .readTimeout(2000, TimeUnit.MILLISECONDS)
        .callTimeout(2000, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build()

    /**
     * 探测单个源。
     *
     * 这里有三个坑，都是 2026-11-07 实测出来的：
     *
     * 1. 以前只用 `ac=videolist&wd=`。不少新站只认 `ac=detail`，
     *    老接口直接回纯文本「暂不支持搜索」，被当成"无资源"。
     * 2. 有的站干脆关了关键词搜索（鸭鸭、天涯、快车），无论用哪个 ac 都搜不了。
     *    但它们的列表接口是好的 —— 以前一律判红点，用户以为源挂了。
     * 3. 请求没带浏览器 UA，部分站直接 403（无尽、樱花），也显示成无资源。
     *    UA 已经在 HttpClient 里统一补上了。
     *
     * 所以现在的判定分两层：先按片名搜（detail 优先，videolist 兜底）；
     * 搜不到时再拉一次列表，只要列表有数据就认为「源可用，只是没这部片」，
     * 而不是判它死了。
     */
    suspend fun probe(
        source: VodSource,
        keyword: String,
        // 详情页全并发时传 2 秒：uku 这类站十几秒都回不来，等它没有意义
        timeoutMs: Long = 7_000
    ): ProbeResult =
        withContext(Dispatchers.IO) {
            // 一个源最多发三个请求，必须整体限时，否则几个慢源叠起来能把详情页拖死。
            // deadline 用来在两次请求之间主动放弃：光靠 withTimeoutOrNull 掐不断阻塞的 execute()。
            val deadline = System.currentTimeMillis() + timeoutMs
            withTimeoutOrNull(timeoutMs) { probeOnce(source, keyword, deadline) }
                ?: ProbeResult(source.name, false, -1, message = "超时")
        }

    private suspend fun probeOnce(source: VodSource, keyword: String, deadline: Long): ProbeResult {
        if (keyword.isBlank()) return ProbeResult(source.name, false, -1, message = "无片名")
        val kw = try {
            URLEncoder.encode(keyword, "UTF-8")
        } catch (e: Exception) {
            return ProbeResult(source.name, false, -1, message = "参数错误")
        }
        val start = System.currentTimeMillis()
        var lastMsg = ""

        fun get(url: String): String? {
            return try {
                probeClient.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        lastMsg = "HTTP ${resp.code}"
                        null
                    } else {
                        resp.body?.string().orEmpty()
                    }
                }
            } catch (e: SocketTimeoutException) {
                lastMsg = "超时"
                null
            } catch (e: Exception) {
                lastMsg = (e.message ?: "连接失败").take(20)
                null
            }
        }

        // 1) 按片名搜：detail 是主流新接口，videolist 兜老站
        for (u in listOf(
            "${source.apiUrl}?ac=detail&wd=$kw&pg=1",
            "${source.apiUrl}?ac=videolist&wd=$kw&pg=1"
        )) {
            // 预算用光就别再发下一个请求：慢源不能拖住整轮排序
            if (System.currentTimeMillis() >= deadline) {
                return ProbeResult(source.name, false, -1, message = "超时")
            }
            val body = get(u) ?: continue
            if (body.isBlank()) continue
            if (!body.contains("\"list\"")) {
                // 「暂不支持搜索」这类纯文本
                lastMsg = body.trim().take(12)
                continue
            }
            val pick = pickMatch(body, keyword, source.apiUrl)
            if (pick.id.isNotEmpty()) {
                return ProbeResult(
                    source.name, true, System.currentTimeMillis() - start,
                    pick.id, pick.name, playUrls = pick.playUrls
                )
            }
            lastMsg = "没有这部片"
        }

        // 2) 搜不到：拉一次列表，能拉到就说明源是活的，只是没这部片 / 不支持搜索
        if (System.currentTimeMillis() >= deadline) {
            return ProbeResult(source.name, false, -1, message = lastMsg.ifBlank { "超时" })
        }
        val listBody = get("${source.apiUrl}?ac=detail&pg=1")
        if (!listBody.isNullOrBlank()) {
            val count = runCatching {
                JSONObject(listBody).optJSONArray("list")?.length() ?: 0
            }.getOrDefault(0)
            if (count > 0) {
                val why = if (lastMsg.contains("搜索")) "不支持搜索" else "没有这部片"
                return ProbeResult(
                    source.name, true, System.currentTimeMillis() - start,
                    "", "", message = why
                )
            }
        }

        return ProbeResult(source.name, false, -1, message = lastMsg.ifBlank { "连接失败" })
    }

    /** 推荐页选源专用的短超时客户端：3 秒拿不到就当它慢 */
    private val quickClient: OkHttpClient = HttpClient.client.newBuilder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .callTimeout(3, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    /**
     * 探测点播源首屏列表的响应耗时，用于推荐页自动挑「最快的源」。
     *
     * @return 毫秒；返回 -1 表示失败或没有数据(这类源不参与比快)
     */
    suspend fun probeVodSource(apiUrl: String): Long = withContext(Dispatchers.IO) {
        if (apiUrl.isBlank()) return@withContext -1L
        val url = "$apiUrl?ac=detail&pg=1"
        val start = System.currentTimeMillis()
        try {
            val body = quickClient.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext -1L
                resp.body?.string().orEmpty()
            }
            val ms = System.currentTimeMillis() - start
            val count = try {
                JSONObject(body).optJSONArray("list")?.length() ?: 0
            } catch (e: Exception) {
                0
            }
            if (count > 0) ms else -1L
        } catch (e: Exception) {
            -1L
        }
    }

    /** 从返回 JSON 里挑出的匹配条目（含播放地址） */
    private data class MatchPick(
        val id: String,
        val name: String,
        val playUrls: Map<String, String> = emptyMap()
    )

    /** 从返回 JSON 里挑出与片名最接近的一条(优先精确同名)，顺手把播放地址解析出来 */
    private fun pickMatch(json: String, keyword: String, apiUrl: String): MatchPick {
        if (json.isBlank()) return MatchPick("", "")
        return try {
            val list = JSONObject(json).optJSONArray("list") ?: return MatchPick("", "")
            var exact: JSONObject? = null
            var fallback: JSONObject? = null
            for (i in 0 until list.length()) {
                val obj = list.optJSONObject(i) ?: continue
                val id = obj.optString("vod_id")
                val name = obj.optString("vod_name")
                if (id.isEmpty()) continue
                if (name == keyword) {
                    exact = obj
                    break
                }
                if (fallback == null) fallback = obj
            }
            val target = exact ?: fallback ?: return MatchPick("", "")
            // 只解析选中的这一条，别把 20 条的长播放列表全拆一遍
            val plays = VodApi.parsePlayUrlsFor(
                apiUrl, target.optString("vod_play_url"), target.optString("vod_play_from")
            )
            MatchPick(target.optString("vod_id"), target.optString("vod_name"), plays)
        } catch (e: Exception) {
            MatchPick("", "")
        }
    }
}
