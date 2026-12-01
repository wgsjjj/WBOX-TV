package com.libretv.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.libretv.tv.data.DebugLog
import com.libretv.tv.data.StartupConfig

/**
 * 开机自启。
 *
 * 只做一件事：用户在设置里开了「开机自启」，就把 MainActivity 拉起来，
 * 带上 from_boot 标记，让首页直接进直播、起播上次看的那个台。
 *
 * 说明：Android 10 起对后台启动 Activity 有收紧，但开机广播属于系统放行的场景，
 * 大部分电视/盒子固件都能正常拉起；少数系统（部分定制 ROM）会拦，
 * 所以设置页里写明「个别电视要在系统设置里允许本应用自启动」。
 * 这里把异常全部吞掉 —— 开机广播里崩一次，用户看到的就是开机弹报错框。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON" -> Unit
            else -> return
        }
        if (!StartupConfig(context).bootAutoStart) return
        runCatching {
            context.startActivity(
                Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(MainActivity.EXTRA_FROM_BOOT, true)
                }
            )
            DebugLog.log("开机自启：已拉起 App（直接进直播）")
        }.onFailure {
            DebugLog.log("开机自启被系统拦了：${it.message}")
        }
    }
}
