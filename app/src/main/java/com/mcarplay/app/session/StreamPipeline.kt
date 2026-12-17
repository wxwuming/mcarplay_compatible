/** 正式视频源、发送端及本轮主屏流释放和恢复的生命周期编排。 */
package com.mcarplay.app.session

import android.app.Application
import com.mcarplay.app.airplay.AirPlayClient
import com.mcarplay.app.airplay.ScreenHandoffRelease
import com.mcarplay.app.audio.CarLifeAudioBridge
import com.mcarplay.app.carlife.CarLifeAudioEvent
import com.mcarplay.app.carlife.CarLifeChannel
import com.mcarplay.app.carlife.CarLifeJoinGate
import com.mcarplay.app.carlife.CarLifeLaunchStrategy
import com.mcarplay.app.carlife.CarLifeSession
import com.mcarplay.app.carlife.CarLifeSessionRegistry
import com.mcarplay.app.carlife.CarLifeVideoAccessUnit
import com.mcarplay.app.diagnostics.DiagnosticCode
import com.mcarplay.app.video.ExternalVideoSource
import com.mcarplay.app.video.VideoSender

/**
 * Phase 2g：正式 CarLife 源、会话租约、输出去向、主屏发送端与主屏流重建的编排组件。
 *
 * 2g-1 承接正式 CarLife 会话、租约与 [CarLifeOutput]；2g-2 再承接发送端槽
 * （[sender]）、[newScreenSender] 工厂与 [installRecovery] 重建闭包。
 *
 * 边界（见 docs/ARCHITECTURE-REFACTOR.md）：
 *  - 组件不引用 `SessionController` / Activity / `service` / `ui` / `settings` / `SessionUiPort`；
 *    一切日志、时间线、当前 client、音频桥与模式重申都经 [CarLifeStreamPorts] 注入。
 *  - 租约互斥仍用 `synchronized(registry)`（与基线同一监视器），不引入新锁。
 *  - 主屏流重建闭包原在控制器 4 处 `synchronized(this)`；迁入后一律经 [CarLifeStreamPorts.withControllerLock]
 *    回到控制器监视器，组件内不出现裸 `synchronized(this)`。
 *  - B-18：旧 CarLife 源的迟到 `onEnded` 只记「未接入推流的旧会话结束」并释放它自己的租约，
 *    绝不停止新一轮的发送端。
 *
 * 事件处理拆成 [handleAccessUnit] / [handleEnded] / [handleAudioEvent] / [handleReturnToCar]
 * 仅供 JVM 单测直接驱动；生产路径由 [newFormalSession] 的构造回调调用同一实现。
 */
