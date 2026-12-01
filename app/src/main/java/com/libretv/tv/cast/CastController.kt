package com.libretv.tv.cast

import android.content.Context
import com.libretv.tv.data.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * 投屏状态机。手机是控制点：找设备 → 下发地址 → 轮询进度 → 发暂停/拖动/音量。
 *
 * 两种投流模式：
 * - 直连：源站不需要鉴权头时，把地址直接给电视，手机不参与流量（省电、不卡）
 * - 中转：源站要 Referer/UA 时，让电视拉手机，手机补头转发（[MediaRelay]）
 */
class CastController(context: Context) {

    /** 只用 Application context：投屏可能活到 Activity 之后，别把界面泄漏住 */
    private val appContext = context.applicationContext ?: context

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val discovery = SsdpDiscovery(appContext)
    private val soap = SoapClient()
    private val relay = MediaRelay.shared(appContext)

    private val _state = MutableStateFlow<CastState>(CastState.Idle)
    val state: StateFlow<CastState> = _state.asStateFlow()

    private var searchJob: Job? = null
    private var pollJob: Job? = null

    @Volatile
    private var device: CastDevice? = null

    /** 开始搜索。会先清空列表，然后边搜边往外推 */
    fun search() {
        searchJob?.cancel()
        _state.value = CastState.Searching(emptyList())
        searchJob = scope.launch {
            try {
                val list = discovery.search { devices ->
                    // 只在还处于搜索态时刷新，避免用户已经选了设备又被列表覆盖
                    if (_state.value is CastState.Searching) {
                        _state.value = CastState.Searching(devices)
                    }
                }
                if (_state.value is CastState.Searching) {
                    _state.value = CastState.Searching(list)
                }
            } catch (e: Exception) {
                DebugLog.throwable(TAG, e)
                if (_state.value is CastState.Searching) {
                    _state.value = CastState.Searching(emptyList())
                }
            }
        }
    }

    fun cancelSearch() {
        searchJob?.cancel()
        if (_state.value is CastState.Searching) _state.value = CastState.Idle
    }

    /**
     * 投到指定设备。
     *
     * @param onLocalStop 电视收下地址后回调，让界面把本地播放器停掉
     *   （别手机电视同时解一路流）。注意这个回调跑在 IO 线程上，
     *   Media3 的 Player 只能在主线程调，回调里要自己切回去。
     */
    fun cast(media: CastMedia, device: CastDevice, onLocalStop: () -> Unit = {}) {
        searchJob?.cancel()
        pollJob?.cancel()
        this.device = device
        _state.value = CastState.Connecting(device)
        DebugLog.log(TAG, "投屏开始 → ${device.name}（${device.host}）")
        DebugLog.d(TAG) {
            "待投地址 ${shortUrl(media.url)}" +
                    (if (media.headers.isEmpty()) " 无请求头" else " 带 ${media.headers.size} 个请求头")
        }

        scope.launch {
            try {
                val hls = MediaMeta.isHls(media.url, media.hls)

                // 电视能不能播 HLS，先问一句，播不了就别让它黑屏
                if (hls) {
                    val sink = soap.sinkProtocolInfo(device)
                    DebugLog.log(TAG, "电视协议支持：${sink.ifBlank { "没问到" }.take(120)}")
                    if (!MediaMeta.supportsHls(sink)) {
                        throw IOException("这台电视的投屏只支持 mp4，换一条线路再投")
                    }
                }

                val relayed = media.headers.isNotEmpty() || !isHttp(media.url)
                val target = if (relayed) {
                    val port = relay.ensureStarted(media.headers)
                    if (port <= 0) throw IOException("手机中转服务没起来，检查一下网络")
                    relay.proxyUrl(media.url)
                } else {
                    media.url
                }
                DebugLog.log(
                    TAG,
                    if (relayed) "走手机中转（端口 ${relay.port}）：${shortUrl(target)}"
                    else "直连电视，手机不参与流量"
                )

                val mime = MediaMeta.mimeOf(target, hls)
                DebugLog.d(TAG) { "下发 SetAVTransportURI mime=$mime" }
                soap.setAvTransportUri(device, target, MediaMeta.buildDidl(media.title, target, mime))
                soap.play(device)

                /*
                 * 停本地放在「电视真的收下地址」之后。
                 *
                 * 原来在 setAvTransportUri 之前调：电视要是拒绝了（只支持 mp4 之类），
                 * 手机上已经停了，用户两头都看不成。挪到这里，失败路径不动本地。
                 */
                runCatching { onLocalStop() }
                    .onFailure { DebugLog.log(TAG, "暂停本地播放器回调出错：${it.message}") }

                DebugLog.log(TAG, "SetAVTransportURI + Play 已下发，开始轮询进度")

                // 起播成功才起前台服务：前面任何一步失败都不该在通知栏留个"正在投屏"，
                // 用户会以为自己投上了，其实是黑屏
                CastRelayService.onUserStop = { stoppedFromNotification() }
                CastRelayService.start(
                    appContext,
                    title = media.title,
                    deviceName = device.name,
                    headers = media.headers,
                    relayed = relayed
                )

                startPolling(device, media, relayed)
            } catch (e: Exception) {
                DebugLog.throwable(TAG, e)
                DebugLog.log(TAG, "投屏失败：${friendly(e)}")
                CastRelayService.onUserStop = null
                endRelay()
                _state.value = CastState.Failed(device, friendly(e))
            }
        }
    }

