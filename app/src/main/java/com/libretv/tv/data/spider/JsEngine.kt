package com.libretv.tv.data.spider

import app.cash.quickjs.QuickJs
import com.libretv.tv.data.DebugLog

/**
 * QuickJS：本地 JS 引擎。
 *
 * ## 为什么要它
 *
 * 蜂蜜影视每个站都能流畅播放，一半原因在这里：站点返回 `parse=1`（地址要跑 JS 才算）
 * 时，它用内置 QuickJS **本地执行**，毫秒级出结果；
 * 我们只能开 WebView 加载整页再嗅探 —— 慢、易失败，还吃内存。
 *
 * ## 用法约束
 *
 * - QuickJS 实例**不是线程安全的**，也不轻：每次调用新建、用完 close。
 * - JS 可能死循环，所以放在独立线程里跑，超时就放弃（线程 daemon，随它去）。
 * - 引擎加载失败（某些盒子 ABI 不支持）时，[available] 返回 false，调用方回退到网页嗅探，
 *   不会让播放流程崩掉。
 */
object JsEngine {

    private const val TAG = "QuickJS"

    @Volatile
    private var probed: Boolean? = null

    /** 引擎是否可用（懒探测，只试一次） */
    fun available(): Boolean {
        /*
         * 2026-12-01 实验结论：不是 QuickJS。
         *
         * 曾经让这里直接 `return false`（连 libquickjs.so 都不加载），
         * 结果搜索**照样**在 ART 的 GC 阶段 abort —— 说明崩溃与这个原生库无关。
         * 所以恢复真实探测，功能不变。
         */
        probed?.let { return it }
        val ok = runCatching {
            val js = QuickJs.create()
            try {
                js.evaluate("1+1").toString() == "2"
            } finally {
                js.close()
            }
        }.getOrDefault(false)
        probed = ok
        DebugLog.log(TAG, if (ok) "引擎可用" else "引擎不可用，parse=1 会回退到网页嗅探")
        return ok
    }

    /**
     * 执行一段 JS，返回最后一个表达式的结果（字符串化）。
     *
     * @param code  要执行的脚本
     * @param timeoutMs 超时（死循环保护）
     * @return 结果字符串；失败或超时返回 null
     */
    fun eval(code: String, timeoutMs: Long = 1_200): String? {
        if (code.isBlank() || !available()) return null
        var result: String? = null
        val t = Thread {
            runCatching {
                val js = QuickJs.create()
                try {
                    result = js.evaluate(code)?.toString()
                } finally {
                    js.close()
                }
            }.onFailure {
                DebugLog.log(TAG, "执行失败：${it.javaClass.simpleName}: ${it.message?.take(80)}")
            }
        }.apply { isDaemon = true; name = "quickjs" }

        t.start()
        t.join(timeoutMs)
        if (t.isAlive) {
            DebugLog.log(TAG, "执行超时（${timeoutMs}ms），已放弃")
            return null
        }
        return result
    }

    /**
     * 从一段 HTML/JS 里找 m3u8 地址：直接正则，必要时把整页脚本跑一遍。
     *
     * 先试最省事的正则；不成再把 `<script>` 内容拼起来交给引擎跑，
     * 看能不能从 `window.xxx` 里取出地址。
     */
    fun extractFromPage(html: String): String? {
        val re = Regex("""https?://[^\s"']+?\.m3u8[^\s"']*""")
        re.find(html)?.let { return it.value }

        if (!available()) return null
        val scripts = Regex("""<script[^>]*>([\s\S]*?)</script>""")
            .findAll(html)
            .map { it.groupValues[1] }
            .filter { it.contains("m3u8") || it.contains("url") }
            .take(3)
            .joinToString("\n")
        if (scripts.isBlank()) return null

        val code = """
            (function(){
              try {
                $scripts
                var cands = [];
                for (var k in window) {
                  try {
                    var v = window[k];
                    if (typeof v === 'string' && v.indexOf('.m3u8') > 0) cands.push(v);
                  } catch (e) {}
                }
                return cands.length ? cands[0] : '';
              } catch (e) { return ''; }
            })()
        """.trimIndent()
        return eval(code)?.takeIf { it.startsWith("http") }
    }
}