internal class StreamPipeline(
    private val ports: CarLifeStreamPorts,
) {
    private val registry = CarLifeSessionRegistry()

    /** Formal CarPlay session currently bridging Xiaomi CarWith. */
    @Volatile
    private var formal: CarLifeSession? = null

    /** Standalone CarWith self-test session (never submitted to CarPlay). */
    @Volatile
    private var diagnostic: CarLifeSession? = null

    /** 正式 CarLife 源本轮的输出去向；null = 发送端尚未启动，帧直接丢弃。 */
    @Volatile
    private var output: CarLifeOutput? = null

    /** 当前主屏发送端（含恢复重建后的 replacement）。null = 本轮尚未建立屏幕流。 */
    @Volatile
    var sender: VideoSender? = null

    /** 主屏流重建闭包；由 [installRecovery] 安装、`RoundRetirement` 清除。 */
    @Volatile
    private var recovery: (() -> ScreenRecoveryResult)? = null

    /** 本轮的主屏让出交接；未开启实验时不安装，随恢复闭包一起清理。 */
    @Volatile
    var screenHandoff: ScreenHandoffRelease? = null
        private set

    fun isFormalActive(): Boolean = formal?.isRunning == true

    fun currentFormalSession(): CarLifeSession? = formal

    fun runningDiagnosticSession(): CarLifeSession? = diagnostic?.takeIf { it.isRunning }

    fun claim(
        owner: CarLifeSessionRegistry.Owner,
        session: CarLifeSession,
    ): Boolean =
        synchronized(registry) {
            if (!registry.acquire(owner, session.lease)) return@synchronized false
            when (owner) {
                CarLifeSessionRegistry.Owner.FORMAL -> formal = session
                CarLifeSessionRegistry.Owner.DIAGNOSTIC -> diagnostic = session
            }
            true
        }

    fun release(session: CarLifeSession): Boolean =
        synchronized(registry) {
            if (!registry.release(session.lease)) return@synchronized false
            if (formal === session) formal = null
            if (diagnostic === session) diagnostic = null
            true
        }

    fun stopFormal() {
        output = null
        currentFormalSession()?.let {
            it.stop()
            release(it)
        }
        synchronized(registry) {
            formal = null
        }
    }

    fun currentOutput(): CarLifeOutput? = output

    fun outputSender(): VideoSender? = output?.sender

    fun publishOutput(
        attempt: String,
        sender: VideoSender,
    ) {
        ports.withControllerLock {
            output = CarLifeOutput(attempt, sender).apply { handoff = screenHandoff }
        }
    }

    fun clearOutput() {
        ports.withControllerLock { output = null }
    }

    fun clearOutputIf(sender: VideoSender) {
        ports.withControllerLock {
            if (output?.sender === sender) output = null
        }
    }

    fun recoveryOrNull(): (() -> ScreenRecoveryResult)? = recovery

    /** 退役本轮所有屏幕流操作，无返回值。 */
    fun clearRecovery() {
        ports.withControllerLock {
            output?.handoff = null
            screenHandoff = null
            recovery = null
        }
    }

    /**
     * 构造主屏发送端。尺寸/几何/fps、诊断、实验与环境采样均已由控制器算好并经 [ScreenSenderPlan] 传入；
     * 组件只按此计划创建 [VideoSender]，恢复重建时用同一计划配合新的 [AirPlayClient.ScreenStreamInfo] 再建一次。
     * @param plan 本次会话的发送配置。
     * @param screenInfo 本次屏幕流的数据端口和加密参数。
     * @param recovering 是否接替原有发送端，首帧写出后才可清除原发送端留下的暂停状态。
     * @return 尚未启动的主屏发送端。
     */
    fun newScreenSender(
        plan: ScreenSenderPlan,
        screenInfo: AirPlayClient.ScreenStreamInfo,
        recovering: Boolean = false,
    ): VideoSender {
        lateinit var created: VideoSender
        val hooksVideoObserver = plan.hooks.newVideoFrameObserver()
        var resumeOnFirstFrame = recovering
        created =
            VideoSender(
                host = plan.host,
                dataPort = screenInfo.dataPort,
                frameCipher = screenInfo.cipher,
                // 用收敛后的尺寸：实验面板不得把编码器画布推出资源上限。
                width = plan.width,
                height = plan.height,
                targetFps = plan.targetFps,
                log = { line -> ports.log(line) },
                keepAliveWithStats = plan.keepAliveWithStats,
                externalVideoSource = plan.externalVideoSource,
                onVideoFrameSent = { bytes ->
                    if (sender === created) {
                        if (resumeOnFirstFrame && plan.phoneOwnsScreen()) {
                            resumeOnFirstFrame = false
                            plan.hooks.onScreenOutputSuspended(false)
                        }
                        ports.currentClient()?.recordMediaStreamActive(clearSuspended = !resumeOnFirstFrame)
                        hooksVideoObserver(bytes)
                    }
                },
                receiverMaxFps = plan.receiverMaxFps,
                transcodeFromStart = plan.transcodeFromStart,
                // 车机拿走主屏（原车界面、倒车影像等）时暂停屏幕视频，归还后从新的 IDR 恢复
                phoneOwnsScreen = plan.phoneOwnsScreen,
                continueScreenBorrow = { sender === created && plan.continueScreenBorrow() },
                onScreenOutputSuspended = { suspended ->
                    if (suspended && sender === created) {
                        resumeOnFirstFrame = true
                        ports.currentClient()?.recordMediaStreamSuspended(true)
                        plan.hooks.onScreenOutputSuspended(true)
                    }
                },
                transcodeOnGeometryMismatch = plan.transcodeOnGeometryMismatch,
                transcodeOnAspectMismatch = plan.transcodeOnAspectMismatch,
                onEnded = {
                    if (sender === created) {
                        ports.currentClient()?.recordMediaStreamDisconnected("video_ended")
                    }
                    plan.hooks.onEnded(created)
                },
            )
        // 实验（issue #62，PR #78 评审 P2）：只在 VideoConfig 真正写出后判定，且尺寸变化时重新判定。
        // 观察器按 sender 各取一份，保留「最近上报尺寸」的逐 sender 语义。
        plan.hooks.newVideoConfigObserver()?.let { observer -> created.onVideoConfigSent = observer }
        plan.hooks.onSenderCreated(created)
        return created
    }

    /**
     * 安装主屏流重建闭包。在同一正式 CarLife 会话内，允许资源归还策略接续被车机借屏打断的重建。
     * @param plan 本轮复用的发送配置。
     * @param client 已激活的控制客户端。
     * @param carLife 获取本轮 CarLife 源。
     * @param sessionKey 当前控制连接的媒体密钥。
     * @param displayUuid 目标屏幕标识。
     * @param diagnosticAttempt 诊断轮次。
     * @param port 本轮身份和控制通道操作。
     * @param rebuildOnResourceReturn 是否使用原有的资源归还重建策略。
     * @param dashboard 自绘显示绑定；空表示 CarWith。
     * @param releaseOnHandoff 是否允许本轮在主屏让出时释放 CarPlay 屏幕流；默认使用计划快照。
     * @return 无，安装的操作由控制队列串行调用。
     */
    fun installRecovery(
        plan: ScreenSenderPlan,
        client: AirPlayClient,
        carLife: () -> CarLifeSession?,
        sessionKey: ByteArray?,
        displayUuid: String?,
        diagnosticAttempt: String,
        port: ScreenRecoveryPort,
        rebuildOnResourceReturn: Boolean = false,
        dashboard: DashboardScreenRecovery? = null,
        releaseOnHandoff: Boolean = plan.releaseOnHandoff,
    ) {
        /**
         * 判断待交接的显示或 CarLife 源是否仍属于本轮。
         * @return 显示或 CarLife 会话仍属于当前轮次时为 true。
         */
        fun sourceIsCurrent(): Boolean =
            if (dashboard != null) {
                dashboard.isCurrent()
            } else {
                carLife()?.let { currentFormalSession() === it } == true
            }

        var handoff: ScreenHandoffRelease? = null
        handoff =
            if (releaseOnHandoff) {
                ports.log("COMPAT: 已启用主屏交接释放流实验 source=${if (dashboard != null) "dashboard" else "carwith"}")
                ScreenHandoffRelease(client.modes, client.connectionGeneration) release@{ ticket, epoch ->
                    var releasedOutput: CarLifeOutput? = null
                    val previous =
                        ports.withControllerLock {
                            val active = sender ?: return@withControllerLock null
                            val activeOutput = if (dashboard == null) output?.takeIf { it.sender === active && !it.sourceEnded } else null
                            if (!port.isScopeActive() ||
                                port.isClientCancelled(client) ||
                                !port.isCurrentClient(client) ||
                                !sourceIsCurrent() ||
                                (dashboard == null && activeOutput == null) ||
                                port.phoneOwnsScreen(client) ||
                                screenHandoff?.ticket !== ticket ||
                                client.connectionGeneration != epoch ||
                                client.controlChannelClosed ||
                                !active.isRunning ||
                                active.framesSentTotal <= 0
                            ) {
                                return@withControllerLock null
                            }
                            sender = null
                            if (dashboard == null) {
                                val carLifeOutput = checkNotNull(activeOutput)
                                releasedOutput = carLifeOutput
                                carLifeOutput.screenSuspended = true
                                carLifeOutput.handoff = screenHandoff
                                carLifeOutput.gate.reset()
                            }
                            active
                        } ?: return@release ScreenHandoffRelease.Outcome.Skipped
                    try {
                        previous.quiesceForOrderlyStop()
                        if (dashboard != null && !dashboard.detachEncoder()) {
                            ports.log("SCREEN: 让出主屏时无法分离自绘编码器")
                            return@release ScreenHandoffRelease.Outcome.Failed
                        }
                        plan.hooks.onScreenOutputSuspended(true)
                        client.recordMediaStreamSuspended(true, expectedEpoch = epoch)
                        if (port.teardownScreenStream(client, epoch)) {
                            val stillCurrent =
                                ports.withControllerLock {
                                    val currentHandoff = handoff
                                    port.isScopeActive() &&
                                        !port.isClientCancelled(client) &&
                                        port.isCurrentClient(client) &&
                                        sourceIsCurrent() &&
                                        currentHandoff != null &&
                                        screenHandoff === currentHandoff &&
                                        currentHandoff.generation == epoch &&
                                        (
                                            dashboard != null ||
                                                (
                                                    output === releasedOutput &&
                                                        releasedOutput?.sourceEnded == false &&
                                                        releasedOutput?.screenSuspended == true &&
                                                        releasedOutput?.handoff === currentHandoff
                                                )
                                        )
                                }
                            if (stillCurrent) ScreenHandoffRelease.Outcome.Released else ScreenHandoffRelease.Outcome.Skipped
                        } else {
                            ScreenHandoffRelease.Outcome.Failed
                        }
                    } catch (error: Exception) {
                        ports.log("SCREEN: 主屏让出释放异常：${error.javaClass.simpleName}")
                        ScreenHandoffRelease.Outcome.Failed
                    } finally {
                        previous.stop()
                    }
                }
            } else {
                null
            }
        recovery =
            recover@{
                /** 返回本轮连接和主屏归属是否允许继续恢复。 */
                fun canRestore(): Boolean =
                    port.isScopeActive() &&
                        !port.isClientCancelled(client) &&
                        port.isCurrentClient(client) &&
                        port.phoneOwnsScreen(client)

                /** 按当前归属和显示绑定区分主动放弃与真实失败，返回恢复结果。 */
                fun failure(): ScreenRecoveryResult =
                    if (!canRestore() || !sourceIsCurrent()) {
                        ScreenRecoveryResult.ABORTED
                    } else {
                        ScreenRecoveryResult.FAILED
                    }
                var previousSender: VideoSender? = null
                val detached =
                    ports.withControllerLock {
                        val previous = sender
                        val releasedCarLifeOutput =
                            dashboard == null &&
                                handoff?.awaitingRebuild == true &&
                                output?.screenSuspended == true &&
                                output?.sender?.isRunning == false
                        if (!canRestore() ||
                            !sourceIsCurrent() ||
                            (dashboard == null && output?.sender !== previous && !releasedCarLifeOutput) ||
                            (previous == null && !rebuildOnResourceReturn && handoff?.awaitingRebuild != true)
                        ) {
                            return@withControllerLock false
                        }
                        output = null
                        sender = null
                        previousSender = previous
                        true
                    }
                if (!detached) return@recover ScreenRecoveryResult.ABORTED
                ports.log(
                    when {
                        dashboard != null -> "SCREEN: 回原车界面后仅重建主屏流，保留自绘 UI 与音频"
                        rebuildOnResourceReturn -> "SCREEN: 回原车界面后拿回主屏——仅重建主屏流，保留 CarWith 与音频"
                        else -> "SCREEN: 回原车界面后的 requestUI——仅重建主屏流，保留 CarWith 与音频"
                    },
                )
                if (previousSender != null) dashboard?.detachEncoder()
                previousSender?.stop()
                if (!canRestore() || !port.teardownScreenStream(client)) return@recover failure()
                if (!canRestore()) return@recover ScreenRecoveryResult.ABORTED
                val resumed = port.runScreenStream(client, sessionKey, displayUuid) ?: return@recover failure()
                if (!canRestore()) return@recover ScreenRecoveryResult.ABORTED
                val replacement = newScreenSender(plan, resumed, recovering = true)
                var restored = false
                try {
                    val published =
                        ports.withControllerLock {
                            if (!canRestore() || !sourceIsCurrent()) {
                                false
                            } else {
                                sender = replacement
                                true
                            }
                        }
                    if (!published) return@recover ScreenRecoveryResult.ABORTED
                    if (!replacement.openDataPort() ||
                        !canRestore() ||
                        !port.record(client) ||
                        !canRestore() ||
                        !(dashboard?.attachEncoder(replacement) ?: replacement.start {}) ||
                        !canRestore()
                    ) {
                        return@recover failure()
                    }
                    val confirmed =
                        ports.withControllerLock {
                            if (!canRestore() || !sourceIsCurrent() || sender !== replacement) {
                                false
                            } else {
                                if (dashboard == null) publishOutput(diagnosticAttempt, replacement)
                                true
                            }
                        }
                    if (!confirmed) return@recover ScreenRecoveryResult.ABORTED
                    port.onScreenStreamRestored(client)
                    replacement.requestKeyFrame(fromReceiver = false)
                    restored = true
                    ports.log("SCREEN: 主屏流已重新 SETUP/RECORD，等待新的 IDR 与触控")
                    ScreenRecoveryResult.RESTORED
                } finally {
                    if (!restored) {
                        ports.withControllerLock {
                            if (sender === replacement) sender = null
                            clearOutputIf(replacement)
                        }
                        replacement.stop()
                    }
                }
            }
        ports.withControllerLock {
            screenHandoff = handoff
            if (dashboard == null) output?.takeIf { it.sender === sender }?.handoff = handoff
        }
    }

    /** 正式会话的 CarLife 源：输出按当前 [output] 路由，旧轮迟到回调被隔离。 */
    fun newFormalSession(
        application: Application,
        requestedVideoSize: Pair<Int, Int>? = null,
        preferVehicleResolution: Boolean = false,
    ): CarLifeSession {
        lateinit var session: CarLifeSession
        session =
            CarLifeSession(
                application = application,
                onAccessUnit = { unit -> handleAccessUnit(session, unit) },
                onEnded = { reason -> handleEnded(session, reason) },
                onAudioEvent = { channel, event -> handleAudioEvent(session, channel, event) },
                log = { line -> ports.log(line) },
                requestedVideoSize = requestedVideoSize,
                preferVehicleResolution = preferVehicleResolution,
                launchStrategy = CarLifeLaunchStrategy.COMPATIBLE,
                onReturnToCar = { handleReturnToCar(session) },
            )
        return session
    }

    /**
     * 将当前 CarWith 视频单元路由到已启用的屏幕输出；交接暂停期间丢弃视频但不停止源会话。
     * @param session 产生该视频单元的 CarLife 会话。
     * @param unit CarLife 源送来的一个 H.264 access unit。
     * @return 无；按当前源会话和屏幕输出状态路由视频单元。
     */
    internal fun handleAccessUnit(
        session: CarLifeSession,
        unit: CarLifeVideoAccessUnit,
    ) {
        if (formal !== session) return
        val out = output ?: return
        if (out.screenSuspended) return
        val joinsBefore = out.gate.joins
        val frame = out.gate.admit(unit) ?: return
        if (out.gate.joins != joinsBefore) {
            ports.log(
                "CARLIFE: 入流门控第 ${out.gate.joins} 次接入（此前等 IDR 丢弃 ${out.gate.droppedBeforeLastJoin} 帧，" +
                    "补参数集=${out.gate.filledAtLastJoin.ifEmpty { "无（帧内已带齐）" }}）",
            )
        }
        ports.timelineSourceFrame(out.attempt)
        val sender = out.sender
        val dimensions = frame.dimensions()
        if (dimensions != null && sender.isNewSourceSize(dimensions.first, dimensions.second)) {
            ports.timelineNote(
                out.attempt,
                "CARWITH_VIDEO_FORMAT ${dimensions.first}x${dimensions.second}",
            )
            sender.setVideoDimensions(dimensions.first, dimensions.second)
            ports.log("CARLIFE: 实际视频尺寸 ${dimensions.first}x${dimensions.second}")
        }
        if (!sender.submitExternalFrame(frame.toExternalVideoFrame())) out.gate.reset()
    }

    /**
     * 结束 [session] 的 CarLife 输出；交接暂停期间另通知控制器收尾连接。
     * @param session 已结束或报告异常的正式/过期 CarLife 会话。
     * @param reason 已脱敏的 CarLife 结束原因，仅用于日志与诊断。
     * @return 无；停止关联输出、释放租约并按需通知会话控制器。
     */
    internal fun handleEnded(
        session: CarLifeSession,
        reason: String,
    ) {
        var endedOutput: CarLifeOutput? = null
        var endedHandoff: ScreenHandoffRelease? = null
        val wasSuspended =
            ports.withControllerLock {
                // 旧源的迟到回调不能停掉新一轮的发送端或清掉新交接。
                val out = output.takeIf { formal === session } ?: return@withControllerLock false
                out.sourceEnded = true
                endedOutput = out
                if (out.screenSuspended) {
                    endedHandoff = out.handoff?.takeIf { screenHandoff === it }
                    if (output === out) output = null
                }
                out.screenSuspended
            }
        if (wasSuspended) endedHandoff?.endWait()
        val out = endedOutput
        if (out != null) {
            ports.timelineFinish(out.attempt, session.endDiagnosticCode, true, reason)
            ports.log("CARLIFE: 会话结束 - $reason")
            ports.nativeBridge()?.stop()
            out.sender.stop()
        } else {
            ports.log("CARLIFE: 未接入推流的旧会话结束 - $reason")
        }
        release(session)
        if (wasSuspended && out != null) {
            ports.onSuspendedCarLifeEnded(out.attempt)
        }
    }

    internal fun handleAudioEvent(
        session: CarLifeSession,
        channel: CarLifeChannel,
        event: CarLifeAudioEvent,
    ) {
        if (formal !== session) return
        val attempt = output?.attempt
        if (attempt != null && event is CarLifeAudioEvent.Init) {
            ports.timelineNote(
                attempt,
                "CARWITH_AUDIO_FORMAT channel=$channel rate=${event.sampleRate} " +
                    "channels=${event.channels} bits=${event.bitsPerSample}",
            )
        }
        if (attempt != null && event is CarLifeAudioEvent.Pcm) {
            ports.timelineMedia(attempt, false, event.littleEndian.size)
        }
        ports.nativeBridge()?.submit(channel, event)
    }

    internal fun handleReturnToCar(session: CarLifeSession) {
        if (formal !== session) return
        val client = ports.currentClient() ?: return
        val note = client.modes.onUserReturnedToCar()
        ports.enqueueModesAssert(client, "CarWith 返回车机（→ $note）", requestKeyFrame = false)
    }
}

