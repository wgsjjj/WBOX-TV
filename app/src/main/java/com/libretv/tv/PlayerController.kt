package com.libretv.tv.player

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import androidx.media3.common.C
import com.libretv.tv.data.DebugLog
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegAudioRenderer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** 不少 IPTV 中转口会校验 UA，用浏览器 UA 最稳 */
private const val UA = "Mozilla/5.0 (Linux; Android 9) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/120.0 Safari/537.36"

/**
 * 地址探测结果。
 *
 * @param hls  是不是 HLS 播放列表
 * @param url  跟随 302 之后的真实地址（m3u8 里的分片是相对路径，必须以它为基准）
 * @param bad  非空表示服务器返回的根本不是视频流（常见是「地址格式错误」这类文本错误页），
 *             这时别交给播放器，直接把这个内容告诉用户 —— 否则只会看到
 *             `ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED` 这种看不懂的报错
 */
private data class Probe(
    val hls: Boolean,
    val url: String,
    val bad: String = ""
)

/**
 * 仍然解不了的协议：直接提示，别让用户对着黑屏等。
 *
 * rtsp / rtp 已经支持了（见 startPlayback 里的两个分支）：
 *  - rtsp 走官方模块 media3-exoplayer-rtsp；
 *  - rtp 裸组播由 RtpTsDataSource 剥掉 RTP 头，按 MPEG-TS 交给 TsExtractor。
 * 剩下的这些 media3 没有对应实现：rtmp 要额外引一套 native 库（体积 + 兼容性都不划算），
 * mms / p2p / mitv 是各家自己封的壳，没有通用解。
 */
private val UNSUPPORTED_SCHEMES = setOf("rtmp", "rtmps", "mms", "p2p", "mitv")

/**
 * 地址里带中文/空格时 OkHttp 和系统 URL 都会抛异常，先按 URL 规则转义；
 * 已经是纯 ASCII 的直接原样返回，避免把 %2F 这类已转义字符二次编码。
 */
private fun safeUrl(u: String): String {
    val t = u.trim()
    if (t.isNotEmpty() && t.all { it.code in 33..126 }) return t
    return try {
        android.net.Uri.encode(t, ":/?#[]@!$&'()*+,;=%")
    } catch (e: Exception) {
        t
    }
}

/** 音轨情况：supported=false 表示本机没有该音频解码器(常见于 MP2 / AC-3) */
data class AudioTrackInfo(val supported: Boolean, val mime: String?)

/**
 * 双模式缓冲控制：点播要囤数据防卡，直播要少囤数据降延迟。
 *
 * ExoPlayer 的 LoadControl 只能在建播放器时指定一次，而 DefaultLoadControl 的构造是私有的，
 * 没法继承改参数，所以这里包一层：内部持有点播/直播两套 DefaultLoadControl，按标志转发。
 * 方法签名严格对齐 media3 1.2.1 的 LoadControl 接口（新旧重载混用，参数不能凭记忆写）。
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class ModeLoadControl(
    private val vod: DefaultLoadControl,
    private val live: DefaultLoadControl
) : LoadControl {

    /** true = 直播模式（低延迟小缓冲） */
    @Volatile
    var liveMode: Boolean = false

    private val active: DefaultLoadControl
        get() = if (liveMode) live else vod

    override fun onPrepared() = active.onPrepared()

    override fun onTracksSelected(
        timeline: Timeline,
        mediaPeriodId: MediaSource.MediaPeriodId,
        renderers: Array<Renderer>,
        trackGroups: TrackGroupArray,
        trackSelections: Array<ExoTrackSelection>
    ) = active.onTracksSelected(timeline, mediaPeriodId, renderers, trackGroups, trackSelections)

    override fun onStopped() = active.onStopped()

    override fun onReleased() = active.onReleased()

    override fun getAllocator(): Allocator = active.allocator

    override fun getBackBufferDurationUs(): Long = active.backBufferDurationUs

    override fun retainBackBufferFromKeyframe(): Boolean = active.retainBackBufferFromKeyframe()

    override fun shouldContinueLoading(
        playbackPositionUs: Long,
        bufferedDurationUs: Long,
        playbackSpeed: Float
    ): Boolean = active.shouldContinueLoading(
        playbackPositionUs, bufferedDurationUs, playbackSpeed
    )

    @Deprecated("Deprecated in Java")
    override fun shouldStartPlayback(
        bufferedDurationUs: Long,
        playbackSpeed: Float,
        rebuffering: Boolean,
        targetLiveOffsetUs: Long
    ): Boolean = active.shouldStartPlayback(
        bufferedDurationUs, playbackSpeed, rebuffering, targetLiveOffsetUs
    )
}

