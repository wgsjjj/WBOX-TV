package com.libretv.tv

import android.content.pm.ActivityInfo
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.libretv.tv.cast.DeviceMode
import com.libretv.tv.data.DebugLog
import com.libretv.tv.data.ParentalSession
import com.libretv.tv.ui.HomeScreen

class MainActivity : ComponentActivity() {

    override fun onResume() {
        super.onResume()
        com.libretv.tv.AppForeground.foreground = true
    }

    override fun onPause() {
        com.libretv.tv.AppForeground.foreground = false
        super.onPause()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        /*
         * 上次是不是刚崩过？是的话先把崩溃报告摆出来，别直接进界面。
         *
         * 崩了就闪退的机器上，用户每次点图标都只看到"闪一下没了"，既进不了设置、
         * 也没法导出日志 —— 想知道原因只能靠这一屏。它是纯原生 View 写的，
         * 不依赖 Compose（Compose 挂了这一屏还能起来）。
         */
        if (showCrashRecoveryIfNeeded()) return

        /*
         * 电视和手机走两套界面，但共用同一个 Activity。
         *
         * 为什么不像很多双端 App 那样拆成两个 Activity：
         * 播放器、源管理、投屏、家长锁这些状态全在 Compose 树里，
         * 拆 Activity 等于把它们各复制一份，两边同步的坑比省下的 if 多得多。
         * 这里只在根节点分叉，方向锁按设备设一次。
         */
        /*
         * ===== TV 专用工程：恒为电视形态 =====
         *
         * 这个工程只出电视包（用户 2026-12-01：「单独做 tv 端」），
         * 手机端那套界面已经整包删掉了。所以这里不再做设备判定 ——
         * 留 `val isTv = true` 是为了让下面那些分支保持原样、少动代码。
         *
         * 判错设备在这个包里已经不可能发生：不管装在哪，都按电视横屏走。
         */
        @Suppress("UNUSED_VARIABLE")
        val isTv = true
        // 判错设备会直接表现为"界面完全不对"，比任何播放问题都难描述。
        // 每次启动记一条判定依据，用户发日志过来一眼就知道是不是这个原因。
        DebugLog.log(
            "界面",
            "启动 ${DeviceMode.describe(this)} · 形态=${DeviceMode.form(this)} → ${if (isTv) "TV 横屏" else "手机竖屏"}"
        )

        // 清单里不再硬写 screenOrientation：电视锁横屏，手机走竖屏。
        // configChanges 已包含 orientation|screenSize，运行时改方向不会重建界面。
        //
        // 已经是目标方向就别再调一次：部分盒子/电视会因为这次调用重新走一遍窗口配置，
        // 表现就是启动时多黑一下。
        val wantOrientation = if (isTv) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        val nowOrientation = resources.configuration.orientation
        val aligned = if (isTv) {
            nowOrientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        } else {
            nowOrientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        }
        if (!aligned) requestedOrientation = wantOrientation

        // 手机端做沉浸式：内容画到状态栏/导航栏下面，各页面自己加 inset padding。
        // 电视端没有状态栏，保持原样即可。
        if (!isTv) enableEdgeToEdge()

        // 开机自启进来的这一次，直接把首页落到直播（起播上次看的频道）。
        // 读完就把标记抹掉：万一 Activity 被系统重建，不该再当一次"开机自启"处理。
        val fromBoot = intent?.getBooleanExtra(EXTRA_FROM_BOOT, false) ?: false
        intent?.removeExtra(EXTRA_FROM_BOOT)

        setContent {
            // fromBoot 只对电视端有意义（开机自启直接进直播）；手机开机自启落在首页
            HomeScreen(fromBoot = fromBoot)
        }
    }

    override fun onDestroy() {
        // 真正退出 App（不是系统因为内存回收把界面拆了）时清掉家长锁的会话状态，
        // 下次打开一定回到锁屏 —— 这就是「退出后自动上锁」。
        // 只认 isFinishing：系统回收时不清，免得回来后还要再输一次 PIN。
        if (isFinishing) ParentalSession.reset()
        super.onDestroy()
    }

    companion object {
        /** 开机自启标记：BootReceiver 拉起 Activity 时带上 */
        const val EXTRA_FROM_BOOT = "from_boot"
    }
}

/**
 * 应用是否在前台。
 *
 * 卡顿探针只在此时统计 —— 切后台/息屏时主线程消息队列会被系统暂停，
 * postDelayed 的回调被推迟几十秒，量出来的「主线程阻塞 32s」全是误报。
 */
object AppForeground {
    @Volatile
    var foreground: Boolean = false
}