/** 正式 CarLife 源本轮的输出去向；[sender] 是接收 CarWith 帧的发送端。 */
internal class CarLifeOutput(
    val attempt: String,
    val sender: VideoSender,
) {
    val gate = CarLifeJoinGate()

    /** CarLife 源保持运行但屏幕交接期间不再向已停止的 CarPlay 发送端转发视频。 */
    @Volatile
    var screenSuspended = false

    /** 归属该输出的交接实例；迟到源结束只允许结束自己的等待状态。 */
    @Volatile
    var handoff: ScreenHandoffRelease? = null

    /** CarLife 源已经结束，拆流回调不得再将其登记为等待归还。 */
    @Volatile
    var sourceEnded = false
}

/** 主屏流重建结果：成功 / 因轮次或绑定失效而放弃 / 真正失败。 */
internal enum class ScreenRecoveryResult { RESTORED, ABORTED, FAILED }

/**
 * 主屏发送端的构造计划：只含控制器已算好的值（尺寸/几何/fps/心跳/帧率上限/视频源/主屏归属），
 * 具体数据端口与帧加密随每次 [AirPlayClient.ScreenStreamInfo] 传入。
 */
internal class ScreenSenderPlan(
    val host: String,
    val width: Int,
    val height: Int,
    val targetFps: Int,
    val keepAliveWithStats: Boolean,
    val receiverMaxFps: Int,
    val transcodeFromStart: Boolean = false,
    val externalVideoSource: ExternalVideoSource?,
    val phoneOwnsScreen: () -> Boolean,
    val hooks: ScreenSenderHooks,
    val transcodeOnGeometryMismatch: Boolean = false,
    val transcodeOnAspectMismatch: Boolean = false,
    /** 与持屏权独立的本轮持续发送许可，由当前发送端再检查自身身份和实际出帧。 */
    val continueScreenBorrow: () -> Boolean = { false },
    /** 与持续发送共用同一偏好快照，不能同时启用释放实验。 */
    val releaseOnHandoff: Boolean = false,
)