/**
 * 播放器封装：ExoPlayer 支持 HLS(m3u8)和 MPEG-TS 裸流。
 *
 * 针对机顶盒网络不稳做了缓冲优化：
 *  - 增大缓冲区(20s~120s)，减少卡顿
 *  - 起播缓冲 3s，卡顿恢复缓冲 8s
 *  - 解码器回退：硬解失败自动软解(H.265 兼容性更好)
 *  - 加大连接/读取超时，允许跨协议重定向
 *  - 音轨补解码：系统没有 MP2 / AC-3 / EAC3 / DTS 解码器时，用内置 FFmpeg 音频解码器补上
 *    (画面仍然走系统硬解，只有音频走软解)
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlayerController(private val context: Context) {

    /** 播放失败回调（已切回主线程）。以前失败是纯黑屏，什么都不显示，只能猜 */
    @Volatile
    var onError: ((String) -> Unit)? = null

    /** 播放请求序号：快速切台时用它丢弃过期的类型探测结果 */
    @Volatile
    private var playToken = 0

    // 最近一次播放请求的参数：解码器初始化失败时按原样重试
    @Volatile
    private var lastUrl = ""
    @Volatile
    private var lastStartMs = 0L
    @Volatile
    private var lastIsLive = false
    @Volatile
    private var lastHeaders: Map<String, String> = emptyMap()

    /** 这一路是否已经因为证书问题放宽过一次（避免死循环重试） */
    private var sslRelaxed = false

    /** 403 重试阶梯走到第几级（0 原始 → 1 带 Referer → 2 再放宽证书） */
    private var httpLadder = 0

    /** 这一路是否是本地代理地址（站方给 127.0.0.1 时记下原地址） */
    private var proxyUpstreamUrl: String? = null
    private var upstreamTried = false
    private var retryWithReferer = false

    /**
     * 用 `Dalvik/…` UA 发请求。
     *
     * 爪子的 CDN 只认它自家 jar 里那个本地代理的请求 —— 那个代理用的是 Java
     * `HttpURLConnection`，UA 是 `Dalvik/2.1.0 (Linux; U; Android …)`。
     * ExoPlayer 默认带的是浏览器 UA，被 CDN 回 403。这里给一级重试把 UA 换成它。
     */
    private var useDalvikUa = false
    /** 上一路是用哪种方式打的（HLS / 裸流）：打不开时靠它换另一种再试一次 */
    @Volatile
    private var lastHls = false

    /**
     * 投屏要用的三个只读视图。
     *
     * 投屏不能拿界面上的原始地址：那是采集站的分享页，必须用播放器嗅探后的
     * 最终直链 + 拉流头，否则电视拉回来只有一片 403/404。
     */
    val currentUrl: String get() = lastUrl
    val currentHeaders: Map<String, String> get() = lastHeaders
    val currentHls: Boolean get() = lastHls
    val currentIsLive: Boolean get() = lastIsLive

    /**
     * 只解析播放地址、不起播。投屏换集要用。
     *
     * 为什么不能像投屏第一集那样用 `currentUrl`：换集时手机本地是**停着**的
     * （投出去就把本地暂停了），`currentUrl` 还停在上一集。而为了拿新集直链
     * 在这里真起一路播放器，会同时解两路流、抢解码器。
     *
     * 复用点播那套探测：跟随 302、从网页播放页里挖真地址、判定 HLS。
     * 探测拿不准时把原地址交出去 —— 和本地播放一样，宁可让电视试，也不提前判死。
     *
     * @return 最终直链 to 是否 HLS
     */
    suspend fun resolveStream(url: String, headers: Map<String, String> = emptyMap()): Pair<String, Boolean> =
        withContext(Dispatchers.IO) {
            val target = safeUrl(url)
            runCatching { com.libretv.tv.data.TlsCompat.probeAndMark(target) }
            val p = runCatching { probe(target, headers) }.getOrNull()
            if (p == null || p.bad.isNotEmpty()) target to false else p.url to p.hls
        }

    /** 这一次播放是否已经做过「换另一种格式」的重试（每种只换一次） */
    @Volatile
    private var formatRetried = false
    @Volatile
    private var decoderRetries = 0
    /** 已经请界面重建过画面了吗（同一次播放只重建一次，避免死循环） */
    @Volatile
    private var surfaceResetRequested = false

    /**
     * 界面层回调：解码连续失败、重建会话也不管用时，请它把视频视图重建一次。
     * Amlogic 的 OMX 偶尔会把 Surface 弄成坏状态，只有换一个新的 Surface 才能恢复。
     */
    @Volatile
    var onNeedSurfaceReset: (() -> Unit)? = null

    /**
     * 这一路**真的出画面了**（首帧渲染完成），回调里带的是当前播放地址。
     *
     * 直播列表上的测速圆点只是「敲了一下门」的结果，敲不开不代表门后没人——
     * 用户实测过「一整列红点，点进去却能播」。真正出画面是唯一可信的证据，
     * 界面层拿它把这个台的结果从红点改成「可播放」。
     */
    @Volatile
    var onFirstFrame: ((String) -> Unit)? = null

    @Volatile
    private var playStartedAt = 0L

    /** 这一路有没有出过首帧（直播看门狗用它区分「没画面」和「慢」） */
    @Volatile
    private var firstFrameRendered = false

    /**
     * 直播这一路有没有因为「没有画面 / 没有数据」自动重来过。
     * 每一路（进台 / 换线路）只给一次机会，避免卡死在无限重试里。
     */
    @Volatile
    private var liveStallRetried = false

    /**
     * 这一路有没有因为服务器回 503/429 重试过。
     *
     * 实测：这类「组播转单播」面板被并发打满时回 503，但只要不再压它，
     * 几秒钟通道就释放了。所以 503 不该直接甩给用户，等 3 秒重连一次基本都能过。
     */
    @Volatile
    private var http503Retried = false

    /**
     * 直播出过画面之后「断流原地重连」的次数。
     *
     * 这类 IPTV 的 m3u8（电信组播转单播面板）有个典型表现：画面一直好好的，
     * 但清单/分片刷新偶尔一次读超时，ExoPlayer 就把整个会话判死、抛 IO 错误。
     * 其实原地址重连一次就能接着看 —— 不能把这当成「线路坏了」去换线，
     * 否则几条线路轮着「播一会儿就失败、失败就换线」，永远停不下来。
     * 每进一个台（play()）从头计数。
     */
    @Volatile
    private var liveResumeRetries = 0

    /** 上一次「断流原地重连」的时刻（elapsedRealtime）：稳定播过一段时间后计数要清零 */
    @Volatile
    private var lastLiveResumeAt = 0L

    /**
     * 本次「缓冲中」开始的时刻（0 = 当前没在缓冲）。
     *
     * 只用来算两件事：这次转圈卡了多久、卡的时候手里还剩多少库存。
     * 现场反馈「某些台周期性地转一下」时，光看「播放状态 → BUFFERING」这行
     * 分不清是分片断供（库存 0）还是解码跟不上（库存好几秒却还在转）。
     */
    @Volatile
    private var stallStartedAt = 0L

    /** 直播「卡住就跳过」的已用次数 / 上次时间 */
    @Volatile
    private var stallSkipCount = 0
    @Volatile
    private var lastStallSkipAt = 0L

    /**
     * RTSP 的传输方式。
     *
     * 默认 RTP over UDP（延迟最低，和 VLC 一致）；一旦这台设备上 UDP 试不通，
     * 之后都直接用 RTP over TCP（interleaved）：TCP 能穿 NAT/防火墙，
     * 代价是多几十毫秒延迟，但总比「握手成功、就是没画面」强。
     * 记住结果是为了不让每个台都白等一次 UDP 超时。
     */
    @Volatile
    private var rtspForceTcp = false

    /** 这一路 RTSP 有没有已经从 UDP 换到 TCP 重试过（每路只换一次） */
    @Volatile
    private var rtspTcpRetried = false

    /**
     * 已经 TCP 探通过的 RTSP `host:port`。
     *
     * RTSP 服务器通常一个地址挂很多频道，没必要每个台都探一次。
     * **只记成功、不记失败**：机顶盒刚联网、Wi-Fi 刚切网都可能临时不通，
     * 把失败缓存住会让后面所有台都被误判。
     */
    private val rtspProbeOk = java.util.Collections.synchronizedSet(HashSet<String>())

    /** RTSP 这一路有没有已经报过「连上了但没画面」，避免多轮看门狗重复弹提示 */
    @Volatile
    private var rtspStallReported = false

    /**
     * 下一次播放错误只记日志、不弹提示。
     *
     * 用于「我们自己主动掐了连接」的场景：给看门狗清连接池后，正在飞的那个请求
     * 会抛一个「连接被取消」，那是预期的，不该当成播放失败去打扰用户。
     */
    @Volatile
    private var swallowNextError = false

    /**
     * 播放状态的本地副本。
     *
     * AnalyticsListener 的回调跑在**播放线程**上，在那里直接读 `player.playbackState`
     * 会触发 ExoPlayer 的 verifyApplicationThread()，抛「Player is accessed on the wrong thread」。
     * 所以状态统一由 Player.Listener（应用线程）写进这个字段，别处只读它。
     */
    @Volatile
    private var lastPlaybackState = Player.STATE_IDLE

    @Volatile
    private var released = false

    /**
     * 给界面用的「正在缓冲」信号（600ms 去抖）。
     *
     * 直播在分片边界上常有一两百毫秒的 BUFFERING 抖动，界面如果直接拿
     * playbackState 当判据，这点抖动会被渲染成一整屏「缓冲中...」，看着像一直在卡。
     * 只有真卡住（≥600ms）才置 true；一恢复就立刻清掉。
     * 界面每 400ms 轮询读一次这个字段就够了，不用自己再算时间。
     */
    @Volatile
    var uiBuffering = false
        private set

    @Volatile
    private var uiBufferingJob: Job? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** url -> 探测结果。同一个地址只探测一次，省得来回切台重复发请求 */
    private val probeCache = ConcurrentHashMap<String, Probe>()

    /** 探测专用：超时短，不能让判断元数据把起播拖住 */
    private val sniffClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    /*
     * 点播缓冲（2026-11-28 按用户要求拉长到 10 分钟上限）。
     *
     * ## 「10 分钟」在技术上意味着什么
     *
     * ExoPlayer 的 `bufferForPlaybackMs` 是**目标时长**，不是硬上限：
     * 播放器会一直往前拉，直到「已缓冲时长 >= 这个值」或者「清单里没有更多分片」。
     * 所以把最大缓冲设成 10 分钟是合法的 —— 只要源的清单给得出这么多分片，
     * 它就会真的缓冲到 10 分钟；给不出（大多数 HLS 点播清单只暴露 10~30 分钟窗口）
     * 就缓冲到能拉的尽头为止，不会报错、也不会卡住。
     *
     * ## 为什么敢开这么大
     *
     * 1. **内存**：ExoPlayer 默认按字节数封顶（`DefaultAllocator` 默认 64MB），
     *    时长再大也只会占到字节上限就停，不会 OOM。
     * 2. **点播不是直播**：直播不能缓冲太多（会越拖越远，落后于当前时刻），
     *    点播没有这个限制，缓冲越多越抗网络抖动。
     * 3. **起播不受影响**：`bufferForPlaybackMs` 仍是 500ms，
     *    不会因为最大缓冲变大而变慢 —— 这两个参数是独立的。
     *
     * ## 参数含义（顺序固定）
     *
     * | 参数 | 值 | 作用 |
     * |---|---|---|
     * | `bufferForPlaybackMs` | 10_000 | **最小**缓冲：库存低于这个就开始着急拉 |
     * | `bufferForPlaybackAfterRebufferMs` | 600_000 | **最大**缓冲目标：10 分钟 |
     * | `minBufferMs` | 500 | 起播门槛：缓冲到 500ms 就开播（保持秒开） |
     * | `maxBufferMs` | 1_200 | 卡顿后恢复：1.2 秒就复播 |
     *
     * 注意：media3 的 `setBufferDurationsMs` 签名是
     * `(minBufferMs, maxBufferMs, bufferForPlaybackMs, bufferForPlaybackAfterRebufferMs)`，
     * 前两个是最小/最大库存，后两个是起播/恢复门槛 —— 别和上面的表搞混，
     * 真正决定「最多能缓多少」的是**第 2 个参数**。
     */
    private val vodLoadControl = DefaultLoadControl.Builder()
        /*
         * 显式给字节上限，别吃默认值（默认 64MB）。
         *
         * 「最大缓冲 10 分钟」只是**时长**目标，真正封顶的是这个字节数：
         * 1080p 大约 1.5~3 MB/s，10 分钟理论要 0.9~1.8 GB —— 显然不可能，
         * 所以实际会停在 128MB 这一档（约 45~85 秒的 1080p 内容）。
         *
         * 128MB 是权衡后的结果：
         * - 盒子可用堆通常 256~512MB，给缓冲 128MB 已经是上限，再多会挤压解码器
         * - 对「抗网络抖动」来说 45~85 秒余量完全够（实测卡顿都是秒级抖动）
         * - 真正的 10 分钟只在低码率源（如 480p 网盘直链）上才会真的达到
         */
        .setTargetBufferBytes(128 * 1024 * 1024)
        .setBufferDurationsMs(
            30_000,       // 最小缓冲 30 秒（比原来 10 秒更抗抖动）
            600_000,      // 最大缓冲 **10 分钟**（受上面字节上限约束）
            500,          // 起播门槛 500ms（保持秒开）
            1_200         // 卡顿后恢复 1.2 秒
        )
        .setPrioritizeTimeOverSizeThresholds(false)
        .build()

    /**
     * 直播缓冲水位。
     *
     * 实测数据（curl 直抓用户面板）：分片 2~3MB、下载只要 0.3~0.5 秒，清单 50~130ms，
     * 所以卡顿从来不是带宽问题，而是**手里没有余量**——分片一断供就立刻播空。
     *
     *  - **最小 8 秒**：这是这次的关键。原来写 3 秒，等于库存掉到 3 秒才急着拉下一片，
     *    而一片就有 4~5 秒，拉的过程里库存见底 → 又卡一次。给到 8 秒（约两个分片），
     *    加载器会一直保持在前面一两片的位置，分片边界上不再出现「刚好播完」的瞬间。
     *  - **最大 32 秒**：这类面板窗口只有 15~21 秒，32 秒足够把整个窗口吃满
     *    （实际受窗口限制），库存盖得住一整轮清单刷新。
     *  - **卡顿后恢复 1.5 秒（上一版是 0.3 秒，反而是倒退）**：
     *    门槛压到 0.3 秒，播放器会「刚拿到 0.3 秒就急着复播」，下一秒又播空 →
     *    在 READY / BUFFERING 之间反复横跳，表现就是「缓冲中」不停地闪。
     *    1.5 秒约等于一次清单刷新，一站稳就走，不会来回抖。
     *  - **起播 0.6 秒**：换台速度基本不变。
     */
    private val liveLoadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            8_000,     // 最小缓冲 8 秒（约两个分片，别让库存掉到危险线才去拉）
            32_000,    // 最大缓冲 32 秒（把整个直播窗口吃满）
            600,       // 起播 0.6 秒
            1_500      // 卡顿后 1.5 秒恢复（太短会在 READY/BUFFERING 之间抖）
        )
        .setPrioritizeTimeOverSizeThresholds(false)
        .setBackBuffer(2_000, false)
        .build()

    private val loadControl = ModeLoadControl(vodLoadControl, liveLoadControl)

    /**
     * 断流重试：直播流偶发丢包/超时很常见，默认只重试 3 次。
     * 这里放宽到 6 次（退避间隔由框架按 1s/2s/3s/4s/5s 递增），
     * 让播放器自己扛过短暂抖动，而不是直接报错退出。
     *
     * 注意：这里刻意不写 `LoadErrorHandlingPolicy` 这个类型名 ——
     * 它在 media3 不同小版本间换过包位置，直接依赖具体实现类可避免编译期找不到。
     */
    private val retryPolicy = DefaultLoadErrorHandlingPolicy(6)

    /**
     * 直播用的重试策略：只重试 2 次。
     *
     * 点播可以大方重试（反正看的是同一个文件），直播不行：一个分片卡住时重试 6 次、
     * 每次都要等一个 15 秒读超时，加起来就是两分多钟的「无声缓冲」——
     * 期间日志一条都没有，用户以为 App 挂了，实际是在傻等。
     * 但只给 2 次又太抠：这类 IPTV 面板一次抖动往往要连撞两三次才过，
     * 交给框架自己扛（会话和缓冲都在，用户看不到转圈）远比报错后重建强。
     * 折中给 3 次，再由 [PlayerController.onPlayerError] 里的原地续拉兜底。
     */
    private val liveRetryPolicy = DefaultLoadErrorHandlingPolicy(3)

    // ON = 系统解码器优先，只有系统解不了的音轨(MP2/AC-3 等)才交给 FFmpeg，
    // 这样普通 AAC 频道依旧是硬解，不会额外吃 CPU
    /** 是否强制软件解码（设置里切换，改完重启 App 生效） */
    val softDecode: Boolean =
        context.getSharedPreferences("libretv_play", Context.MODE_PRIVATE)
            .getBoolean("soft_decode", false)

    /**
     * 渲染器。
     * - 自动（默认）：系统 MediaCodec 硬解优先，只有系统解不了的音轨才交给内置 FFmpeg；
     *   `setEnableDecoderFallback(true)` 让硬解失败时自动换下一个解码器。
     * - 强制软解：只用非硬件加速的 codec，给「老盒子硬解 H.265 花屏/绿屏」兜底，代价是 CPU 高。
     *
     * 和播放器一起延后创建：`AudioOnlyFFmpegFactory` 会把 FFmpeg 扩展拉起来，
     * 在电视盒子上这一步本身就要一两百毫秒。
     */
    private val renderersFactory by lazy(LazyThreadSafetyMode.NONE) {
        if (softDecode) {
            DefaultRenderersFactory(context)
                .setEnableDecoderFallback(true)
                .setMediaCodecSelector(SOFTWARE_ONLY_SELECTOR)
        } else {
            AudioOnlyFFmpegFactory(context)
                .setEnableDecoderFallback(true)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        }
    }

    /**
     * 播放器实例。
     *
     * **不要改回 `= buildPlayer()`。** 那等于「谁 new 了 PlayerController 就在当前线程建播放器」：
     * 首页在首帧组合里就 `remember { PlayerController(context) }`，于是解码器工厂、渲染器、
     * FFmpeg 音频扩展、AudioTrack 全挤在启动那一帧里初始化 —— 电视盒子上实测 2~5 秒，
     * 而 windowBackground 是纯黑，用户看到的就是「开机黑屏」。
     *
     * 改成 lazy 之后，首帧只画界面；[HomeScreen] 会在首帧上屏后用协程预热一次，
     * 第一次点播放时实例已经是现成的，用户感知不到延迟。
     * 首次求值必须在主线程（ExoPlayer 要主线程 Looper），预热那一路就在主线程。
     */
    /*
     * 播放器实例：可以重建。
     *
     * 用户实测：点「重置」后**有声音没画面**（画面停在上一帧）。
     * 这是 Surface / 解码器状态脏了，光重试地址救不回来，只能换一个新的 ExoPlayer 实例。
     * 所以从 lazy val 改成「懒创建 + 可重建」，[recreate] 负责换新的。
     */
    private var playerRef: ExoPlayer? = null

    val player: ExoPlayer
        get() = playerRef ?: buildPlayer().also { playerRef = it }

    /**
     * 换一个新的播放器实例（旧的那个 release 掉）。
     *
     * 界面那边用 `key(playerController.player)` 包住 PlayerView，
     * 实例一变就会重建视图、重新绑 Surface —— 这是修「有声音没画面」的关键。
     */
    fun recreate() {
        val old = playerRef ?: return
        playToken++
        runCatching { old.stop() }
        runCatching { old.clearVideoSurface() }
        runCatching { old.release() }
        playerRef = null
        // 触发一次 getter，让新实例立刻建好（监听器在 buildPlayer 里挂）
        playerRef = buildPlayer()
        DebugLog.log("播放器实例已重建")
    }

    private fun buildPlayer(): ExoPlayer {
        val p = ExoPlayer.Builder(context, renderersFactory)
            .setLoadControl(loadControl)
            .build()
        attachListeners(p)
        return p
    }

    /** 当前实际在用的解码器名，给调试页看 */
    @Volatile
    var videoDecoder: String = ""
        private set

    @Volatile
    var audioDecoder: String = ""
        private set

    /** 这一路视频解码器建过几次（>1 说明中途重新同步过，GL 合成器最容易在这一下出事） */
    @Volatile
    private var decoderInits = 0

    /**
     * 把监听器挂到指定 player 上。重建 player 时也要重新挂一遍，
     * 所以参数名故意用 player 遮住同名字段：闭包里引用它永远指向「自己被挂上去的那个实例」。
     */
    private fun attachListeners(player: ExoPlayer) {
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long
            ) {
                videoDecoder = decoderName
                decoderInits++
                // 第二次起要标出来：HLS 中途换码率 / 遇到 discontinuity 都会重建解码器，
                // 而 1.2.1 的 GL 合成器正是在这种「中途换一次」的时候最容易把输出面丢掉，
                // 日志里看到「第 2 次重建」后面紧接着画面不动，就是这个原因。
                DebugLog.log(
                    "视频解码器：$decoderName" +
                            if (decoderInits > 1) "（第 $decoderInits 次重建）" else ""
                )
            }

            /** 首帧出来 = 解码、Surface、渲染整条链路都通了，出问题时它就是「卡在哪一步」的分水岭 */
            override fun onRenderedFirstFrame(
                eventTime: AnalyticsListener.EventTime,
                output: Any,
                renderTimeMs: Long
            ) {
                val cost = if (playStartedAt > 0) {
                    SystemClock.elapsedRealtime() - playStartedAt
                } else 0L
                firstFrameRendered = true
                DebugLog.log("首帧已渲染（起播后 ${cost}ms）")
                // 直播：把「这个台真能播」反馈给界面，用来修正测速的误判
                val url = lastUrl
                if (lastIsLive && url.isNotBlank()) {
                    scope.launch(Dispatchers.Main) {
                        if (!released) onFirstFrame?.invoke(url)
                    }
                }
            }

            /** 缓冲状态变化：卡在 BUFFERING 不出来，八成是源或网络，和后处理无关 */
            override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
                val name = when (state) {
                    Player.STATE_IDLE -> "IDLE"
                    Player.STATE_BUFFERING -> "BUFFERING"
                    Player.STATE_READY -> "READY"
                    Player.STATE_ENDED -> "ENDED"
                    else -> "?$state"
                }
                DebugLog.log("播放状态 → $name")
            }

            override fun onAudioDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long
            ) {
                audioDecoder = decoderName
                DebugLog.log("音频解码器：$decoderName")
            }

        })
        player.addListener(object : Player.Listener {
            /** 应用线程回调：把状态缓存下来，供播放线程上的回调安全读取 */
            override fun onPlaybackStateChanged(playbackState: Int) {
                lastPlaybackState = playbackState
                // 界面上的「缓冲中」不直接用 playbackState：见 [uiBuffering]
                syncUiBuffering(playbackState == Player.STATE_BUFFERING)
                // 只有在应用线程才敢读播放器（ExoPlayer 的 getter 要求应用线程），
                // 所以这段诊断放在这里，不放在 AnalyticsListener 里
                val now = android.os.SystemClock.elapsedRealtime()
                when (playbackState) {
                    Player.STATE_BUFFERING -> {
                        stallStartedAt = now
                        val pos = runCatching { player.currentPosition }.getOrDefault(-1L)
                        val buffered = runCatching { player.bufferedPosition }.getOrDefault(-1L)
                        val dur = runCatching { player.duration }.getOrDefault(-1L)
                        // 库存 = 已缓冲 - 当前位置：0 就是分片断供（源站慢），
                        // 还有好几秒却仍在转 —— 那就是解码/渲染跟不上了，方向完全不同
                        val stock = if (pos >= 0 && buffered >= pos) buffered - pos else -1L
                        if (lastIsLive) {
                            DebugLog.log(
                                "开始缓冲（库存 ${stock}ms、位置 ${pos}ms、窗口 ${dur}ms）"
                            )
                            startLiveStallSkip(playToken)
                        }
                    }

                    Player.STATE_READY -> {
                        if (stallStartedAt > 0L) {
                            val cost = now - stallStartedAt
                            stallStartedAt = 0L
                            if (lastIsLive && cost >= 400L) {
                                DebugLog.log("缓冲结束，停了 ${cost}ms")
                            }
                        }
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                // 先把现场完整记下来：错误码 + 数字 + message + 整条 cause 链 + 最深层堆栈前几帧。
                // media3 把「渲染器/GL 里抛的 RuntimeException」统一包成 FAILED_RUNTIME_CHECK
                // （文案只有 "Unexpected runtime error"），不把 cause 打出来根本没法定位。
                DebugLog.log(
                    "播放失败 ${error.errorCodeName}(${error.errorCode}) " +
                            "pos=${runCatching { player.currentPosition }.getOrDefault(-1L)} " +
                            "state=${player.playbackState}"
                )
                DebugLog.log("  详情：${(error.message ?: "—").take(180)}")
                DebugLog.throwable("播放失败", error)

                // 刚才是我们自己掐掉的连接，这个错误是预期内的，记一笔就走
                if (swallowNextError) {
                    swallowNextError = false
                    DebugLog.log("  （这条是清连接池引起的，忽略）")
                    return
                }

                // 直播一报错就先清连接池：这种「连上不吐数据」的坏连接要是留着，
                // 下一个台、下一路重试都会优先捡到它，于是越换越糟。
                // 点播不清 —— 那边正在复用的连接是好的，清了只会白多几次握手。
                if (lastIsLive) MediaHttp.dropAll("直播播放报错 ${error.errorCodeName}")

                /*
                 * **证书错误 → 放宽校验后重试一次。**
                 *
                 * 瓜子影视的 CDN（wjm.eny7kg.com）证书链有缺陷，严格校验必失败；
                 * 不只是瓜子，这类小站很常见。用户看到的是「缓冲十几秒然后失败」，
                 * 完全看不出是证书问题（PlaybackException 只给 ERROR_CODE_IO_*）。
                 *
                 * 这里识别 cause 链里的 SSL 异常，标记该域名并立刻用放宽的客户端重播。
                 */
                /*
                 * **403 重试阶梯**：不带 Referer → 带同域 Referer → 放宽证书。
                 *
                 * 有些 CDN 对「带 Referer 的请求」返 403（瓜子实测），
                 * 有些反过来只认 Referer。一上来就固定加，等于二选一赌一把；
                 * 这里按代价递增逐个试，最多三次。
                 */
                val code403 =
                    (error.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)
                        ?.responseCode
                if (code403 == 403 && httpLadder < 3 && lastUrl.isNotBlank()) {
                    httpLadder++
                    when (httpLadder) {
                        1 -> {
                            retryWithReferer = true
                            DebugLog.log("HTTP 403，第 1 次重试（带同域 Referer）")
                        }
                        2 -> {
                            useDalvikUa = true
                            DebugLog.log("HTTP 403，第 2 次重试（换成 Dalvik UA，模拟 jar 里 HttpURLConnection）")
                        }
                        3 -> {
                            com.libretv.tv.data.TlsCompat
                                .markBroken(com.libretv.tv.data.TlsCompat.hostOf(lastUrl))
                            DebugLog.log("HTTP 403，第 3 次重试（再放宽证书）")
                        }
                    }
                    val u = lastUrl
                    val s0 = lastStartMs
                    val live = lastIsLive
                    val hh = lastHeaders
                    scope.launch {
                        delay(300)
                        if (released) return@launch
                        beginPlay(u, s0, live, hh)
                    }
                    return
                }

                if (!sslRelaxed && isSslError(error) && lastUrl.isNotBlank()) {
                    val host = com.libretv.tv.data.TlsCompat.hostOf(lastUrl)
                    if (host != null && !com.libretv.tv.data.TlsCompat.isRelaxed(host)) {
                        sslRelaxed = true
                        com.libretv.tv.data.TlsCompat.markBroken(host)
                        DebugLog.log("证书校验失败（$host），放宽后重试一次")
                        val u = lastUrl
                        val s0 = lastStartMs
                        val live = lastIsLive
                        val hh = lastHeaders
                        scope.launch {
                            delay(200)
                            if (released) return@launch
                            beginPlay(u, s0, live, hh)
                        }
                        return
                    }
                }

                /*
                 * 服务器回 503 / 429：不是频道坏了，是它那边通道被占满或者把我们限流了。
                 *
                 * 实测（这条线）：短时间连开几十个会话之后，面板会连续回
                 * `<!doctype html><title>503</title>Service`，连正常播放一起掐；
                 * 但只要不收手，几秒后通道释放，重连就能过。
                 * 所以这里不跟用户报错，清干净 + 等 3 秒重开一次。
                 */
                val httpCode =
                    (error.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)
                        ?.responseCode
                if (lastIsLive && (httpCode == 503 || httpCode == 429) && !http503Retried && lastUrl.isNotBlank()) {
                    http503Retried = true
                    DebugLog.log("服务器回 HTTP $httpCode（通道被占满/被限流），等 3 秒重连一次")
                    val u = lastUrl
                    val s = lastStartMs
                    val h = lastHeaders
                    scope.launch {
                        delay(3_000)
                        if (released) return@launch
                        beginPlay(u, s, true, h)
                    }
                    return
                }

                /*
                 * 直播出过画面之后断流：先原地重连，别急着让上层换线路。
                 *
                 * 「明明有画面却一直提示播放失败、不停换线路」的元凶就在这：
                 * 这类 m3u8（组播转单播）画面能正常解码（H.264 over TS，编码没问题），
                 * 但源站的清单/分片请求偶尔一次读超时/连接被重置，ExoPlayer 就把
                 * 会话整个判死。对用户来说流其实还「活着」，原地址重连一次就能接着看；
                 * 若直接走 onError 让直播页换线路，每条线都会重演同样的剧本，
                 * 于是「播一会儿 → 换线 → 再播一会儿 → 再换线」无限循环。
                 *
                 * 注意 ERROR_CODE_IO_UNSPECIFIED：这类面板最常见的报错就是它 ——
                 * socket 被对端重置 / 连接被掐断时 media3 归不进具体的 IO 子类，
                 * 只能落到 UNSPECIFIED。实测日志里电视端报的就是这一条，
                 * 漏掉它等于这个修复形同虚设。
                 *
                 * 每进一个台最多原地重连 4 次；两次重连之间稳定播过 60 秒就重新计数
                 * （说明刚才那次确实救回来了，不该记在账上让后面无路可退）。
                 * 重连后连首帧都出不来再交给上层换线。
                 */
                val nowElapsed = android.os.SystemClock.elapsedRealtime()
                if (liveResumeRetries > 0 && nowElapsed - lastLiveResumeAt >= 60_000L) {
                    liveResumeRetries = 0
                }
                val isMidStreamBreak = lastIsLive && firstFrameRendered && liveResumeRetries < 4 &&
                        (error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                                error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
                                error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
                                error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW ||
                                error.errorCode == PlaybackException.ERROR_CODE_TIMEOUT)
                if (isMidStreamBreak && lastUrl.isNotBlank()) {
                    liveResumeRetries++
                    lastLiveResumeAt = nowElapsed
                    val attempt = liveResumeRetries
                    if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                        // 落后于直播窗口：官方推荐的处理方式是直接回到最新位置，不用拆会话
                        DebugLog.log("直播落后于窗口（有画面），回最新位置接着放（第 $attempt 次原地恢复）")
                        scope.launch(Dispatchers.Main) {
                            if (!released) {
                                player.seekToDefaultPosition()
                                player.prepare()
                                player.playWhenReady = true
                            }
                        }
                    } else if (attempt <= 2) {
                        /*
                         * 轻量续拉：只对同一个会话再 prepare() 一次。
                         *
                         * 之前这里直接 beginPlay()，等于把会话拆了重建 ——
                         * 解码器重建、缓冲区清空、画面从黑屏重新起播，
                         * 每次抖动都换来一次肉眼可见的「缓冲中」。
                         * ExoPlayer 错误后本来就允许 prepare() 原地重试：
                         * 缓存还在、解码器还在，只是重新发一次被断掉的请求，
                         * 恢复通常在一两秒内，转圈甚至来不及显示。
                         */
                        val waitMs = 700L * attempt
                        DebugLog.log(
                            "直播播出画面后断流（${error.errorCodeName}），${waitMs}ms 后原地续拉（第 $attempt 次恢复，不重建会话）"
                        )
                        scope.launch(Dispatchers.Main) {
                            delay(waitMs)
                            if (released) return@launch
                            runCatching {
                                player.prepare()
                                player.playWhenReady = true
                            }.onFailure { e ->
                                DebugLog.log("原地续拉失败：${e.message}")
                            }
                        }
                    } else {
                        /*
                         * 同一路已经续拉两次还是断：这才值得把会话整个重建一次
                         * （可能有连接池里的坏连接、也可能是 HLS 清单过期）。
                         */
                        val waitMs = 1_500L
                        DebugLog.log(
                            "直播连续断流（${error.errorCodeName}），${waitMs}ms 后重建会话（第 $attempt 次恢复）"
                        )
                        val u = lastUrl
                        val s = lastStartMs
                        val h = lastHeaders
                        scope.launch {
                            delay(waitMs)
                            if (!released) beginPlay(u, s, true, h)
                        }
                    }
                    return
                }

                /*
                 * RTSP：UDP 收不到包就改走 TCP。
                 *
                 * 这是 RTSP 最典型的一种「握手全部成功、就是没画面」：SETUP 协商出来的是
                 * RTP over UDP，而路由/防火墙把服务器回流的那个 UDP 端口挡住了。
                 * 模块只会报一句读超时，用户完全无从判断，能做的只有换传输方式重来。
                 * 换过一次就记住（rtspForceTcp），后面所有台直接用 TCP，不再白等一轮。
                 */
                if (lastUrl.startsWith("rtsp://", ignoreCase = true) &&
                    !rtspForceTcp && !rtspTcpRetried
                ) {
                    rtspTcpRetried = true
                    rtspForceTcp = true
                    DebugLog.log("RTSP over UDP 没跑起来（${error.errorCodeName}），改用 RTP over TCP 重试")
                    startPlayback(lastUrl, lastStartMs, lastIsLive, false, lastHeaders)
                    return
                }

                // 格式猜错了：无后缀的直播地址既可能是裸流（TS/FLV）也可能是 HLS。
                // 起播前那次探测已经去掉（多出来的请求本身就会招来 503），所以这里靠重试兜底：
                // 换另一种方式再打一次，比直接甩一句「不是视频流」有用得多。
                val isFormatIssue =
                    error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
                            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
                            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED
                // 只对 http(s) 有意义：rtsp/rtp 是另一套取流方式，在 HLS/裸流之间来回换没有意义
                if (isFormatIssue && !formatRetried && lastUrl.startsWith("http", ignoreCase = true)) {
                    formatRetried = true
                    val flip = !lastHls
                    DebugLog.log(
                        "按 ${if (lastHls) "HLS" else "裸流"} 打不开（${error.errorCodeName}），" +
                                "换 ${if (flip) "HLS" else "裸流"} 再试一次"
                    )
                    startPlayback(lastUrl, lastStartMs, lastIsLive, flip, lastHeaders)
                    return
                }
                // 解码器初始化失败先自己重试：这台盒子换台太快时会出现
                // nativeWindowConnect(-22) / configure failed 0xffffffea，
                // 隔一会儿重来一次基本就能过，不用把黑屏丢给用户
                val isDecoderIssue =
                    error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED
                if (isDecoderIssue && decoderRetries < 3 && lastUrl.isNotBlank()) {
                    decoderRetries++
                    val attempt = decoderRetries
                    DebugLog.log("解码失败(${error.errorCodeName})，${400 * attempt}ms 后第 $attempt 次重试")
                    scope.launch {
                        delay(400L * attempt)
                        if (!released) beginPlay(lastUrl, lastStartMs, lastIsLive, lastHeaders)
                    }
                    return
                }
                // 重试三次还是起不来：多半是 Surface 已经被底层搞坏了，
                // 光重建播放会话没用，得让界面那边把视频视图重建一次（换一个 Surface）。
                if (isDecoderIssue && !surfaceResetRequested) {
                    surfaceResetRequested = true
                    DebugLog.log("解码连续失败，触发画面重建")
                    scope.launch(Dispatchers.Main) {
                        if (!released) onNeedSurfaceReset?.invoke()
                    }
                    return
                }
                val detail = error.message?.take(140).orEmpty()
                val friendly = friendlyError(error.errorCodeName)
                val msg = if (friendly != null) {
                    "播放失败：$friendly"
                } else {
                    "播放失败 ${error.errorCodeName}" + if (detail.isNotEmpty()) "：$detail" else ""
                }
                scope.launch(Dispatchers.Main) { if (!released) onError?.invoke(msg) }
            }
        })
    }

    /**
     * 把 ExoPlayer 的错误码翻译成人话。
     * 原始信息像 `ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED: Source error`，
     * 用户完全不知道发生了什么，也不知道该换频道还是换源。
     */
    private fun friendlyError(codeName: String): String? = when (codeName) {
        "ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED",
        "ERROR_CODE_PARSING_CONTAINER_MALFORMED" ->
            "这个频道返回的不是视频流（多半是频道已失效，服务器回了错误提示），换一个频道或换源试试"
        "ERROR_CODE_PARSING_MANIFEST_MALFORMED",
        "ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED" ->
            "播放列表格式不对，这个源可能已经失效了"
        "ERROR_CODE_IO_BAD_HTTP_STATUS" -> "服务器返回了错误状态码，频道可能已失效"
        "ERROR_CODE_IO_FILE_NOT_FOUND" -> "地址不存在（404），频道可能已下线"
        "ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT",
        "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED" -> "连不上这个地址，检查网络或换源"
        "ERROR_CODE_DECODER_INIT_FAILED",
        "ERROR_CODE_DECODING_FAILED" -> "本机解码不了这个视频编码（可能是 H.265/AV1），换一个频道试试"
        "ERROR_CODE_UNSUPPORTED_FORMAT" -> "不支持的音视频格式"
        // media3 把这个码用于「播放器内部抛了运行时异常」，文案只有 Unexpected runtime error，
        // 具体原因看日志里的「原因1/2…」和 at 行
        "ERROR_CODE_FAILED_RUNTIME_CHECK" ->
            "播放器内部出错（不是片源问题）。看日志浮层里的「播放失败」几行，那里有具体原因"
        else -> null
    }

    /*
     * 注意：这里**不能**再写一个 `fun getPlayer()`。
     * player 现在是委托属性，Kotlin 会自动生成 getPlayer()，两者 JVM 签名相同会直接编译失败。
     * 外部一律用 `controller.player`。
     */

    /**
     * 检查当前流里有没有「本机能解码」的音轨。
     * 直播源里大量频道是 MP2 / AC-3 音轨，机顶盒的 MediaCodec 往往不支持，
     * 表现为有画面没声音 —— 这时由内置的 FFmpeg 音频解码器补上。
     *
     * @return null 表示还没解析出轨道(继续等)；否则返回音轨支持情况
     */
    fun audioTrackInfo(): AudioTrackInfo? {
        val tracks = try {
            player.currentTracks
        } catch (e: Exception) {
            return null
        }
        if (tracks.groups.isEmpty()) return null
        val audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        if (audioGroups.isEmpty()) return null
        var mime: String? = null
        var supported = false
        for (g in audioGroups) {
            for (i in 0 until g.length) {
                val fmt = g.getTrackFormat(i)
                if (mime == null) mime = fmt.sampleMimeType ?: fmt.containerMimeType
                if (g.isTrackSupported(i)) supported = true
            }
        }
        return AudioTrackInfo(supported, mime)
    }

    /**
     * 给请求头补上默认的 `Accept-Language`（用户 2026-11-30 实测出来的）。
     *
     * ## 为什么需要
     *
     * 咖啡直播（`csp_KFZB`）的流走 `hello.ooo0ooo.top` → `play.aarray.cn`，
     * 这个 CDN 用**语言头**做防盗链。实测矩阵：
     *
     * | 请求头 | 结果 |
     * |---|---|
     * | 不带 Accept-Language | **404** |
     * | `Accept-Language: en-US,en;q=0.9` | **404** |
     * | `Accept-Language: zh-CN,zh;q=0.9` | **200 + 正常 m3u8** |
     *
     * UA 反而**完全无关**：ExoPlayer 默认 UA、`okhttp/4.12.0`、空 UA，
     * 只要带中文语言头都是 200。
     *
     * 而 ExoPlayer 默认不发这个头，所以我们这边一律 404 ——
     * 表现为「App 里线路看不了，官网/浏览器却能正常播」（浏览器天生带 zh-CN）。
     *
     * ## 为什么要做成全局默认
     *
     * 这类「按语言头放行」的 CDN 不是孤例（国内不少体育/直播源都这么干）。
     * 统一补一个中文语言头，成本为零、对正常源没有任何副作用 ——
     * 用户是中文用户，发 zh-CN 本来就是最合理的行为。
     *
     * 调用方自己给了 `Accept-Language` 就尊重它（`if (... !in it)` 判断大小写不敏感）。
     */
    private fun withLangHeader(headers: Map<String, String>): Map<String, String> {
        if (headers.keys.any { it.equals("Accept-Language", ignoreCase = true) }) return headers
        if (headers.isEmpty()) return mapOf("Accept-Language" to DEFAULT_ACCEPT_LANGUAGE)
        return HashMap(headers).apply { put("Accept-Language", DEFAULT_ACCEPT_LANGUAGE) }
    }

    private companion object {
        /** 中文语言头 —— 部分 CDN 靠它判断「是不是正常浏览器」（详见 [withLangHeader]） */
        const val DEFAULT_ACCEPT_LANGUAGE = "zh-CN,zh;q=0.9"
    }

    /**
     * @param isLive 直播流。为 true 时启用「live 播放速度微调」：
     *               缓冲偏低时自动放慢到 0.95 倍、追上来再回到 1.05 倍，
     *               用平滑的调速代替「停下来重新缓冲」——这是 VLC 比我们顺的关键差别之一。
     */
    fun play(
        url: String,
        startMs: Long = 0,
        isLive: Boolean = false,
        headers: Map<String, String> = emptyMap()
    ) {
        lastUrl = url
        lastStartMs = startMs
        lastIsLive = isLive
        lastHeaders = headers
        // 新的一路：重试阶梯从头开始
        sslRelaxed = false
        httpLadder = 0
        retryWithReferer = false
        useDalvikUa = false
        proxyUpstreamUrl = null
        upstreamTried = false
        decoderRetries = 0
        surfaceResetRequested = false
        formatRetried = false
        liveStallRetried = false
        http503Retried = false
        liveResumeRetries = 0
        lastLiveResumeAt = 0L
        stallSkipCount = 0
        lastStallSkipAt = 0L
        rtspTcpRetried = false
        swallowNextError = false
        beginPlay(url, startMs, isLive, headers)
    }

    /** 画面重建完之后，用原参数再放一次 */
    fun replayLast() {
        if (lastUrl.isBlank()) return
        decoderRetries = 0
        beginPlay(lastUrl, lastStartMs, lastIsLive, lastHeaders)
    }

    /**
     * 起播流程：先把上一路彻底停掉 → 探测地址类型 → 建 MediaSource。
     *
     * 中间那步「停掉 + 稍等」是给这台盒子(Amlogic/OMX)准备的：
     * 换台太快时新旧解码器会抢同一个 Surface，底层返回
     * `nativeWindowConnect -22` / `configure failed 0xffffffea`，
     * ExoPlayer 报 DECODER_INIT_FAILED，画面就永远黑着。
     */
    private fun beginPlay(
        url: String,
        startMs: Long,
        isLive: Boolean,
        headers: Map<String, String>
    ) {
        val target = safeUrl(url)
        /*
         * 本地代理地址（127.0.0.1:xxxx/m3u8?u=…）**照原样播，不抢着还原成直连**。
         *
         * 2.9.52 无条件改成直连，瓜子反而更放不了：它的 CDN 对直连请求回 403（CDN77 错误页），
         * 只有 jar 里那个本地代理（Java 发请求、忽略证书）才拉得到数据
         * （用户报告里 ffmpeg 走代理解出了 1920×1080）。
         * 所以先信代理，代理 10 秒没数据才回退直连 —— 见 [fallbackToUpstream]。
         */
        if (unwrapLocalProxy(url) != null) proxyUpstreamUrl = url

        // 每次起播留一条「起点」：出问题时能确认是哪个地址、什么模式、增强开没开，
        // 后面所有日志都夹在这条之后，时间线才不会串
        DebugLog.log(
            "起播 ${if (isLive) "直播" else "点播"} ${target.take(90)} " +
                    "起点=${startMs}ms"
        )
        // 切台可能很快，用序号丢弃过期的探测结果：否则上一台的 m3u8 探测回来会把新台顶掉
        /*
         * **注意：不要在这里重置重试阶梯。**
         *
         * 2.9.57 就是在这里把 httpLadder 清零的，结果每次「403 → 重试」都回到第 1 级，
         * 永远升不到 Dalvik UA / 放宽证书那一级（日志里只有「第 1 次重试」反复出现）。
         * 阶梯只在 [play] 入口重置 —— 那是「新的一集/新的一路」。
         */
        playToken++
        rtspStallReported = false
        val token = playToken
        // 直播把解析结果也记一笔：IPv6-only 的源出问题时，「解析出了什么、连的是哪个地址」
        // 是唯一能分清「连不上」和「连上了没数据」的线索
        if (isLive) MediaHttp.logAddresses(target)
        scope.launch {
            val hadSession = withContext(Dispatchers.Main) {
                val had = player.playbackState != Player.STATE_IDLE || player.mediaItemCount > 0
                if (had) {
                    player.stop()
                    player.clearMediaItems()
                }
                had
            }
            // 等播放器真的回到 IDLE：stop() 只是把释放动作排进播放线程，
            // 立刻 prepare 会让新解码器在旧的还没断开 Surface 时就去 configure，
            // 就是那条 nativeWindowConnect -22。连续换台最容易撞上。
            if (hadSession) {
                awaitIdle()
                delay(120)
            }

            /*
             * 直播不做「起播前探测」。
             *
             * 探测是多出来的一次 HTTP 请求，而不少直播源/防火墙对这件事非常敏感：
             * 同一个地址，播放器直接拉是正常的 TS 流，先用 Range 探一下就回
             * `HTTP 503 <!doctype html><title>503</title>Service`（宝塔/CF 那类拦截页）。
             * 以前探测结果被当成准入门槛，于是出现「别的 App 能放、这里说不是视频流」。
             *
             * 直播地址的形状也很好猜：带 .m3u8 就是 HLS，其余先当裸流（TS/FLV）交给播放器，
             * 猜错了 onPlayerError 里会自动换另一种再试一次。这样还省一次往返，换台更快。
             */
            // 点播：先确认这家站的证书。正常源只是多一次 HEAD（约几十毫秒），
            // 过期证书的源会被标进宽松名单，后面建数据源才用得上。
            if (!isLive) com.libretv.tv.data.TlsCompat.probeAndMark(target)
            val probe = if (isLive) {
                Probe(hls = target.contains(".m3u8", ignoreCase = true), url = target)
            } else {
                probe(target, headers)
            }
            if (token != playToken) return@launch
            /*
             * 直播：起播前顺手读一眼清单，量出「一片多长、窗口多长」。
             *
             * 这一步必须留在 IO 线程。真正建会话的 startPlayback 是在
             * `withContext(Dispatchers.Main)` 里面执行的，如果在那边联网，
             * Android 会直接抛 NetworkOnMainThreadException 把 App 崩掉 ——
             * 2.8.4 fix7 的闪退就是这么来的。这里读完塞进缓存，
             * 主线程那边只读缓存，绝不发请求。
             */
            if (isLive && probe.hls) warmHlsWindow(target, headers)
            withContext(Dispatchers.Main) {
                if (token == playToken && !released) {
                    if (probe.bad.isNotEmpty()) {
                        // 探测只是「提前判断 + 给句人话」，不能当准入闸门：
                        // 回 503 拦截页不代表播放器也拉不到，照常交给它试。
                        // 真打不开时 onPlayerError 会给同样直白的提示。
                        DebugLog.log("探测拿不准（${probe.bad.take(40)}），照常交给播放器试")
                    }
                    val playUrl = if (probe.bad.isNotEmpty()) target else probe.url
                    /*
                     * 兜一层异常：这段在主线程跑，以前是裸调 —— 里面任何一处抛出
                     * （典型的就是 NetworkOnMainThreadException）都会直接把进程崩掉，
                     * 用户只看到闪退，连一句「播放失败」都留不下。
                     * 播放链路出问题应该走 onError 提示换源，不该杀 App。
                     */
                    runCatching { startPlayback(playUrl, startMs, isLive, probe.hls, headers) }
                        .onFailure {
                            DebugLog.log("起播异常：${it.javaClass.simpleName} ${it.message}")
                            onError?.invoke("起播失败：${it.message ?: it.javaClass.simpleName}")
                        }
                }
            }
        }
    }

    /**
     * 等播放器真的回到 IDLE（最多等 800ms）。
     *
     * `stop()` 只是把释放动作投递到播放线程，返回时解码器可能还连着 Surface。
     * 这时候立刻 prepare 新流，新解码器 configure 就会拿到
     * `nativeWindowConnect -22`，表现为换台后一直黑屏、但退出去重进又能看。
     */
    private suspend fun awaitIdle(timeoutMs: Long = 800) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val idle = withContext(Dispatchers.Main) { player.playbackState == Player.STATE_IDLE }
            if (idle) return
            delay(40)
        }
    }


    /**
     * 从本地代理地址里还原上游地址：`http://127.0.0.1:15974/m3u8?u=<urlencoded>`。
     *
     * 只在确实指向本机回环、且带 `u=` 参数时还原；其余原样返回 null。
     */
    private fun unwrapLocalProxy(url: String): String? {
        val u = url.trim()
        if (!u.startsWith("http://", true)) return null
        val host = runCatching { java.net.URI(u).host }.getOrNull() ?: return null
        if (host != "127.0.0.1" && host != "localhost") return null
        val raw = u.substringAfter("u=", "")
        if (raw.isBlank()) return null
        val decoded = runCatching {
            java.net.URLDecoder.decode(raw.substringBefore('&'), "UTF-8")
        }.getOrNull() ?: return null
        return decoded.takeIf { it.startsWith("http", true) }
    }

    /** 真正建 MediaSource 并 prepare，必须在主线程调用 */
    private fun startPlayback(
        url: String,
        startMs: Long,
        isLive: Boolean,
        hls: Boolean,
        rawHeaders: Map<String, String>
    ) {
        /*
         * 站方给的 header 经常是空串（瓜子影视就是），而它的 m3u8 校验 Referer ——
         * 不带就是 403 Forbidden（实测直连返回 403）。这里统一补「同域 Referer + 浏览器 UA」，
         * 和蜂蜜的做法一致；站点自己给了 Referer 就尊重它。
         */
        val headers = runCatching {
            val h = rawHeaders.toMutableMap()
            if (h.keys.none { it.equals("User-Agent", true) }) {
                h["User-Agent"] = if (useDalvikUa) {
                    "Dalvik/2.1.0 (Linux; U; Android 13; ${android.os.Build.MODEL} Build/${android.os.Build.ID})"
                } else UA
            }
            /*
             * **不自动加 Referer。**
             *
             * 上一版给所有流都补了「同域 Referer」，结果瓜子那个 CDN 直接回 403
             * （日志：ERROR_CODE_IO_BAD_HTTP_STATUS + Response code: 403，缓冲 20 秒都是 0）。
             * Referer 只在 403 重试阶梯里逐个试，见 onPlayerError。
             */
            if (retryWithReferer && h.keys.none { it.equals("Referer", true) }) {
                val u = java.net.URI(url)
                val origin = "${u.scheme}://${u.host}"
                h["Referer"] = if (u.port > 0) "$origin:${u.port}/" else "$origin/"
            }
            h.toMap()
        }.getOrDefault(rawHeaders)
        val scheme = url.substringBefore("://", "").lowercase()
        if (scheme in UNSUPPORTED_SCHEMES) {
            // 这类协议 ExoPlayer 解不了，与其给一块黑屏，不如直接说清楚
            onError?.invoke("该频道用的是 $scheme 协议，本机播放器不支持")
            return
        }
        // 记下这一路是怎么打的：容器认不出来时要用另一种格式重试
        lastHls = hls

        // 必须在 prepare 前切换缓冲策略，否则整个媒体会话都会沿用上一套参数
        loadControl.liveMode = isLive

        /*
         * RTSP：直接用官方 media3-exoplayer-rtsp 的 RtspMediaSource。
         *
         * DESCRIBE/SETUP/PLAY 握手、RTP 收包、按序号重排、会话保活全在模块里，
         * 我们只管把地址交出去。它也不吃我们的 DataSource —— RTSP 的取流是
         * 会话协商出来的，不是一次 HTTP GET。
         *
         * 传输方式默认 RTP over UDP（延迟最低）；UDP 被防火墙放掉时，
         * onPlayerError 会自动切到 RTP over TCP 再放一次。
         */
        if (scheme == "rtsp") {
            playRtspChecked(url, isLive)
            return
        }

        val dataSourceFactory: DataSource.Factory = if (scheme == "rtp") {
            /*
             * 裸 RTP 组播（`rtp://239.x.x.x:端口`）。
             *
             * media3 没有公开的 RTP 数据源（rtsp 模块里那套是包内可见、且必须有 SDP），
             * 所以用自建的 RtpTsDataSource：按 RFC 3550 剥掉 RTP 头，
             * 吐纯 MPEG-TS 给 TsExtractor。
             */
            RtpTsDataSource.Factory(context)
        } else if (scheme == "udp") {
            // 运营商组播源（udp://@239.x.x.x:端口）走安卓自带的 UdpDataSource
            DefaultDataSource.Factory(context)
        } else if (isLive) {
            /*
             * 直播走自建的 OkHttp 连接池，不用 media3 的 DefaultHttpDataSource。
             *
             * 那个实现底下是 HttpURLConnection，连接池是**进程级全局**的，App 清不掉。
             * 遇到「连上但不回数据」的半死连接（IPTV 源很常见）就会被塞回池子，
             * 之后同域名的请求全都优先捡到它 —— 现象就是「一个频道卡住，后面所有频道全卡住，
             * 换台也没用，别的 App 却能放」。详见 MediaHttp 里的长注释。
             */
            // 明确要原始字节：直播流被 gzip 包一层的话，按字节定位/跳转全都会错位
            val props = HashMap<String, String>()
            props["Accept-Encoding"] = "identity"
            props.putAll(withLangHeader(headers))
            OkHttpDataSource.Factory(MediaHttp.clientFor(url))
                .setUserAgent(UA)
                .setDefaultRequestProperties(props)
        } else {
            /*
             * 普通点播照旧走 DefaultHttpDataSource —— 这条路一直是稳的，不动它。
             * 只有「证书确认有问题」的域名才换成 OkHttp + 宽松校验，
             * 否则那些源（巨量资源、暴风资源）在 App 里根本拉不到流。
             */
            if (com.libretv.tv.data.TlsCompat.isRelaxed(com.libretv.tv.data.TlsCompat.hostOf(url))) {
                OkHttpDataSource.Factory(MediaHttp.clientFor(url))
                    .setUserAgent(UA)
                    .setDefaultRequestProperties(withLangHeader(headers))
            } else {
                DefaultHttpDataSource.Factory()
                    .setUserAgent(UA)
                    .setAllowCrossProtocolRedirects(true)
                    .setConnectTimeoutMs(15_000)
                    .setReadTimeoutMs(20_000)
                    .setDefaultRequestProperties(withLangHeader(headers))
            }
        }

        val itemBuilder = MediaItem.Builder().setUri(url)
        if (isLive) {
            /*
             * 离直播边缘多远开始播 —— 这个值必须按源站的真实分片长度算，不能写死。
             *
             * 实测用户这几个面板（2026-11-14，同一个源，curl 抓的原样清单）：
             *
             *   CCTV2  面板：TARGETDURATION 5，每片 4.32 秒，清单里 5 片 → 窗口 21.6 秒
             *   另一个面板：TARGETDURATION 6，每片 5.0 秒，清单里 3 片 → 窗口 15 秒
             *
             * 分片本身很快（3.75MB / 0.5 秒，清单 47ms），所以「卡」不是带宽不够，
             * 是播放点摆错了位置：
             *  - 写 4 秒 → 正好骑在最新分片的接缝上，面板晚发一片就播空；
             *  - 写 10 秒 → 在 15 秒窗口的面板上直接顶到窗口口子，每刷一次清单
             *    就被挤出去（分片已被删除），ExoPlayer 只能报 404 / 落后窗口，然后缓冲。
             *
             * 正确的位置是「落后一个分片多一点」：既留出面板晚发的余量，
             * 又保证身后还有两三片在窗口里，不会被裁剪掉。
             */
            /*
             * 只读缓存，绝不在这里联网：本函数在主线程执行（beginPlay 的
             * withContext(Dispatchers.Main) 里调），联网会抛 NetworkOnMainThreadException。
             * 清单是 beginPlay 在 IO 线程里用 warmHlsWindow() 预先读好的；
             * 缓存没命中（比如 onPlayerError 里的重试路径）就退回 5 秒的稳妥值。
             */
            val hlsWindow = if (hls) hlsWindowCache[windowKey(url, headers)] else null
            val segMs = hlsWindow?.segDurMs ?: 0L
            val rawOffset = when {
                segMs > 0L -> (segMs * 6 / 5).coerceIn(3_000L, 8_000L)  // 一片 + 20%
                else -> 5_000L                                          // 拿不到清单时的稳妥值
            }
            /*
             * 再按窗口夹一次：偏移最多吃窗口的 40%。
             *
             * 遇到只留两片的短窗口（10 秒），一片+20% 的偏移就占到 60%，
             * 身后只剩不到一片，照样会被裁剪。夹到 40% 才能保证「往前有一片余量、
             * 往后有两片保险」。下限 2.5 秒 —— 再小就骑在接缝上了。
             */
            val windowCap = if (hlsWindow != null) hlsWindow.windowMs * 2 / 5 else Long.MAX_VALUE
            val targetOffset = minOf(rawOffset, windowCap).coerceAtLeast(2_500L)
            if (isLive && hlsWindow != null) {
                DebugLog.log(
                    "直播窗口 ${hlsWindow.windowMs}ms（${hlsWindow.segCount} 个分片、" +
                            "每片 ${hlsWindow.segDurMs}ms、清单声明 ${hlsWindow.targetDurMs}ms），" +
                            "目标偏移 ${targetOffset}ms"
                )
            }
            itemBuilder.setLiveConfiguration(
                MediaItem.LiveConfiguration.Builder()
                    .setTargetOffsetMs(targetOffset)
                    // 掉队后允许平滑追赶（0.92~1.08 倍，audio 有音高校正，听不出来）
                    .setMinPlaybackSpeed(0.92f)
                    .setMaxPlaybackSpeed(1.08f)
                    .build()
            )
        }
        val item = itemBuilder.build()

        val policies = if (isLive) liveRetryPolicy else retryPolicy
        val mediaSource = if (hls) {
            HlsMediaSource.Factory(dataSourceFactory)
                .setAllowChunklessPreparation(true)
                .setLoadErrorHandlingPolicy(policies)
                .createMediaSource(item)
        } else if (scheme == "rtp") {
            // RTP 里的载荷固定是 MPEG-TS：直接在构造时指定 TsExtractor，别让它去猜 mp4/flv
            ProgressiveMediaSource.Factory(dataSourceFactory, TsExtractor.FACTORY)
                .setLoadErrorHandlingPolicy(policies)
                .createMediaSource(item)
        } else {
            ProgressiveMediaSource.Factory(dataSourceFactory)
                .setLoadErrorHandlingPolicy(policies)
                .createMediaSource(item)
        }

        // 每一路都从头开始算：解码器重建次数、看门狗状态
        decoderInits = 0
        playStartedAt = SystemClock.elapsedRealtime()
        firstFrameRendered = false

        player.setMediaSource(mediaSource)
        player.prepare()
        // 续播：跳到上次播放的位置
        if (startMs > 3000) {
            player.seekTo(startMs)
        }
        player.playWhenReady = true

        if (isLive) {
            startLiveWatchdog(playToken, url, startMs, hls, headers)
        }
    }

    /**
     * RTSP 起播。
     *
     * 用官方模块的 RtspMediaSource，整条 RTSP 会话由它负责：
     * OPTIONS/DESCRIBE/SETUP/PLAY、RTP 收包、按序号重排、会话保活（GET_PARAMETER）。
     *
     * 两个和 IPTV 现场有关的取舍：
     *  - **默认 UDP**：局域网内延迟最低，和 VLC 默认一致；
     *  - 连接超时给到 8~12 秒：不少机顶盒走的是「服务器端逐个建会话」的老旧流媒体服务，
     *    握手比 HTTP 慢得多，给 3 秒会大面积误判成连不上。
     *
     * 认证（`rtsp://user:pass@ip/...`）也由模块从 URI 里取，不用额外处理。
     */
    private fun playRtsp(url: String, isLive: Boolean) {
        val factory = RtspMediaSource.Factory()
            .setUserAgent(UA)
            .setForceUseRtpTcp(rtspForceTcp)
            .setTimeoutMs(if (isLive) 8_000 else 12_000)
        val source = try {
            factory.createMediaSource(MediaItem.fromUri(url))
        } catch (e: Exception) {
            DebugLog.log("RTSP 地址解析失败：${e.message}")
            onError?.invoke("这个 RTSP 地址打不开：${url.take(60)}")
            return
        }
        // 每一路都从头开始算：解码器重建次数、看门狗状态
        decoderInits = 0
        playStartedAt = SystemClock.elapsedRealtime()
        firstFrameRendered = false
        player.setMediaSource(source)
        player.prepare()
        player.playWhenReady = true
    }

    /**
     * RTSP 起播前先探一次目标端口。
     *
     * media3 的 RtspClient 在 socket connect 时**没有设连接超时**，目标主机整个不可达
     * （典型例子：早就下线的 wowzaec2demo.streamlock.net）时，SYN 会一直重发到系统级
     * TCP 超时 —— 机顶盒上能挂一两分钟。这段时间界面只有一块黑屏，一句提示都没有，
     * 用户只会以为「播放器坏了」。
     *
     * 所以先用 3.5 秒的 TCP connect 探一下：不通就直接说清楚，通了再交给播放器。
     */
    private fun playRtspChecked(url: String, isLive: Boolean) {
        val token = playToken
        val addr = rtspHostPort(url)
        scope.launch {
            if (addr != null) {
                val key = addr.first + ":" + addr.second
                val ok = rtspProbeOk.contains(key) || tcpReachable(addr.first, addr.second, 3_500)
                if (ok) rtspProbeOk.add(key)
                if (released || token != playToken) return@launch
                if (!ok) {
                    DebugLog.log("RTSP ${addr.first}:${addr.second} 3.5 秒内 TCP 连不上，直接给提示（不让播放器干等）")
                    withContext(Dispatchers.Main) {
                        if (!released && token == playToken) {
                            onError?.invoke(
                                "RTSP 服务器连不上（${addr.first}:${addr.second}）：" +
                                        "地址可能已经失效，或者运营商把这个端口封了"
                            )
                        }
                    }
                    return@launch
                }
            }
            withContext(Dispatchers.Main) {
                if (released || token != playToken) return@withContext
                playRtsp(url, isLive)
                startRtspWatchdog(token, isLive)
            }
        }
    }

    /**
     * 从 `rtsp://user:pass@host:554/xxx` 里取 host 和端口，没写端口就是 554。
     *
     * 优先交给 URI 解析（能正确处理 IPv6 的 `[::1]` 和转义），
     * 地址里带中文/空格时 URI 会抛异常，退回手工切。
     */
    private fun rtspHostPort(url: String): Pair<String, Int>? {
        try {
            val uri = java.net.URI(url)
            val h = uri.host
            if (!h.isNullOrBlank()) {
                return h to (if (uri.port > 0) uri.port else 554)
            }
        } catch (_: Exception) {
            // 交给下面的手工解析
        }
        return runCatching {
            val authority = url.substringAfter("://").substringBefore("/").substringAfter("@")
            val h = authority.substringBefore(":").substringBefore("?").trim()
            val p = authority.substringAfter(":", "").substringBefore("?").substringBefore("/")
                .toIntOrNull() ?: 554
            if (h.isBlank()) null else h to p
        }.getOrNull()
    }

    /** 带超时的 TCP 连接探测：只判断端口能不能握手，不发任何应用层数据 */
    private fun tcpReachable(host: String, port: Int, timeoutMs: Int): Boolean = try {
        java.net.Socket().use { s ->
            s.connect(java.net.InetSocketAddress(host, port), timeoutMs)
            true
        }
    } catch (_: Exception) {
        false
    }

    /**
     * RTSP 看门狗：端口通、握手也通，但一直没画面。
     *
     * 和 HTTP 直播那套看门狗分开写 —— 那套靠 bufferedPosition 判断，
     * RTSP 是 RTP 收包，这个值在保活流上不可靠。这里只看一件事：
     * 到点了有没有出过第一帧。UDP 收不到包时媒体层自己会报读超时、
     * 走 onPlayerError 切 TCP，所以这里只兜「连上了但没数据」这一种。
     */
    private fun startRtspWatchdog(token: Int, isLive: Boolean) {
        val budget = if (isLive) 10_000L else 14_000L
        scope.launch(Dispatchers.Main) {
            delay(budget)
            if (released || token != playToken) return@launch
            if (firstFrameRendered || rtspStallReported) return@launch
            val st = lastPlaybackState
            // READY 但没建视频解码器：多半是纯音频流（广播），别冤枉它
            if (st == Player.STATE_READY && videoDecoder.isBlank()) return@launch
            rtspStallReported = true
            DebugLog.log(
                "RTSP ${budget / 1000} 秒没画面（状态=$st、" +
                        "解码器=${videoDecoder.ifBlank { "没起来" }}、" +
                        "传输=${if (rtspForceTcp) "TCP" else "UDP"}）"
            )
            onError?.invoke(
                "RTSP 连上了但收不到视频流（${budget / 1000} 秒没画面）。" +
                        "UDP 被挡时重试一次会自动改走 TCP；还不行就换源"
            )
        }
    }

    /**
     * 直播起播看门狗，分两段。
     *
     * **第一段 7 秒：一个字节都没收到。**
     * 这类「组播转单播」面板（响应头带 `R2H-Upstream-*`）是按会话分配上游通道的。
     * 通道被占满时它不会立刻拒绝，而是把 TCP 接下来、然后什么都不给 —— 表现就是
     * 状态停在 BUFFERING、解码器建不出来、缓冲 0、一条错误都没有。
     * 这时候干等 15 秒纯属浪费用户时间，不如清池重开一次。
     *
     * **第二段 15 秒：数据在走，但画面不来。**（半死连接 / 解码器卡住）
     *
     * 为什么直播需要它（点播有、直播以前没有）：
     * 直播的失败方式很阴 —— 播放器不报错，就那么停在 BUFFERING。因为一次加载失败
     * 要等 15 秒读超时才抛，再乘上重试次数，日志里能安静两分钟以上。用户看到的是
     * 「一直转圈、没有任何提示」，于是切下一个台，下一个台又踩着同样的坑。
     *
     * 而这类「连上了但不给数据」的连接会被复用到后续请求上，于是出现用户反馈的
     * 「前面几个台正常，一个台放不出来之后全废了」。所以这里不是简单重试，
     * 而是先 [MediaHttp.dropAll] 把连接池清干净，再重开一路 —— 连接是新的，
     * 也就不会捡到那条半死的。
     *
     * 每一路（每次进台/换线路）只自动重来一次，第二次还不出来就明确告诉用户，
     * 不再无限转圈。
     */
    /**
     * 「缓冲中」提示去抖：短暂 BUFFERING 不给用户看。
     *
     * 分片边界上那一两百毫秒的空窗是正常的，播放器自己马上就补上了；
     * 但界面把它画成整屏「缓冲中...」，用户的心跳就跟着变成「一直在卡」。
     */
    private fun syncUiBuffering(buffering: Boolean) {
        if (!buffering) {
            uiBufferingJob?.cancel()
            uiBufferingJob = null
            if (uiBuffering) uiBuffering = false
            return
        }
        if (uiBuffering || uiBufferingJob != null) return
        uiBufferingJob = scope.launch {
            delay(600)
            if (lastPlaybackState == Player.STATE_BUFFERING) uiBuffering = true
            uiBufferingJob = null
        }
    }

    private fun startLiveWatchdog(
        token: Int,
        url: String,
        startMs: Long,
        hls: Boolean,
        headers: Map<String, String>
    ) {
        scope.launch(Dispatchers.Main) {
            // ===== 第一段：7 秒一个字节都没收到 =====
            delay(7_000)
            if (released || token != playToken) return@launch
            if (firstFrameRendered) return@launch
            val buffered0 = runCatching { player.bufferedPosition }.getOrDefault(0L)
            val noDataAtAll = videoDecoder.isBlank() &&
                    buffered0 <= 0L &&
                    lastPlaybackState != Player.STATE_READY
            if (noDataAtAll) {
                DebugLog.log(
                    "直播 7 秒一个字节都没收到（状态=$lastPlaybackState、解码器=没起来）：" +
                            "多半是被面板排队/限流，清连接池重开一路"
                )
                // 不论这次是「重开一路」还是「已经重试过、直接报错」，这一轮看门狗就到此为止，
                // 别让下面那段再报一次同样的错
                retryLiveConnection(url, startMs, hls, headers, "7 秒没有数据")
                return@launch
            }

            // ===== 第二段：总共 15 秒还没画面 =====
            delay(8_000)
            if (released || token != playToken) return@launch
            if (firstFrameRendered) return@launch
            // 已经 READY 但压根没建过视频解码器：多半是纯音频频道（广播），别冤枉它
            if (lastPlaybackState == Player.STATE_READY && videoDecoder.isBlank()) return@launch
            val buffered = runCatching { player.bufferedPosition }.getOrDefault(0L)
            val decoder = videoDecoder.ifBlank { "没起来" }
            DebugLog.log(
                "直播 15 秒没画面（状态=$lastPlaybackState、已缓冲 ${buffered}ms、" +
                        "解码器=$decoder、重试过=${liveStallRetried}）：连接多半是半死的"
            )
            retryLiveConnection(url, startMs, hls, headers, "15 秒没有画面")
        }
    }

    /**
     * 直播「卡住了就跳过」的兜底（学 VLC 的做法）。
     *
     * VLC 在这类 IPTV 上几乎不卡，不是它网络好，而是它的容错哲学不同：
     * 某一个分片取慢了、清单还没刷出新分片，它就继续往下一个可用分片走，
     * 顶多丢一两秒画面，绝不把「转圈」摆给用户看。
     *
     * ExoPlayer 是反过来：它必须按时间轴连续推进，卡在哪里就停在 BUFFERING 等，
     * 等不到就一直转圈。所以这里补一层：缓冲超过 2.5 秒、并且这段时间
     * 一个字节的新数据都没进来，就认定「这个分片/这次清单刷新没救了」，
     * 直接跳到直播窗口的默认位置（最新那几个分片）重新开拉 —— 丢一两秒画面，
     * 换掉十几秒转圈。
     *
     * 限量：每路最多 2 次、两次之间至少隔 8 秒。网络真断了的话跳也没用，
     * 别让它自己跟自己较劲（那种情况交给 onPlayerError 的续拉/换线）。
     */
    private fun startLiveStallSkip(token: Int) {
        if (!lastIsLive) return
        val bufferedAtStall = runCatching { player.bufferedPosition }.getOrDefault(0L)
        scope.launch(Dispatchers.Main) {
            delay(2_500)
            if (released || token != playToken) return@launch
            if (player.playbackState != Player.STATE_BUFFERING) return@launch
            val nowBuffered = runCatching { player.bufferedPosition }.getOrDefault(0L)
            // 有新数据在进来：播放器自己能缓过来，别插手
            if (nowBuffered > bufferedAtStall + 500L) return@launch
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastStallSkipAt < 8_000L || stallSkipCount >= 2) return@launch
            stallSkipCount++
            lastStallSkipAt = now
            DebugLog.log(
                "直播缓冲 2.5 秒没有新数据（第 $stallSkipCount 次），跳过卡住的位置，" +
                        "直接跳到窗口最新处重新拉"
            )
            runCatching {
                player.seekToDefaultPosition()
                player.prepare()
                player.playWhenReady = true
            }.onFailure { DebugLog.log("跳过失败：${it.message}") }
        }
    }

    /**
     * 直播清单的「窗口画像」：一片多长、总共几片。
     *
     * 只用来算直播偏移和起播位置，不参与播放本身。
     */
    private data class HlsWindow(
        val targetDurMs: Long,
        val segDurMs: Long,
        val segCount: Int
    ) {
        val windowMs: Long get() = segDurMs * segCount
    }

    /** 同一个地址的窗口画像缓存：换台来回切时不用每次都读一遍清单 */
    private val hlsWindowCache = ConcurrentHashMap<String, HlsWindow>()

    /**
     * 在 IO 线程预热窗口画像（起播前调用），顺便把量出来的结果写进日志。
     *
     * 只在 beginPlay 的 IO 段调用。主线程那边（startPlayback）一律只读缓存。
     */
    private fun warmHlsWindow(url: String, headers: Map<String, String>) {
        val w = inspectHlsWindow(url, headers) ?: return
        DebugLog.log(
            "直播清单画像：${w.segCount} 个分片、每片 ${w.segDurMs}ms、" +
                    "窗口 ${w.windowMs}ms、清单声明 ${w.targetDurMs}ms"
        )
    }

    /** 缓存键：同一个地址 + 同一套请求头算一份画像 */
    private fun windowKey(url: String, headers: Map<String, String>): String =
        if (headers.isEmpty()) url else "$url|${headers.hashCode()}"

    /**
     * 读一次直播 m3u8，算出分片长度和窗口长度。
     *
     * 为什么要读：这类面板的窗口小得离谱（实测 15 秒、21.6 秒），
     * 直播偏移必须落在「离边缘一个分片左右」，写死 4 秒会骑在接缝上、
     * 写死 10 秒会顶到窗口口子上 —— 两种都会周期性缓冲。分片长度只能从清单里读。
     *
     * **只能在 IO 线程调用**：里面是阻塞式 HTTP。主线程调用会抛
     * NetworkOnMainThreadException（Android 系统的硬限制，不是 catch 得住的普通异常）。
     *
     * 失败一律返回 null（拿不到就退回 5 秒的稳妥值），绝不因为探测失败影响起播。
     */
    private fun inspectHlsWindow(url: String, headers: Map<String, String>): HlsWindow? {
        val key = windowKey(url, headers)
        hlsWindowCache[key]?.let { return it }
        return try {
            val req = Request.Builder()
                .url(url)
                .header("Accept-Encoding", "identity")
                .apply { headers.forEach { (k, v) -> header(k, v) } }
                .build()
            MediaHttp.quickClient().newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                // 清单都很小，判个 64KB 上限就够，别让谁拿个大文件拖住起播
                val text = resp.peekBody(64 * 1024).string()
                parseHlsWindow(text)?.also { hlsWindowCache[key] = it }
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 从 m3u8 文本里解析出分片长度。
     *
     * 多码率主清单（带 `#EXT-X-STREAM-INF`）不处理：真正的分片在子清单里，
     * 再请求一层不值得，直接退回默认偏移。
     */
    private fun parseHlsWindow(text: String): HlsWindow? {
        if (!text.contains("#EXTM3U", ignoreCase = true)) return null
        if (text.contains("#EXT-X-STREAM-INF", ignoreCase = true)) return null
        var targetMs = 0L
        var sum = 0L
        var count = 0
        text.lineSequence().forEach { raw ->
            val line = raw.trim()
            when {
                line.startsWith("#EXT-X-TARGETDURATION:", true) ->
                    targetMs = line.substringAfter(':').trim().toDoubleOrNull()
                        ?.let { (it * 1000).toLong() } ?: targetMs

                line.startsWith("#EXTINF:", true) -> {
                    val d = line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull()
                    if (d != null && d > 0) {
                        sum += (d * 1000).toLong()
                        count++
                    }
                }
            }
        }
        if (count == 0 || sum <= 0) return null
        return HlsWindow(targetDurMs = targetMs, segDurMs = sum / count, segCount = count)
    }

    /**
     * 掐掉当前连接并在同一地址重开一路。
     *
     * @return true 表示已发起重开（调用方应当结束自己这轮看门狗）
     */
    private fun retryLiveConnection(
        url: String,
        startMs: Long,
        hls: Boolean,
        headers: Map<String, String>,
        reason: String
    ): Boolean {
        MediaHttp.dropAll("直播$reason")
        if (liveStallRetried) {
            // 两次都这样，就不再自己跟自己较劲了
            DebugLog.log("重开一路后依然没画面，停止自动重试")
            onError?.invoke("该频道一直没有画面（可左右键换一路源，或换个直播源试试）")
            return false
        }
        liveStallRetried = true
        // 掐连接会让正在飞的那个请求抛一个「连接被取消」，那不是真的播放失败，
        // 别让它跑去错误处理里再弹一句「播放失败」，白白吓用户一跳
        swallowNextError = true
        DebugLog.log("清完连接池，同一地址重开一路")
        startPlayback(url, startMs, true, hls, headers)
        // 万一这次取消是「安静」结束的（压根没走错误回调），5 秒后把标志收回来，
        // 别让它把后面真正的报错也吃掉
        scope.launch(Dispatchers.Main) {
            delay(5_000)
            swallowNextError = false
        }
        return true
    }

    /**
     * 判断地址是不是 HLS 播放列表，同时把 302 之后的真实地址取回来。
     *
     * 不能只看扩展名：运营商/咪咕这类中转口经常是 `http://ip:端口/数字` 这种没有后缀的地址，
     * 302 之后才是 m3u8。以前按 URL 里有没有 "m3u8" 字样判断，这类源全被当成裸流交给
     * ProgressiveMediaSource 解析，现象就是「测速正常、播放黑屏、别的 app 能放」。
     *
     * 另外 m3u8 里的分片是相对路径（`01.m3u8?...`），基准必须是**跳转后**的地址，
     * 否则分片会被拼到中转服务器上去，一样黑屏。所以这里把最终地址一起带回去。
     */
    private fun probe(url: String, headers: Map<String, String> = emptyMap()): Probe {
        val lower = url.lowercase()
        // 只有 http(s) 才需要抓包判断；udp 组播、rtsp 之类的直接按裸流交给对应数据源
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return Probe(false, url)
        }
        if (lower.contains(".m3u8") || lower.endsWith(".m3u") || lower.contains(".m3u?")) {
            return Probe(true, url)
        }
        // 请求头不同结果可能不同（有的源认 Referer），缓存 key 要带上
        val key = if (headers.isEmpty()) url else "$url|${headers.hashCode()}"
        probeCache[key]?.let { return it }

        var result = sniff(url, headers)
        // 有些采集站给的是网页播放页（/share/xxx），页面里其实藏着真地址：
        // 挖出来再探一次，能播就用，省得直接判死
        if (result.bad.isNotEmpty()) {
            val inner = extractShareStream(url, headers)
            if (inner != null) {
                val retry = sniff(inner, headers)
                if (retry.bad.isEmpty()) {
                    DebugLog.log("网页播放页解析成功：${inner.take(80)}")
                    result = retry
                }
            }
        }
        probeCache[key] = result
        return result
    }

    /**
     * 从网页播放页里挖出真实视频地址。
     *
     * 这套 ckplayer/DPlayer 的分享页里会有一行 `var main = "\/20250407\/xxx\/index.m3u8?sign=..."`，
     * 把 `\/` 还原成 `/` 再补上站点前缀就是真地址。
     * 只在 `/share/` 这种明确的播放页上尝试，避免把普通错误页也拿去解析。
     */
    private fun extractShareStream(url: String, headers: Map<String, String>): String? {
        if (!url.contains("/share/")) return null
        return try {
            val builder = Request.Builder()
                .url(url)
                .header("User-Agent", UA)
            headers.forEach { (k, v) -> if (k.isNotEmpty()) builder.header(k, v) }
            val html = sniffClient.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                resp.body?.string().orEmpty()
            }
            val match = Regex("var\\s+main\\s*=\\s*\"([^\"]+)\"").find(html) ?: return null
            val raw = match.groupValues[1].replace("\\/", "/").trim()
            if (raw.isEmpty()) return null
            if (raw.startsWith("http")) {
                raw
            } else {
                val origin = url.substringBefore("/share/")
                origin + (if (raw.startsWith("/")) raw else "/$raw")
            }
        } catch (_: Exception) {
            null
        }
    }

    /** 只读开头 2KB 判断是不是 m3u8；读不到就按裸流、原地址处理，和以前行为一致 */
    private fun sniff(url: String, headers: Map<String, String> = emptyMap()): Probe {
        return try {
            val reqBuilder = Request.Builder()
                .url(url)
                .header("User-Agent", UA)
                .header("Range", "bytes=0-2047")
            // 探测必须和播放用同一套请求头，否则带 Referer/UA 限制的源会被误判成失效
            headers.forEach { (k, v) -> if (k.isNotEmpty()) reqBuilder.header(k, v) }
            val req = reqBuilder.build()
            sniffClient.newCall(req).execute().use { resp ->
                val effective = resp.request.url.toString()
                val ct = resp.header("Content-Type").orEmpty().lowercase()
                if (ct.contains("mpegurl")) return Probe(true, effective)
                val buf = ByteArray(512)
                val ins = (resp.body ?: return Probe(false, effective, "服务器没有任何响应"))
                    .byteStream()
                var read = 0
                while (read < buf.size) {
                    val n = ins.read(buf, read, buf.size - read)
                    if (n <= 0) break
                    read += n
                }
                if (read <= 0) return Probe(false, effective, "服务器没有返回数据")

                // 1) HLS：前面可能有 BOM/空行
                val text = String(buf, 0, read, Charsets.UTF_8)
                    .trimStart('\uFEFF', ' ', '\r', '\n', '\t')
                if (text.startsWith("#EXTM3U")) return Probe(true, effective)

                // 2) 认识容器头就按裸流播
                if (looksLikeMedia(buf, read)) return Probe(false, effective)

                // 3) 其余的按「不是视频流」处理，把服务器回的内容摘要带给用户
                val snippet = text.replace(Regex("\\s+"), " ").trim().take(40)
                Probe(false, effective, snippet.ifBlank { "无法识别的响应内容" })
            }
        } catch (e: Exception) {
            Probe(false, url)
        }
    }

    /** 常见容器/裸流的开头魔数，认得出来就说明至少是个媒体流 */
    private fun looksLikeMedia(buf: ByteArray, len: Int): Boolean {
        if (len <= 0) return false
        // TS 裸流：每个包以 0x47 开头
        if (buf[0] == 0x47.toByte()) return true
        // MPEG-PS / PES：00 00 01
        if (len >= 3 && buf[0] == 0.toByte() && buf[1] == 0.toByte() && buf[2] == 1.toByte()) return true
        if (len >= 4) {
            val head = String(buf, 0, 4, Charsets.ISO_8859_1)
            if (head.startsWith("FLV") || head == "OggS" || head == "RIFF" || head.startsWith("ID3")) {
                return true
            }
        }
        // MP4 / MOV：偏移 4 开始是 ftyp
        if (len >= 8 && String(buf, 4, 4, Charsets.ISO_8859_1) == "ftyp") return true
        return false
    }


    /** 异常链里是否有 SSL/证书类失败 */
    private fun isSslError(error: Throwable?): Boolean {
        var e: Throwable? = error
        var depth = 0
        while (e != null && depth++ < 8) {
            val n = e.javaClass.name
            if (n.contains("SSLHandshakeException") || n.contains("SSLPeerUnverifiedException") ||
                n.contains("CertificateException") || n.contains("CertPathValidatorException")
            ) return true
            e = e.cause
        }
        return false
    }


    /**
     * 本地代理地址一直没数据时，换回上游直连再试一次。
     *
     * 只有当前这一路确实是 `127.0.0.1` 代理、且没试过直连时才动作。
     */
    fun fallbackToUpstream(): Boolean {
        val proxyUrl = proxyUpstreamUrl ?: return false
        if (upstreamTried) return false
        upstreamTried = true
        val upstream = unwrapLocalProxy(proxyUrl) ?: return false
        com.libretv.tv.data.TlsCompat.markBroken(com.libretv.tv.data.TlsCompat.hostOf(upstream))
        DebugLog.log("本地代理 10 秒没数据，改直连上游重试：${upstream.take(70)}")
        beginPlay(upstream, 0L, lastIsLive, lastHeaders)
        return true
    }

    fun stop() {
        /*
         * 排查用：用户遇到「没报错、直接 IDLE」，说明有谁调了 stop()。
         * 把调用栈打出来（只取前几帧，别把日志刷满）。
         */
        if (player.playbackState != androidx.media3.common.Player.STATE_IDLE) {
            val frames = Throwable().stackTrace
                .filter { it.className.startsWith("com.libretv") }
                .take(4)
                .joinToString(" <- ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
            DebugLog.log("停止播放，调用方：$frames")
        }
        playToken++   // 让还在路上的探测结果失效
        player.stop()
        // 退出直播时主动把那一路的连接掐掉。
        //
        // 这类面板按**会话**分配上游通道，连接挂在那边不放，下一个台就得排队
        // （表现就是「换台以后一直没数据」，我们自己的客户端却看不出问题）。
        // stop() 虽然也会关 DataSource，但那是在加载线程上异步发生的，
        // 手动补一刀能保证 Socket 立刻关掉。
        if (lastIsLive && !released) MediaHttp.dropAll("退出直播")
    }

    fun release() {
        released = true
        playToken++
        scope.cancel()
        player.release()
    }
}

