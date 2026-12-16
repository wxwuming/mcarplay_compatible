/** 绑定单轮 AirPlay 事件通道、输入端口和主屏命令分发诊断。 */
package com.mcarplay.app.session

import com.mcarplay.app.airplay.AirPlayClient
import com.mcarplay.app.carlife.CarLifeProtocol
import com.mcarplay.app.video.VideoSender

internal interface AttemptEventDashboard : EventCommandRouter.TouchTarget {
    fun key(keyCode: Int)
}

internal interface AttemptEventCarLife : EventCommandRouter.TouchTarget {
    fun sendHardKey(keyCode: Int): Boolean
}

/**
 * AirPlay 事件通道与 [EventCommandRouter] 的单轮装配器。
 *
 * 将控制器原有的 `EventCommandRouter` 适配器装配与事件通道注册收口到 `session/`，
 * 每次连接只构造一个实例并通过窄端口活读动态资源，不缓存跨轮状态。
 */
internal class AttemptEventWiring(
    private val connectEventChannel: (AirPlayClient, ByteArray?, AirPlayClient.SetupInfo, (Map<*, *>) -> Unit) -> Unit = {
            client,
            sessionKey,
            setup,
            onCommand,
        ->
        client.connectEventChannel(sessionKey, setup, onCommand)
    },
) {
    /**
     * 注册本轮唯一的命令路由，主屏事件只记录顺序、是否分发及资源归属。
     * @param scope 本轮生命周期。
     * @param setup 协商出的事件端口、显示和输入能力。
     * @param client 当前控制连接。
     * @param sessionKey 事件通道所需的会话密钥。
     * @param isStaleClient 检查客户端是否已更替。
     * @param counters 已处理事件的计数器。
     * @param nowUptimeMillis 读取单调毫秒时间。
     * @param useDashboard 是否使用自绘显示。
     * @param currentDashboard 获取当前自绘输入目标。
     * @param currentCarLife 获取当前 CarLife 输入目标。
     * @param currentVideoSender 获取当前视频发送端。
     * @param audioEnabled 是否允许播放音频。
     * @param audioStreamRunning 本轮音频是否实际启动。
     * @param resolveScreenReturnRebuild 根据回屏策略判断能否重建。
     * @param appendLog 写入本地诊断日志。
     * @param routeCarMediaKey 转发媒体键。
     * @param routeCarNavigationKey 转发导航键。
     * @param enqueueModesAssert 排队声明资源归属。
     * @param runBackground 提交后台任务。
     * @param retryAudioAfterClaimReturned 归还音频后重试建流。
     * @param onTouchSent 通知触摸已送达输入目标。
     * @param onNightModeChanged 通知车机日夜模式变化。
     * @return 已注册的本轮命令路由。
     */
    fun wire(
        scope: AttemptScope,
        setup: AirPlayClient.SetupInfo,
        client: AirPlayClient,
        sessionKey: ByteArray?,
        isStaleClient: () -> Boolean,
        counters: EventCommandRouter.EventCounters,
        nowUptimeMillis: () -> Long,
        useDashboard: Boolean,
        currentDashboard: () -> AttemptEventDashboard?,
        currentCarLife: () -> AttemptEventCarLife?,
        currentVideoSender: () -> VideoSender?,
        audioEnabled: () -> Boolean,
        audioStreamRunning: () -> Boolean,
        resolveScreenReturnRebuild: (Boolean) -> Boolean,
        appendLog: (String) -> Unit,
        routeCarMediaKey: (Int, String) -> Unit,
        routeCarNavigationKey: (Int) -> Unit,
        enqueueModesAssert: (String, Boolean, Boolean, Boolean) -> Unit,
        runBackground: (String, () -> Unit) -> Unit,
        retryAudioAfterClaimReturned: () -> Unit,
        onTouchSent: () -> Unit,
        onNightModeChanged: (Boolean) -> Unit,
    ): EventCommandRouter {
        // 每通道一个 router；媒体键边沿与旧轮隔离。
        val eventCommandRouter =
            EventCommandRouter(
                scope = scope,
                setup = setup,
                isStaleClient = isStaleClient,
                client =
                    object : EventCommandRouter.EventClient {
                        override val modes = client.modes

                        override fun onIapEventBytes(data: ByteArray) = client.onIapEventBytes(data)
                    },
                counters = counters,
                nowUptimeMillis = nowUptimeMillis,
                output =
                    object : EventCommandRouter.EventOutput {
                        override fun appendLog(line: String) = appendLog(line)

                        override fun routeCarMediaKey(
                            keyCode: Int,
                            label: String,
                        ) = routeCarMediaKey(keyCode, label)

                        override fun injectNavigationKey(keyCode: Int) {
                            if (useDashboard) {
                                currentDashboard()?.key(keyCode)
                            } else {
                                routeCarNavigationKey(keyCode)
                            }
                        }

                        override fun onSiriButtonPressed() {
                            val sent =
                                currentCarLife()?.sendHardKey(CarLifeProtocol.HARD_KEY_VR_START) == true
                            appendLog(
                                "EVENT: 方向盘语音键 → CarLife VR_START " +
                                    if (sent) "已发送" else "未发送",
                            )
                        }

                        override fun enqueueModesAssert(
                            reason: String,
                            requestKeyFrame: Boolean,
                            retakeScreen: Boolean,
                            rebuildStream: Boolean,
                        ) = enqueueModesAssert(reason, requestKeyFrame, retakeScreen, rebuildStream)

                        override fun runBackground(
                            name: String,
                            task: () -> Unit,
                        ) = runBackground(name, task)

                        override fun retryAudioAfterClaimReturned() = retryAudioAfterClaimReturned()

                        override fun onTouchSent() = onTouchSent()

                        override fun onNightModeChanged(nightMode: Boolean) = onNightModeChanged(nightMode)
                    },
                currentVideoSender = {
                    currentVideoSender()?.let { sender ->
                        object : EventCommandRouter.KeyFrameSender {
                            override fun requestKeyFrame(): Boolean = sender.requestKeyFrame()

                            override val lastReceiverRequestIdrGapMs: Long?
                                get() = sender.lastReceiverRequestIdrGapMs

                            override val isExternalPassthrough: Boolean
                                get() = sender.isExternalPassthrough

                            override val isTranscoding: Boolean
                                get() = sender.isTranscoding
                        }
                    }
                },
                currentTouchTarget = {
                    if (useDashboard) {
                        currentDashboard()
                    } else {
                        currentCarLife()
                    }
                },
                audioEnabled = audioEnabled,
                audioStreamRunning = audioStreamRunning,
                resolveScreenReturnRebuild = resolveScreenReturnRebuild,
            )
        var screenEventSequence = 0
        connectEventChannel(client, sessionKey, setup) { command ->
            val routed = eventCommandRouter.onCommand(command)
            val type = command["type"] as? String
            if (type == "changeModes" || type == "requestUI") {
                val result = if (routed) "已分发 ${client.modes.describe()}" else "已忽略（会话已停止或更替）"
                appendLog("EVENT: 主屏事件 #${++screenEventSequence} $type $result")
            }
        }
        return eventCommandRouter
    }
}