/**
 * 发送端回调控件：诊断、S3 收尾、实验判定与环境采样都留在控制器，经此注入。
 * 三个 `new*Observer` 按发送端实例各取一份，保留逐 sender 的 `firstFrameSent` / `lastReported` 语义。
 */
internal interface ScreenSenderHooks {
    fun onScreenOutputSuspended(suspended: Boolean)

    fun newVideoFrameObserver(): (bytes: Int) -> Unit

    /** 实验面板的 VideoConfig 上报观察器；未启用实验面板时返回 null（不挂回调）。 */
    fun newVideoConfigObserver(): ((width: Int, height: Int) -> Unit)?

    /** 记录本次发送端实例建立时的网络与邀请基线，供 [onEnded] 判断断流重连。 */
    fun onSenderCreated(sender: VideoSender) {}

    /** 推流自然结束；[sender] 是真正结束的发送端实例（陈旧判定依赖它）。 */
    fun onEnded(sender: VideoSender)
}

/** 本轮自绘屏幕的编码器交接端口，不涉及 CarWith 源。 */
internal interface DashboardScreenRecovery {
    /** 返回此自绘显示是否仍属于当前会话。 */
    fun isCurrent(): Boolean

    /** 分离当前编码器但保留显示，返回分离结果。 */
    fun detachEncoder(): Boolean

