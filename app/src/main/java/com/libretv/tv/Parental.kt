package com.libretv.tv.data

import android.content.Context
import java.security.MessageDigest

/**
 * 家长控制：PIN、总开关、每次解锁后的可用时长。
 *
 * 只存 PIN 的 SHA-256（带固定盐），不存明文 —— 就算 prefs 被导出也看不到原始 PIN。
 *
 * 刻意**不**持久化「已解锁」状态：见 [ParentalSession]。
 */
class ParentalConfig(ctx: Context) {

    private val prefs = ctx.applicationContext
        .getSharedPreferences("libretv_parental", Context.MODE_PRIVATE)

    /**
     * 家长控制总开关。
     * 读的时候要求「有 PIN」才算数：PIN 被清掉以后开关不能自己悬着，
     * 否则会出现「开着但谁也不知道密码」这种锁死状态。
     */
    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false) && hasPin()
        set(v) {
            prefs.edit().putBoolean(KEY_ENABLED, v).apply()
        }

    /** 每次解锁后能看多少分钟，0 = 不限制 */
    var limitMinutes: Int
        get() = prefs.getInt(KEY_LIMIT, 0).coerceIn(0, MAX_LIMIT_MIN)
        set(v) {
            prefs.edit().putInt(KEY_LIMIT, v.coerceIn(0, MAX_LIMIT_MIN)).apply()
        }

    fun hasPin(): Boolean = (prefs.getString(KEY_PIN, "") ?: "").length == 64

    fun verify(pin: String): Boolean {
        if (!hasPin() || pin.length != PIN_LENGTH) return false
        return prefs.getString(KEY_PIN, "") == hash(pin)
    }

    fun setPin(pin: String) {
        prefs.edit().putString(KEY_PIN, hash(pin)).apply()
    }

    /** 彻底清掉：PIN 和开关一起没，要用得重新设 */
    fun clearPin() {
        prefs.edit().remove(KEY_PIN).putBoolean(KEY_ENABLED, false).apply()
    }

    private fun hash(pin: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val bytes = md.digest((SALT + pin).toByteArray(Charsets.UTF_8))
        // 注意别用 "%02x".format(byte)：Byte 会被当成有符号数，负数会输出 ffffffff
        return bytes.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }

    companion object {
        /** PIN 固定 4 位：遥控器上敲 4 下就完事，太长没人愿意设 */
        const val PIN_LENGTH = 4
        /** 自定义时长上限：12 小时，再多就等于不限 */
        const val MAX_LIMIT_MIN = 720
        private const val SALT = "libretv-parental:"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_PIN = "pin"
        private const val KEY_LIMIT = "limit_min"
    }
}

/**
 * 进程内的会话状态：解没解锁、这轮解锁后看了多久。
 *
 * **故意不落盘** —— 进程一结束就归零，所以每次冷启动必然回到锁屏。
 * 这就是「退出 App 后自动上锁」的实现方式：不用在退出时写标记，
 * 被强行杀进程、直接断电也能保证下次打开是锁着的。
 *
 * Activity 被系统重建（改分辨率之类）时对象还在，不会莫名其妙把人锁在外面。
 */
object ParentalSession {
    @Volatile
    var unlocked: Boolean = false

    /** 本轮解锁后已用毫秒数，到 [ParentalConfig.limitMinutes] 就自动上锁 */
    @Volatile
    var usedMs: Long = 0L

    fun onUnlocked() {
        unlocked = true
        usedMs = 0L
    }

    fun reset() {
        unlocked = false
        usedMs = 0L
    }
}