    private fun startPolling(device: CastDevice, media: CastMedia, relayed: Boolean) {
        pollJob?.cancel()
        pollJob = scope.launch {
            var failures = 0
            var ticks = 0
            var announced = false
            while (isActive) {
                val pos = runCatching { soap.position(device) }
                val transport = runCatching { soap.transportState(device) }.getOrDefault("")

                if (pos.isFailure && transport.isBlank()) {
                    failures++
                    DebugLog.log(TAG, "第 $failures 次没拿到电视状态")
                    if (failures >= 4) {
                        // 连续四次拿不到状态：电视关机、换网、或者被别的 App 抢走了
                        DebugLog.log(TAG, "连续 4 次拿不到状态，判定和电视断开")
                        CastRelayService.onUserStop = null
                        endRelay()
                        _state.value = CastState.Failed(device, "和电视断开了，重新搜一下设备")
                        break
                    }
                } else {
                    failures = 0
                    val (position, duration) = pos.getOrDefault(-1L to -1L)
                    ticks++
                    if (!announced) {
                        announced = true
                        DebugLog.log(TAG, "电视已在播放：$transport 时长 ${fmt(duration)}")
                    }
                    // 每 30 秒留一条心跳：投屏断了/卡住时，从"进度停在哪一秒"就能看出来
                    if (ticks % 15 == 1) {
                        DebugLog.log(TAG, "进度 ${fmt(position)} / ${fmt(duration)} $transport${if (relayed) " 中转中" else ""}")
                    }
                    // 刚发 Play 的头一两秒有的设备还报 STOPPED，别急着判定结束
                    if (transport == "STOPPED" && ticks > 2) {
                        DebugLog.log(TAG, "电视回到 STOPPED，结束投屏")
                        CastRelayService.onUserStop = null
                        endRelay()
                        _state.value = CastState.Idle
                        break
                    }
                    _state.value = CastState.Playing(
                        device = device,
                        title = media.title,
                        positionMs = position.coerceAtLeast(0),
                        durationMs = duration,
                        paused = transport == "PAUSED_PLAYBACK" || transport == "PAUSED",
                        relayed = relayed
                    )
                }
                delay(POLL_MS)
            }
        }
    }

    fun togglePause() {
        val d = device ?: return
        val playing = _state.value as? CastState.Playing ?: return
        scope.launch {
            runCatching {
                if (playing.paused) soap.play(d) else soap.pause(d)
            }.onSuccess {
                DebugLog.log(TAG, if (playing.paused) "继续播放" else "暂停")
                _state.value = playing.copy(paused = !playing.paused)
            }.onFailure {
                DebugLog.log(TAG, "切换播放状态失败：${it.message}")
                _state.value = playing
            }
        }
    }

    fun seekTo(positionMs: Long) {
        val d = device ?: return
        val playing = _state.value as? CastState.Playing ?: return
        scope.launch {
            DebugLog.log(TAG, "拖动到 ${fmt(positionMs)}")
            runCatching { soap.seek(d, positionMs) }
                .onSuccess {
                    _state.value = playing.copy(positionMs = positionMs)
                }
                .onFailure {
                    DebugLog.log(TAG, "拖动失败：${it.message}")
                }
        }
    }

    fun setVolume(value: Int) {
        val d = device ?: return
        scope.launch {
            runCatching { soap.setVolume(d, value) }
                .onFailure { DebugLog.log(TAG, "调音量失败：${it.message}") }
        }
    }