    /** 启动 [sender] 并将其编码器接回当前显示，返回启动结果。 */
    fun attachEncoder(sender: VideoSender): Boolean
}

/** 主屏流重建所需的客户端叶子与轮次判据，全部由控制器按本轮 attempt 装配。 */
internal interface ScreenRecoveryPort {
    fun isScopeActive(): Boolean

    fun isCurrentClient(client: AirPlayClient): Boolean

    fun isClientCancelled(client: AirPlayClient): Boolean

    fun phoneOwnsScreen(client: AirPlayClient): Boolean

    /** 拆除 [client] 的屏幕流；[expectedEpoch] 限定借屏代次，普通恢复为空。返回是否成功。 */
    fun teardownScreenStream(
        client: AirPlayClient,
        expectedEpoch: Long? = null,
    ): Boolean

    fun runScreenStream(
        client: AirPlayClient,
        sessionKey: ByteArray?,
        displayUuid: String?,
    ): AirPlayClient.ScreenStreamInfo?

    fun record(client: AirPlayClient): Boolean

    fun onScreenStreamRestored(client: AirPlayClient)
}

/**
 * [StreamPipeline] 依赖的窄端口：控制器提供日志、诊断时间线、当前 client、音频桥与模式重申。
 *
 * 全部使用中性命名，组件因此不反向依赖编排层或界面层。
 */
