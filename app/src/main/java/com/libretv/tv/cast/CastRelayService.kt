package com.libretv.tv.cast

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.libretv.tv.MainActivity
import com.libretv.tv.R
import com.libretv.tv.data.DebugLog

/**
 * 投屏中转的前台服务：只为一件事而存在 —— 让 [MediaRelay] 在手机锁屏 / 退到后台时活下去。
 *
 * 为什么必须有它：投屏时电视是去拉**手机**的地址，中转进程一被系统回收，
 * 电视那头立刻断流，表现就是「投屏十几秒后电视自己退出了」。
 * 普通后台服务和 Activity 同一条命，锁屏一会儿就被清；只有前台服务带常驻通知，
 * 系统才会把它当"用户正在用的东西"对待。
 *
 * 不持有 CPU 唤醒锁。视频流本身会持续唤醒 CPU 取包，再加一把 wakelock
 * 只会让息屏耗电翻倍；真正需要锁的是 WiFi —— 不少机型息屏后会进省电模式
 * 降速率甚至断连，所以这里单独持一把高性能 WifiLock。
 */
class CastRelayService : Service() {

    private var wifiLock: WifiManager.WifiLock? = null

    /** 是否走手机中转：决定副标题要不要提醒"别断网" */
    private var relayed = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: "(空)"
        val fromNotification = intent?.action == ACTION_STOP_USER
        DebugLog.d(TAG) { "服务收到指令 $action${if (fromNotification) "（通知栏）" else ""}" }
        when (intent?.action) {
            ACTION_START -> {
                // 服务可能比控制器先起来（进程被回收后系统补一个），
                // 拿不到 headers 也要把服务撑起来，至少现有中转不会被打断
                val headers = readHeaders(intent)
                runCatching { MediaRelay.shared(this).ensureStarted(headers) }
                acquireWifi()
                relayed = intent.getBooleanExtra(EXTRA_RELAY, false)
                DebugLog.log(TAG, "前台服务启动：${intent.getStringExtra(EXTRA_DEVICE).orEmpty()}，${if (relayed) "中转模式" else "直连模式"}")
                show(intent.getStringExtra(EXTRA_TITLE).orEmpty(), intent.getStringExtra(EXTRA_DEVICE).orEmpty())
            }

            ACTION_UPDATE -> {
                if (intent.hasExtra(EXTRA_RELAY)) relayed = intent.getBooleanExtra(EXTRA_RELAY, false)
                show(intent.getStringExtra(EXTRA_TITLE).orEmpty(), intent.getStringExtra(EXTRA_DEVICE).orEmpty())
            }

            ACTION_STOP_USER -> {
                // 用户在通知栏点了「停止投屏」：交给控制器去停电视、把界面状态收回来，
                // 只 stopSelf 的话电视那头会一直放着，手机上却找不到入口停了
                runCatching { onUserStop?.invoke() }
                shutdown()
            }

            // 没有 action 说明是异常来源（比如系统按 sticky 规则补了个空 intent）。
            // 这种时候不能什么都不做：如果这次是 startForegroundService 拉起的，
            // 5 秒内不 startForeground 会直接 ANR，所以立刻收摊。
            else -> shutdown()
        }
        // 不粘性：重启后没有投屏上下文，恢复一个空服务只会留个假的"正在投屏"通知
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        DebugLog.d(TAG) { "服务销毁（中转是否还活着由控制器决定，这里不动它）" }
        releaseWifi()
        stopForegroundCompat()
        /*
         * 这里故意不停中转。
         *
         * 服务的职责只有"保活 + 通知"，中转的生死归 CastController 管。
         * 如果在 onDestroy 里 stop()，换设备/换集时会撞上一个竞态：
         * 旧服务刚被 stopSelf，新一次投屏已经 ensureStarted 起好了中转，
         * 旧服务的 onDestroy 晚一步执行，正好把新的那个关掉 —— 表现是
         * "投第二部片子直接黑屏，重投一次又好了"。
         */
        super.onDestroy()
    }

    // ---- 通知 ----

    private fun show(title: String, deviceName: String) {
        // 13+ 没有通知权限时 startForeground 不抛异常，但通知不显示 ——
        // 用户只会觉得"投屏没起来"，日志里必须留一句
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            DebugLog.log(TAG, "没有通知权限：服务照常运行，但通知栏看不到投屏通知")
        }
        val n = build(title, deviceName)
        // 31+ 如果 App 已经在后台，startForeground 会抛 ForegroundServiceStartNotAllowedException。
        // 兜住它：投屏本身不受影响（中转就在同进程里，锁屏后系统才可能回收），
        // 但一个没接住的异常会把整个进程带崩
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFY_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIFY_ID, n)
            }
        }.onFailure {
            DebugLog.log(TAG, "startForeground 失败：${it.javaClass.simpleName} ${it.message}")
        }
    }

    private fun build(title: String, deviceName: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            pendingFlags()
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, CastRelayService::class.java).setAction(ACTION_STOP_USER),
            pendingFlags()
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_cast_notify)
            .setContentTitle(title.ifBlank { "正在投屏" })
            .setContentText(
                when {
                    deviceName.isBlank() -> "手机正在转发视频流，请勿断开网络"
                    relayed -> "正在投屏到 $deviceName · 手机不要断网"
                    else -> "正在投屏到 $deviceName"
                }
            )
            .setContentIntent(open)
            .addAction(0, "停止投屏", stop)
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        // Android 12 起前台服务通知默认延迟 10 秒展示，用户会以为没起来。
        // 投屏是"点了就该有反馈"的操作，强制立即显示
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return builder.build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(CHANNEL_ID, "投屏中转", NotificationManager.IMPORTANCE_LOW)
        ch.description = "投屏时在后台转发视频流，停止投屏后自动消失"
        ch.setShowBadge(false)
        nm.createNotificationChannel(ch)
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun shutdown() {
        DebugLog.log(TAG, "前台服务收摊")
        stopForegroundCompat()
        stopSelf()
    }

    // ---- WiFi 锁 ----

    private fun acquireWifi() {
        if (wifiLock != null) return
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (wm == null) {
            DebugLog.log(TAG, "拿不到 WifiManager，息屏后可能被降速")
            return
        }
        wifiLock = runCatching {
            @Suppress("DEPRECATION")
            wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "libretv:cast").apply {
                setReferenceCounted(false)
                acquire()
            }
        }.onFailure {
            DebugLog.log(TAG, "WiFi 高性能锁申请失败：${it.message}")
        }.getOrNull()
        if (wifiLock != null) DebugLog.log(TAG, "WiFi 高性能锁已持有（息屏不降速）")
    }

    private fun releaseWifi() {
        runCatching { wifiLock?.release() }
        wifiLock = null
    }

    // ---- intent 参数 ----

    private fun readHeaders(intent: Intent): Map<String, String> {
        val keys = intent.getStringArrayListExtra(EXTRA_HEADER_KEYS).orEmpty()
        val values = intent.getStringArrayListExtra(EXTRA_HEADER_VALUES).orEmpty()
        val out = LinkedHashMap<String, String>()
        for (i in keys.indices) {
            val v = values.getOrNull(i) ?: continue
            out[keys[i]] = v
        }
        return out
    }

    private fun pendingFlags(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }

    companion object {
        private const val TAG = "投屏·服务"
        private const val CHANNEL_ID = "libretv_cast"
        private const val NOTIFY_ID = 0x0CA5

        private const val ACTION_START = "com.libretv.tv.cast.START"
        private const val ACTION_UPDATE = "com.libretv.tv.cast.UPDATE"
        private const val ACTION_STOP_USER = "com.libretv.tv.cast.STOP_USER"

        private const val EXTRA_TITLE = "title"
        private const val EXTRA_DEVICE = "device"
        private const val EXTRA_RELAY = "relay"
        private const val EXTRA_HEADER_KEYS = "hk"
        private const val EXTRA_HEADER_VALUES = "hv"

        /** 通知栏点了「停止投屏」时回调，由 [CastController] 挂上，用来停电视 + 收回界面状态 */
        @Volatile
        var onUserStop: (() -> Unit)? = null

        /** 起服务并显示通知。已经在跑就只更新文案，不会重复起 */
        fun start(context: Context, title: String, deviceName: String, headers: Map<String, String>, relayed: Boolean) {
            val i = baseIntent(context, ACTION_START, title, deviceName)
            i.putExtra(EXTRA_RELAY, relayed)
            i.putStringArrayListExtra(EXTRA_HEADER_KEYS, ArrayList(headers.keys))
            i.putStringArrayListExtra(EXTRA_HEADER_VALUES, ArrayList(headers.values))
            launch(context, i, foreground = true)
        }

        /** 只更新通知文案（换集、换片名）。relayed 传 null 表示沿用上一次的值 */
        fun update(context: Context, title: String, deviceName: String, relayed: Boolean? = null) {
            val i = baseIntent(context, ACTION_UPDATE, title, deviceName)
            if (relayed != null) i.putExtra(EXTRA_RELAY, relayed)
            launch(context, i, foreground = false)
        }

        /**
         * 静默停止，不触发 [onUserStop]（控制器自己正在收尾时用，避免回调递归）。
         *
         * 这里用 stopService 而不是发 ACTION_STOP 过去：App 在后台时 startService
         * 会被系统拒（Android 8+ 后台服务限制），stopService 不受任何限制。
         * 电视断开恰好多半发生在"手机已经锁屏"的时候，用 startService 会停不掉，
         * 通知栏就一直挂着一条假的"正在投屏"。
         */
        fun stop(context: Context) {
            val app = context.applicationContext
            DebugLog.d(TAG) { "控制器要求停服务（stopService，后台也能停）" }
            runCatching { app.stopService(Intent(app, CastRelayService::class.java)) }
        }

        private fun baseIntent(context: Context, action: String, title: String, deviceName: String): Intent =
            Intent(context, CastRelayService::class.java)
                .setAction(action)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_DEVICE, deviceName)

        /**
         * 起服务。
         *
         * 26+ 必须走 startForegroundService 且 5 秒内 startForeground，否则系统直接 ANR。
         * 31+ 还多一条：App 在后台时不许起前台服务，会抛 ForegroundServiceStartNotAllowedException。
         * 这种情况退化成普通 startService —— 服务起不来不影响投屏本身
         * （中转就在同一进程里，App 还在前台时照常工作），只是锁屏后可能被回收。
         */
        private fun launch(context: Context, intent: Intent, foreground: Boolean) {
            val app = context.applicationContext
            if (foreground && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val error = runCatching { ContextCompat.startForegroundService(app, intent) }.exceptionOrNull()
                if (error == null) return
                // 31+ 后台限制是最常见的失败：这时候只能退化成普通服务，
                // 投屏本身还能用，但锁屏后被回收的概率变大
                DebugLog.log(TAG, "startForegroundService 被拒（${error.javaClass.simpleName}），退化成普通服务")
            }
            runCatching { app.startService(intent) }
        }
    }
}
