package com.libretv.tv.data

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import java.util.concurrent.atomic.AtomicLong

/**
 * 直播测速结果的**长期缓存**。
 *
 * 之前测速结果只活在 `LiveTab` 的 `remember` 里，页面一被播放页顶掉（回放、退出播放）
 * 就整个重建，回来全变「未测速」——用户测了一遍等于白测。所以挪到这里：
 *
 *  - [results] 是 Compose 状态表，跨页面、跨分组都还在，列表直接读它就能立刻显示；
 *  - 顺便落到 SharedPreferences，杀进程重启后也能看到上次的结果（超过 [TTL_MS] 的算过期）；
 *  - 每次进直播页 / 换源都会重新测一轮覆盖它，所以显示的是「最近一次观测」，
 *    不会三天前的绿点一直骗人（过期条目也不再展示）。
 *
 * 注意：**这里存的是上一次的观测值，不是实时值**。
 */
object LiveSpeedStore {

    private const val PREF = "live_speed_cache"
    private const val KEY = "entries"

    /** 超过 12 小时的结果不再展示（也不参与「这个源测过没有」的判断） */
    private const val TTL_MS = 12 * 60 * 60 * 1000L

    /** url -> 测速结果，界面直接观察这个表 */
    val results = mutableStateMapOf<String, LiveSpeed>()

    /** 每个 url 的观测时间，用来判过期 */
    private val stamps = HashMap<String, Long>()

    private val lastSave = AtomicLong(0L)
    @Volatile
    private var loaded = false

    /** 进程内只需要从磁盘读一次 */
    fun loadOnce(context: Context) {
        if (loaded) return
        loaded = true
        val raw = runCatching {
            context.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .getString(KEY, "").orEmpty()
        }.getOrDefault("")
        if (raw.isBlank()) return
        val now = System.currentTimeMillis()
        for (line in raw.lineSequence()) {
            if (line.isBlank()) continue
            val p = line.split('|', limit = 6)
            if (p.size < 5) continue
            val ts = p[4].toLongOrNull() ?: continue
            if (now - ts > TTL_MS) continue
            val url = p[0]
            if (url.isBlank()) continue
            val speed = LiveSpeed(
                url = url,
                ok = p[1] == "1",
                latencyMs = p[2].toLongOrNull() ?: -1L,
                kbps = p[3].toIntOrNull() ?: 0,
                message = p.getOrElse(5) { "" }
            )
            results[url] = speed
            stamps[url] = ts
        }
    }

    /**
     * 记一条结果（内存 + 落盘）。
     *
     * [keepPlayable] 为 true 时，不会把「真的播过」这个结论降级成失败：
     * 自动测速路过一个正在播的台，偶尔会敲不开（面板在给播放让路），
     * 这时候如果照实写个红点，用户刚看完的台就变红了，纯属自己打自己脸。
     */
    fun put(
        context: Context,
        speed: LiveSpeed,
        ts: Long = System.currentTimeMillis(),
        keepPlayable: Boolean = true
    ) {
        if (keepPlayable && !speed.ok) {
            val cur = results[speed.url]
            val knownGood = cur != null && cur.ok && cur.message == "可播放"
            val recent = (stamps[speed.url] ?: 0L).let { System.currentTimeMillis() - it < 30 * 60 * 1000L }
            if (knownGood && recent) {
                // 只把时间戳往后推一点，别让它被当成「很久没测过」反复重测
                stamps[speed.url] = ts
                persist(context)
                return
            }
        }
        results[speed.url] = speed
        stamps[speed.url] = ts
        persist(context)
    }

    /**
     * 这条结果是不是 [maxAgeMs] 之内的观测。
     *
     * 自动测速（只测屏幕上能看到的频道）靠它跳过刚测过的，滚动来回划不会反复去敲服务器。
     */
    fun isFresh(url: String, maxAgeMs: Long): Boolean {
        val ts = stamps[url] ?: return false
        return System.currentTimeMillis() - ts <= maxAgeMs
    }

    /**
     * 某一路**真的播出来了**，用它覆盖掉测速给的坏结论。
     *
     * 用户实测过「一整列红点，点进去却能播」——测速只是在旁边敲了一下门，敲不开不等于门后没人。
     * 播放器能出画面才是唯一可信的证据，所以一旦真的出画面，就把红点改成「可播放」（蓝点）。
     *
     * 已有的绿点（真的量到延迟）不覆盖：那是有量化信息的结论，比一句「可播放」有用。
     */
    fun markPlayable(context: Context, url: String) {
        if (url.isBlank()) return
        val cur = results[url]
        if (cur != null && cur.ok && cur.latencyMs > 0) return
        if (cur != null && cur.ok && cur.message == "可播放") return
        results[url] = LiveSpeed(url, true, 0, 0, "可播放")
        stamps[url] = System.currentTimeMillis()
        persist(context)
    }

    /**
     * 全量落盘（apply 是异步的，不用等返回）。
     *
     * 默认 3 秒内只写一次，避免串行测速时每测一个台就刷一遍盘；
     * 一轮跑完要 [force] 一次，否则最后几个台可能被这次限流挡掉。
     */
    fun persist(context: Context, force: Boolean = false) {
        val now = System.currentTimeMillis()
        val prev = lastSave.get()
        if (!force) {
            if (prev != 0L && now - prev < 3_000L) return
        }
        if (!lastSave.compareAndSet(prev, now)) return
        val sb = StringBuilder()
        for ((url, s) in results) {
            val ts = stamps[url] ?: now
            if (now - ts > TTL_MS) continue
            // 消息里的竖线会破坏格式，去掉；URL 本身不会含竖线
            val msg = s.message.replace('|', '/')
            sb.append(url).append('|')
                .append(if (s.ok) 1 else 0).append('|')
                .append(s.latencyMs).append('|')
                .append(s.kbps).append('|')
                .append(ts).append('|')
                .append(msg).append('\n')
        }
        runCatching {
            context.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .edit().putString(KEY, sb.toString()).apply()
        }
    }
}