internal interface CarLifeStreamPorts {
    fun log(line: String)

    fun timelineSourceFrame(attempt: String)

    fun timelineNote(
        attempt: String,
        note: String,
    )

    fun timelineMedia(
        attempt: String,
        video: Boolean,
        bytes: Int,
    )

    fun timelineFinish(
        attempt: String,
        code: DiagnosticCode,
        failed: Boolean,
        detail: String,
    )

    fun currentClient(): AirPlayClient?

    fun enqueueModesAssert(
        client: AirPlayClient,
        reason: String,
        requestKeyFrame: Boolean,
    )

    fun nativeBridge(): CarLifeAudioBridge?

    /**
     * CarLife 在主屏交接等待时结束，通知控制器按当前诊断轮次收尾连接。
     * @param attempt 已结束 CarLife 输出对应的诊断轮次。
     * @return 无；只通知该轮次的连接控制器。
     */
    fun onSuspendedCarLifeEnded(attempt: String)

    /**
     * 回到控制器监视器（生产绑定 `synchronized(this@SessionController)`）。
     * 主屏流重建闭包原 4 处 `synchronized(this)` 依赖这把锁；迁入组件后必须显式注入，不得改用组件自身监视器。
     */
    fun <T> withControllerLock(block: () -> T): T
}
