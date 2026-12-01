package com.libretv.tv.data

import android.content.Context

/**
 * 直播播放中，一个按键可以绑定的动作。
 *
 * 只影响直播：点播的左右键固定是快退/快进，不进这套配置。
 */
enum class LiveKeyAction(val label: String) {
    PREV_CH("前一频道"),
    NEXT_CH("后一频道"),
    PREV_SOURCE("上一个源"),
    NEXT_SOURCE("下一个源"),
    CH_LIST("频道列表"),
    FUNC_BAR("功能栏"),
    NONE("无操作");

    companion object {
        /** 点一下轮换到的下一个动作 */
        fun nextOf(cur: LiveKeyAction): LiveKeyAction {
            val all = LiveKeyAction.values()
            return all[(cur.ordinal + 1) % all.size]
        }
    }
}

/**
 * 直播按键配置：上/下/左/右/OK 各绑一个动作，存在 SharedPreferences 里。
 *
 * 默认值：↑ 后一频道、↓ 前一频道、← 频道列表、→ 功能栏、OK 频道列表。
 * 上下键在 v2.1.9 反转过一次（旧版是 ↑ 前一、↓ 后一），按遥控器"上=往后翻"的直觉来。
 * 有人习惯左右换台，在设置 → 播放 → 控制里改就行。
 */
class KeyConfig(context: Context) {

    private val prefs = context.getSharedPreferences("libretv_keys", Context.MODE_PRIVATE)

    init {
        // 一次性迁移：旧版本保存的正好是旧默认值，说明用户没特意改过，
        // 清掉让新默认生效；只有显式改成别的组合才保留用户自己的设置。
        if (!prefs.getBoolean(MIGRATED, false)) {
            val up = prefs.getString(KEY_UP, null)
            val down = prefs.getString(KEY_DOWN, null)
            val edit = prefs.edit()
            if ((up == null || up == LiveKeyAction.PREV_CH.name) &&
                (down == null || down == LiveKeyAction.NEXT_CH.name)
            ) {
                edit.remove(KEY_UP).remove(KEY_DOWN)
            }
            edit.putBoolean(MIGRATED, true).apply()
        }
    }

    fun get(key: String): LiveKeyAction {
        val name = prefs.getString(key, null) ?: return defaultOf(key)
        return LiveKeyAction.values().firstOrNull { it.name == name } ?: defaultOf(key)
    }

    fun set(key: String, action: LiveKeyAction) {
        prefs.edit().putString(key, action.name).apply()
    }

    /** 恢复默认：直接把这份配置清掉，读的时候自动回落默认值 */
    fun resetAll() {
        prefs.edit().clear().apply()
    }

    private fun defaultOf(key: String): LiveKeyAction = when (key) {
        KEY_UP -> LiveKeyAction.NEXT_CH
        KEY_DOWN -> LiveKeyAction.PREV_CH
        // 按客户反馈：频道列表挪到 OK，左右键用来切同一频道的不同源
        KEY_LEFT -> LiveKeyAction.PREV_SOURCE
        KEY_RIGHT -> LiveKeyAction.NEXT_SOURCE
        // 菜单键默认调出功能栏（左右键被切源占用后，功能栏要有自己的入口）
        KEY_MENU -> LiveKeyAction.FUNC_BAR
        else -> LiveKeyAction.CH_LIST
    }

    companion object {
        private const val MIGRATED = "migrated_up_down_v219"
        const val KEY_UP = "up"
        const val KEY_DOWN = "down"
        const val KEY_LEFT = "left"
        const val KEY_RIGHT = "right"
        const val KEY_CENTER = "center"
        const val KEY_MENU = "menu"

        /** 设置页里按这个顺序展示 */
        val ROWS = listOf(
            KEY_UP to "上键",
            KEY_DOWN to "下键",
            KEY_LEFT to "左键",
            KEY_RIGHT to "右键",
            KEY_CENTER to "OK 键",
            KEY_MENU to "菜单键"
        )
    }
}
