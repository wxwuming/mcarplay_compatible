/** 绑定单轮 AirPlay 事件通道、输入端口和主屏命令分发诊断。 */
package com.mcarplay.app.session

import com.mcarplay.app.airplay.AirPlayClient
import com.mcarplay.app.airplay.ScreenCommandDiagnostics
import com.mcarplay.app.carlife.CarLifeProtocol
import com.mcarplay.app.video.VideoSender

internal interface AttemptEventDashboard : EventCommandRouter.TouchTarget {
    /** 将 [keyCode] Android 键值交给自绘输入目标，无返回值。 */
    fun key(keyCode: Int)
}

internal interface AttemptEventCarLife : EventCommandRouter.TouchTarget {
    /** 向 CarLife 发送 [keyCode] 硬键，返回是否已发送。 */
    fun sendHardKey(keyCode: Int): Boolean
}

/**
 * AirPlay 事件通道与 [EventCommandRouter] 的单轮装配器。
 *
 * 将控制器原有的 `EventCommandRouter` 适配器装配与事件通道注册收口到 `session/`，
 * 每次连接只构造一个实例并通过窄端口活读动态资源，不缓存跨轮状态。
 * @constructor 保存事件通道注册端口，不发起连接。
 * @param connectEventChannel 用给定客户端、密钥、协商结果注册本轮命令回调。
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
     * 注册本轮唯一的命令路由，主屏事件记录白名单输入、顺序、是否分发及资源归属。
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
        val channelGeneration = client.connectionGeneration
        var screenEventSequence = 0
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

                        /**
                         * 给排队声明附加事件关联，不改变控制动作。
                         * @param reason 原声明起因。
                         * @param requestKeyFrame 原补帧意图。
                         * @param retakeScreen 原让出后拿回意图。
                         * @param rebuildStream 原重建意图。
                         * @return 无；由原控制端口排队执行。
                         */
                        override fun enqueueModesAssert(
                            reason: String,
                            requestKeyFrame: Boolean,
                            retakeScreen: Boolean,
                            rebuildStream: Boolean,
                        ) = enqueueModesAssert(
                            "$reason [screenEvent=$screenEventSequence attempt=${scope.id}]",
                            requestKeyFrame,
                            retakeScreen,
                            rebuildStream,
                        )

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
        connectEventChannel(client, sessionKey, setup) { command ->
            val type = command["type"] as? String
            val screenEvent = type == "changeModes" || type == "requestUI"
            val sequence = if (screenEvent) ++screenEventSequence else screenEventSequence
            if (screenEvent) {
                ScreenCommandDiagnostics.record(appendLog) {
                    "EVENT: 主屏输入 #$sequence $type attempt=${scope.id} uptimeMs=${nowUptimeMillis()} " +
                        "source=${if (useDashboard) "dashboard" else "carwith"} " +
                        "channelGeneration=$channelGeneration currentGeneration=${client.connectionGeneration} " +
                        "before=[${ScreenCommandDiagnostics.state(client.modes)}] ${ScreenCommandDiagnostics.describe(command)}"
                }
            }
            val routed =
                try {
                    eventCommandRouter.onCommand(command)
                } catch (error: Exception) {
                    if (screenEvent) {
                        ScreenCommandDiagnostics.record(appendLog) {
                            "EVENT: 主屏事件 #$sequence $type 处理异常 type=${error.javaClass.simpleName} attempt=${scope.id}"
                        }
                    }
                    throw error
                }
            if (screenEvent) {
                ScreenCommandDiagnostics.record(appendLog) {
                    val result =
                        if (routed) "已分发 ${ScreenCommandDiagnostics.state(client.modes)}" else "已忽略（会话已停止或更替）"
                    "EVENT: 主屏事件 #$sequence $type $result attempt=${scope.id} " +
                        "uptimeMs=${nowUptimeMillis()} channelGeneration=$channelGeneration " +
                        "currentGeneration=${client.connectionGeneration}"
                }
            }
        }
        return eventCommandRouter
    }
}