    /** 主动结束投屏（用户在手机上点“停止投屏”） */
    fun stop() {
        val d = device
        DebugLog.log(TAG, "用户停止投屏${d?.let { "（${it.name}）" } ?: ""}")
        pollJob?.cancel()
        pollJob = null
        searchJob?.cancel()
        device = null
        _state.value = CastState.Idle
        CastRelayService.onUserStop = null
        // 中转和通知必须当场收掉、不能丢进协程：用户很可能马上投下一部，
        // 异步收尾会晚一步执行，把新起的中转一起关掉（第二部直接黑屏）
        endRelay()
        scope.launch { runCatching { d?.let { soap.stop(it) } } }
    }

    /**
     * 用户在通知栏点了「停止投屏」。
     *
     * 服务那边已经在停了，这里只负责把电视停掉、把界面状态收回 Idle；
     * 不能再回调 [CastRelayService.stop]，否则 stopSelf 和 startService 互相打架。
     */
    private fun stoppedFromNotification() {
        val d = device
        DebugLog.log(TAG, "通知栏点了「停止投屏」")
        pollJob?.cancel()
        pollJob = null
        searchJob?.cancel()
        device = null
        CastRelayService.onUserStop = null
        _state.value = CastState.Idle
        // 服务那边正在停自己，这里只收中转 + 把电视停掉
        runCatching { relay.stop() }
        scope.launch { runCatching { d?.let { soap.stop(it) } } }
    }

    /** 收中转 + 收前台服务，两件事永远一起做，漏一个就会留下孤儿端口或假通知 */
    private fun endRelay() {
        runCatching { CastRelayService.stop(appContext) }
        runCatching { relay.stop() }
    }

    /**
     * 界面销毁时调用。
     *
     * 注意：投屏中**不能**收中转。Activity 被重建、用户切到别的页面都会走到这里，
     * 一收电视立刻断流 —— 那正是这次加前台服务要解决的问题。
     * 中转的生死只归两个地方管：用户主动停止，或者电视那边结束了。
     */
    fun release() {
        DebugLog.d(TAG) {
            if (isCasting) "界面销毁：正在投屏，保留中转和通知"
            else "界面销毁：未在投屏，顺手收掉中转"
        }
        searchJob?.cancel()
        if (!isCasting) {
            pollJob?.cancel()
            pollJob = null
            runCatching { CastRelayService.stop(appContext) }
            runCatching { relay.stop() }
        }
    }

    fun destroy() {
        release()
        if (!isCasting) scope.cancel()
    }

    val isCasting: Boolean
        get() = _state.value is CastState.Playing || _state.value is CastState.Connecting

    private fun isHttp(url: String): Boolean =
        url.startsWith("http://", true) || url.startsWith("https://", true)

    /** 日志用：URL 只留到路径，query 丢掉（签名参数动辄几百字符，留着看不出什么还有泄漏风险） */
    private fun shortUrl(url: String): String = url.substringBefore("?").take(100)

    /** 日志用：毫秒 → mm:ss（负数代表设备没返回，明确写出来） */
    private fun fmt(ms: Long): String {
        if (ms < 0) return "--:--"
        val total = ms / 1000
        val h = total / 3600
        return if (h > 0) String.format("%d:%02d:%02d", h, (total % 3600) / 60, total % 60)
        else String.format("%02d:%02d", total / 60, total % 60)
    }

    private fun friendly(e: Throwable): String {
        val msg = e.message.orEmpty().trim()
        if (msg.isNotEmpty()) return msg
        return when (e) {
            is java.net.SocketTimeoutException -> "电视没响应，可能不在同一网络或已经休眠"
            is java.net.UnknownHostException -> "解析地址失败，检查手机网络"
            is IOException -> "投屏指令没送到电视，重试一次"
            else -> "投屏失败"
        }
    }

    companion object {
        private const val TAG = "投屏"
        private const val POLL_MS = 2000L

        @Volatile
        private var INSTANCE: CastController? = null

        /**
         * 全进程共用一个控制器。
         *
         * 不共享的话：投屏后手机转个屏、或者系统把 Activity 回收重建，
         * `remember` 会 new 出第二个控制器 —— 状态回到 Idle、界面显示"没投屏"，
         * 而前台服务和中转都还活着，电视照旧在放。用户只会看到"控制条消失了"。
         * 状态跟着进程走，才和前台服务的生命周期对得上。
         */
        fun shared(context: Context): CastController =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: CastController(context.applicationContext).also { INSTANCE = it }
            }
    }
}