/**
 * 只保留非硬件加速的解码器。
 * 某些老盒子/电视的 H.265 硬解会花屏、绿屏或音画不同步，切到软解能救；
 * 万一设备一个软解都不报，退回全部，免得直接黑屏。
 */
private val SOFTWARE_ONLY_SELECTOR = MediaCodecSelector { mimeType, requiresSecure, requiresTunneling ->
    val all = MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, requiresSecure, requiresTunneling)
    val software = all.filter { isSoftwareCodec(it.name) }
    if (software.isNotEmpty()) software else all
}

/**
 * 判断解码器是不是系统自带的软件实现。
 * media3 1.2.1 的 MediaCodecInfo 还没有 isHardwareAccelerated，只能看名字：
 * Google 的软解器一律以 `OMX.google.` 或 `c2.android.` 开头。
 */
private fun isSoftwareCodec(name: String): Boolean =
    name.startsWith("OMX.google.", ignoreCase = true) ||
            name.startsWith("c2.android.", ignoreCase = true)

/**
 * 只给音频挂 FFmpeg 扩展的渲染器工厂。
 *
 * **刻意不启用 NextLib 的 FfmpegVideoRenderer**。它用 `ANativeWindow_lock` 往 Surface 上画帧，
 * 第一次 lock 就会把该 Surface 的 BufferQueue 以 `NATIVE_WINDOW_API_CPU` 的身份连上，
 * 而释放解码器时只 `ANativeWindow_release`，不做 `native_window_api_disconnect`。
 * 于是这个 Surface 永久处于「CPU 已连接」状态，之后再让硬件解码器去连它必然被拒：
 *
 *   BufferQueueProducer: connect: already connected
 *   SurfaceUtils: Failed to connect to surface, err -22
 *   MediaCodec: nativeWindowConnect returned an error: Invalid argument (-22)
 *   MediaCodec: configure failed with err 0xffffffea
 *   MediaCodecRenderer: Failed to initialize decoder: OMX.amlogic.avc.decoder.awesome
 *
 * 现象就是「连续换台后某个频道黑屏，退出重进/从频道列表再进又能看」——因为 Surface 被重建了。
 * 参考 nextlib#190 与 androidx/media#1802。视频一律交给系统 MediaCodec，绝不走 FFmpeg 视频渲染。
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class AudioOnlyFFmpegFactory(context: Context) : DefaultRenderersFactory(context) {

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>
    ) {
        super.buildAudioRenderers(
            context,
            extensionRendererMode,
            mediaCodecSelector,
            enableDecoderFallback,
            audioSink,
            eventHandler,
            eventListener,
            out
        )
        if (extensionRendererMode == DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF) return

        val index = if (extensionRendererMode == DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER) {
            out.size - 1
        } else {
            out.size
        }
        try {
            out.add(index, FfmpegAudioRenderer(eventHandler, eventListener, audioSink))
            DebugLog.log("FFmpeg 音频解码器已挂载")
        } catch (e: Exception) {
            // 挂不上也不影响硬件能解的音频，别让整个播放器起不来
            DebugLog.log("FFmpeg 音频扩展加载失败：${e.message}")
        }
    }
}
