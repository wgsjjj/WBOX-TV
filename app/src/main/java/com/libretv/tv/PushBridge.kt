package com.libretv.tv.push

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * 手机网页 -> 电视 的指令。
 *
 * 网页请求打到内置的 [PushServer]，服务端把命令丢进这个总线，
 * Compose 层收集后跳转到对应界面。用 SharedFlow 而不是回调，
 * 是为了让服务端(任意线程)和界面(主线程)彻底解耦。
 */
sealed class PushCommand {
    /** 让电视打开某部影片的详情页 */
    data class OpenDetail(val apiUrl: String, val vodId: String, val name: String) : PushCommand()

    /** 让电视打开搜索页并直接搜这个词 */
    data class OpenSearch(val keyword: String) : PushCommand()

    /**
     * 源配置有变动，各页面自行重新读取。
     *
     * [self] 标记「这条是设置页自己发的」：设置页的监听收到后直接跳过，
     * 否则点一次单个源的「更新」，广播绕回来会把它当成「来了新源」，
     * 把列表里所有没记过频道数的源全部重拉一遍（用户看到的就是「点一个全都在更新」）。
     * 广播本身仍要发，直播页要靠它丢掉旧列表。
     *
     * [addedLive] 手机端刚新增的直播源地址。只有这一条需要立刻去数频道数，
     * 以前是拿「所有没数过的源」去刷，老用户源一多就变成全量更新。
     */
    data class ReloadSources(
        val liveChanged: Boolean,
        val vodChanged: Boolean,
        val self: Boolean = false,
        val addedLive: String? = null
    ) : PushCommand()

    /** 台标模板 / EPG 地址被手机端改了，设置页要回填输入框、直播页要清台标缓存 */
    data class ExtrasChanged(val epgChanged: Boolean) : PushCommand()
}

object PushBridge {

    private val _commands = MutableSharedFlow<PushCommand>(
        replay = 0,
        extraBufferCapacity = 32
    )
    val commands: SharedFlow<PushCommand> = _commands.asSharedFlow()

    /** 服务端线程调用，非阻塞 */
    fun send(cmd: PushCommand) {
        _commands.tryEmit(cmd)
    }
}
