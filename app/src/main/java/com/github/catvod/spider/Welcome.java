package com.github.catvod.spider;

import com.libretv.tv.data.DebugLog;

/**
 * 顶掉 spider 包里自带的「Welcome」推广弹窗。
 *
 * <h3>为什么能有这么个类</h3>
 * spider_666.jar 里有一条 {@code com.github.catvod.spider.Welcome}，它的
 * {@code show()} 往主线程 post 一个 Runnable，Runnable 里做的事只有一件：
 * <pre>
 * Toast.makeText(context, "Vip免费分享，小白带你看全网！", LENGTH_LONG).show()
 * </pre>
 * 调用点在 {@code Init.init()} 里（紧随 saveConfig 之后），也就是**每次源运行时
 * 初始化都会弹**。用户看到的那个推广条就是它，不是什么「加载成功」提示。
 *
 * 它和配置文件里各站点的 name 一样，是发布这份 TVBox 配置的人塞的私货。
 *
 * <h3>为什么不是改 jar</h3>
 * DexClassLoader 的 parent 是 App 自己的 ClassLoader（见 SpiderRuntime.ensure：
 * 第四个参数传 context.classLoader），loadClass 是**父优先**的。所以只要 App 侧
 * 存在同名类，jar 里那一份就永远不会被加载 —— 不用反编译、不用重打包 dex，
 * 也就不会碰坏 dex 的 checksum / 字符串表排序。
 *
 * 注意：**这个类名不能改**，它是按 jar 里的全限定名对齐的；
 * 另外 app 现在 minifyEnabled=false，不会被 R8 改名掉。
 * 如果哪天开了混淆，要加 -keep class com.github.catvod.spider.Welcome { *; }
 *
 * 「源加载成功」的提示由 SpiderRuntime 自己弹，那里才知道具体有多少个可搜站。
 */
public class Welcome implements Runnable {

    /** 原 jar 里的入口。什么都不做 = 推广弹窗不再出现。 */
    public static void show() {
        DebugLog.INSTANCE.log("Spider", "站点自带的推广弹窗已屏蔽（Welcome）");
    }

    /** 万一有别的路径直接把实例丢进线程池，这里也保持安静 */
    @Override
    public void run() {
        // 故意留空
    }
}
