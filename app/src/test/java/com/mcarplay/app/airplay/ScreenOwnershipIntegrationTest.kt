/** 使用可调度控制队列回放主屏交接、失败与迟到事件。 */
package com.mcarplay.app.airplay

import com.mcarplay.app.compat.ReceiverCompatibility
import com.mcarplay.app.compat.ScreenReturnPolicy
import com.mcarplay.app.compat.ScreenReturnStrategy
import com.mcarplay.app.compat.VehiclePreset
import com.mcarplay.app.iap2.ReceiverProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * I 层：真实 [ModeArbiter] 与真实 [com.mcarplay.app.compat.ScreenReturnPolicy] 接入 [ScreenOwnership]，
 * 只把会话生命周期/队列/时钟换成可控假实现。覆盖附录 B-17（让出/拿回/恢复）与 B-11（推流邀请重连）。
 */
class ScreenOwnershipIntegrationTest {
    /** 用 [receiver] 注入本轮真实策略，创建可手动推进的控制队列。 */
    private class Harness(
        /** 本轮的接收端策略；测试只覆盖指定的回屏和邀请选项。 */
        private val receiver: ReceiverCompatibility.Policy =
            ReceiverCompatibility.resolve(ReceiverProfile.Signals(), preset = VehiclePreset.GENERIC),
    ) {
        val modes = ModeArbiter()
        val logs = mutableListOf<String>()
        val assertCalls = mutableListOf<Pair<Boolean, Long>>()
        val releasePayloads = mutableListOf<List<Map<String, Any?>>>()
        val sleeps = mutableListOf<Long>()
        val controlTasks = ArrayDeque<() -> Unit>()
        val backgroundTasks = mutableListOf<Pair<String, () -> Unit>>()
        val token = Any()
        var clock = 10_000L
        var currentToken: Any? = token
        var connectCancelled = false
        var sessionStarting = false
        var videoRunning = true
        var touches = 0
        var keyFrames = 0
        var recovery: (() -> RecoveryOutcome)? = null
        var recoveryCalls = 0
        var reprimeCount = 0
        var localFrameCalls = 0
        var screenReturn = receiver.screenReturn
        var reconnectEnabled = false
        val reconnects = mutableListOf<Any>()
        var disconnectCount = 0
        var generation = 7L
        var connectionCurrent = true

        /** 未安装时模拟默认关闭的策略。 */
        var handoff: ScreenHandoffRelease? = null

        /** 控制通道应答前注入资源变更或失败。 */
        var acknowledge: () -> Boolean = { true }

        val ownership =
            ScreenOwnership<Any>(
                clients =
                    object : ScreenOwnershipClient<Any> {
                        override fun generation(client: Any) = generation

                        override fun isConnectionCurrent(
                            client: Any,
                            generation: Long,
                        ) = connectionCurrent

                        override fun isCancelled(client: Any) = false

                        override fun phoneOwnsScreen(client: Any) = modes.phoneOwnsScreen

                        /** 返回 [client] 是否已让出过主屏且尚未恢复。 */
                        override fun screenNeedsRebuild(client: Any) = modes.screenNeedsRebuild

                        override fun modesDescription(client: Any) = modes.describe()

                        override fun assertModes(
                            client: Any,
                            releaseScreen: Boolean,
                            expectedEpoch: Long,
                        ): Boolean {
                            assertCalls += releaseScreen to expectedEpoch
                            if (releaseScreen) releasePayloads += modes.resourcesPayload(releaseScreen = true)
                            return acknowledge()
                        }
                    },
                runtime =
                    object : ScreenOwnershipRuntime<Any> {
                        override val currentClient: Any? get() = currentToken
                        override val connectCancelled: Boolean get() = this@Harness.connectCancelled
                        override val sessionStarting: Boolean get() = this@Harness.sessionStarting
                        override val videoRunning: Boolean get() = this@Harness.videoRunning
                        override val touchCount: Int get() = touches
                        override val forceKeyFrameCount: Int get() = keyFrames

                        /** 返回 [client] 在此轮安装的可选借屏交接。 */
                        override fun screenHandoff(client: Any) = handoff

                        override fun readRecovery(): (() -> RecoveryOutcome)? =
                            recovery?.let { recover ->
                                {
                                    recoveryCalls++
                                    recover()
                                }
                            }

                        override fun reprime() {
                            reprimeCount++
                        }

                        override fun requestLocalKeyFrame(): Boolean {
                            localFrameCalls++
                            return true
                        }

                        override fun onRecoveryFailed(client: Any) {
                            logs += "FAILED"
                        }

                        override fun onTakeBackDisconnect(client: Any) {
                            disconnectCount++
                        }

                        override fun reconnectStreaming(client: Any) {
                            reconnects += client
                        }

                        /** 返回 [client] 本轮使用的接收端策略。 */
                        override fun receiverPolicy(client: Any): ReceiverCompatibility.Policy =
                            receiver.copy(reconnectOnStreamingInvite = reconnectEnabled)

                        /** 返回 [client] 在检查时刻的回屏策略。 */
                        override fun screenReturnPolicy(client: Any): ReceiverCompatibility.Policy =
                            receiver.copy(screenReturn = screenReturn)
                    },
                scheduling =
                    object : ScreenOwnershipScheduling {
                        override fun executeControl(task: () -> Unit) {
                            controlTasks.addLast(task)
                        }

                        override fun runBackground(
                            name: String,
                            task: () -> Unit,
                        ) {
                            backgroundTasks.add(name to task)
                        }

                        override fun uptimeMillis(): Long = clock

                        override fun sleep(millis: Long) {
                            sleeps += millis
                            clock += millis
                        }
                    },
                log = { logs += it },
            )

        /** 用 [release] 模拟本代执行的拆流动作，返回安装的借屏交接对象。 */
        fun installHandoff(
            release: (
                ScreenHandoffRelease.Ticket,
                Long,
            ) -> ScreenHandoffRelease.Outcome = { _, _ -> ScreenHandoffRelease.Outcome.Released },
        ): ScreenHandoffRelease = ScreenHandoffRelease(modes, generation, release).also { handoff = it }

        /** 将 [params] 交由实际仲裁器处理并执行一次资源声明，无返回值。 */
        fun change(params: Map<*, *>) {
            modes.onChangeModes(params)
            ownership.enqueueModesAssert(token, "changeModes", requestKeyFrame = false)
            runNextControl()
        }

        /** 模拟车机在事件线程点选 CarPlay，按仲裁结果排队但暂不执行，无返回值。 */
        fun queueUiRequest() {
            val request = modes.onUserRequestedUi(takeAudio = false)
            ownership.enqueueModesAssert(
                token,
                "requestUI",
                requestKeyFrame = request.allowed,
                retakeScreen = request.retake,
                rebuildStream = ScreenReturnPolicy.rebuildStream(screenReturn, request.rebuildStream),
            )
        }

        /** 执行下一个串行控制任务，无返回值。 */
        fun runNextControl() {
            val task = controlTasks.removeFirst()
            task()
        }

        fun runBackground(name: String) {
            val index = backgroundTasks.indexOfFirst { it.first == name }
            check(index >= 0) { "no background task $name" }
            val (_, task) = backgroundTasks.removeAt(index)
            task()
        }
    }

    /** 验证借用仅拆一次，保留音频、拒绝抢屏，归还后无需 requestUI 即可重建，无返回值。 */
    @Test
    fun acknowledgedBorrowReleasesOnceAndUnborrowAloneRestores() {
        val harness = Harness()
        val released = mutableListOf<Long>()
        harness.installHandoff { _, epoch ->
            released.add(epoch)
            ScreenHandoffRelease.Outcome.Released
        }
        harness.recovery = {
            harness.modes.onScreenStreamRestored()
            RecoveryOutcome.RESTORED
        }
        harness.change(ScreenBorrowReplay.request())
        harness.change(ScreenBorrowReplay.request())
        assertEquals(listOf(harness.generation), released)
        assertTrue(harness.modes.phoneOwnsAudio)
        assertFalse(harness.modes.onUserRequestedUi().allowed)
        assertTrue(harness.handoff!!.awaitingRebuild)
        assertEquals(0, harness.localFrameCalls)
        harness.videoRunning = false
        harness.change(ScreenBorrowReplay.request(ModeArbiter.TRANSFER_UNBORROW))
        assertEquals(1, harness.recoveryCalls)
        assertEquals(1, harness.localFrameCalls)
        assertFalse(harness.handoff!!.awaitingRebuild)
        assertTrue(harness.modes.phoneOwnsScreen)
        harness.change(ScreenBorrowReplay.request(ModeArbiter.TRANSFER_UNBORROW))
        assertEquals(1, harness.recoveryCalls)
    }

    /** 回放归还期间到达的 requestUI，验证不再让屏或重拆新流，下一次真正的 TAKE 仍有效，无返回值。 */
    @Test
    fun requestUiDuringRecoveryCannotTearDownTheJustRestoredStream() {
        val receivers =
            listOf(
                ReceiverProfile.Signals(),
                ReceiverProfile.Signals(manufacturer = "Mercedes-Benz", model = "MB_D-M2-6"),
                ReceiverProfile.Signals(manufacturer = "Volkswagen", model = "VW4131"),
            )
        for (signals in receivers) {
            val policy = ReceiverCompatibility.resolve(signals, preset = VehiclePreset.AUTO)
            for (releaseOnHandoff in listOf(false, true)) {
                val harness = Harness(policy)
                if (ReceiverCompatibility.allowScreenHandoffRelease(policy, VehiclePreset.AUTO, releaseOnHandoff)) {
                    harness.installHandoff()
                }
                harness.recovery = {
                    if (harness.recoveryCalls == 1) harness.queueUiRequest()
                    harness.modes.onScreenStreamRestored()
                    RecoveryOutcome.RESTORED
                }
                if (releaseOnHandoff) {
                    harness.change(ScreenBorrowReplay.request())
                    harness.change(ScreenBorrowReplay.request(ModeArbiter.TRANSFER_UNBORROW))
                } else {
                    harness.change(ScreenBorrowReplay.request(ModeArbiter.TRANSFER_TAKE))
                    harness.queueUiRequest()
                    harness.runNextControl()
                }
                harness.runNextControl()
                assertEquals(1, harness.recoveryCalls)
                assertEquals(1, harness.localFrameCalls)
                assertEquals(1, harness.backgroundTasks.size)
                assertTrue(harness.releasePayloads.isEmpty())
                assertTrue(harness.sleeps.isEmpty())
                assertTrue(harness.modes.phoneOwnsScreen)
                assertFalse(harness.modes.screenNeedsRebuild)
                harness.change(ScreenBorrowReplay.request(ModeArbiter.TRANSFER_TAKE))
                harness.queueUiRequest()
                harness.runNextControl()
                assertEquals(2, harness.recoveryCalls)
            }
        }
    }

    /** 验证显式实验在未知、奔驰、大众接收端均释放普通 TAKE，并仅在 requestUI 后恢复。 */
    @Test
    fun handoffReleaseAppliesToOrdinaryTakeAcrossReceiverIdentities() {
        val receivers =
            listOf(
                ReceiverProfile.Signals(),
                ReceiverProfile.Signals(manufacturer = "Mercedes-Benz", model = "MB_D-M2-6"),
                ReceiverProfile.Signals(manufacturer = "Volkswagen", model = "VW4131"),
            )
        for (signals in receivers) {
            val policy = ReceiverCompatibility.resolve(signals, preset = VehiclePreset.AUTO)
            assertTrue(ReceiverCompatibility.allowScreenHandoffRelease(policy, VehiclePreset.AUTO, enabled = true))
            val harness = Harness(policy)
            val releases = mutableListOf<Long>()
            val handoff =
                harness.installHandoff { _, generation ->
                    releases += generation
                    ScreenHandoffRelease.Outcome.Released
                }
            harness.recovery = {
                harness.modes.onScreenStreamRestored()
                RecoveryOutcome.RESTORED
            }

            harness.change(ScreenBorrowReplay.request(ModeArbiter.TRANSFER_TAKE))

            assertEquals(listOf(harness.generation), releases)
            assertTrue(handoff.awaitingRebuild)
            assertTrue(harness.modes.phoneOwnsAudio)
            assertFalse(harness.modes.phoneOwnsScreen)
            assertTrue(harness.logs.any { it.contains("已确认主屏让出并释放主屏流") })

            harness.queueUiRequest()
            harness.runNextControl()

            assertEquals(1, harness.recoveryCalls)
            assertFalse(handoff.awaitingRebuild)
            assertTrue(harness.modes.phoneOwnsScreen)
            assertTrue(harness.modes.phoneOwnsAudio)
        }
    }

    /** 默认关闭时普通 TAKE 仍只暂停门控，不拆屏幕流或改变资源声明，无返回值。 */
    @Test
    fun disabledHandoffReleasePreservesOrdinaryTakeBehavior() {
        val harness = Harness()
        harness.change(ScreenBorrowReplay.request(ModeArbiter.TRANSFER_TAKE))

        assertNull(harness.handoff)
        assertTrue(harness.modes.screenNeedsRebuild)
        assertFalse(harness.modes.phoneOwnsScreen)
        assertEquals(1, harness.assertCalls.size)
        assertTrue(harness.releasePayloads.isEmpty())
    }

    /** 归还声明应答前再次独占主屏时保持等待，只在下一次明确归还后恢复，无返回值。 */
    @Test
    fun renewedBorrowBeforeReturnAckKeepsVideoStopped() {
        val harness = Harness()
        val borrow = harness.installHandoff()
        harness.recovery = {
            harness.modes.onScreenStreamRestored()
            RecoveryOutcome.RESTORED
        }
        harness.change(ScreenBorrowReplay.request())
        harness.videoRunning = false
        harness.acknowledge = {
            harness.modes.onChangeModes(ScreenBorrowReplay.request())
            true
        }
        harness.change(ScreenBorrowReplay.request(ModeArbiter.TRANSFER_UNBORROW))
        assertTrue(borrow.awaitingRebuild)
        assertEquals(0, harness.recoveryCalls)
        assertEquals(0, harness.localFrameCalls)
        harness.acknowledge = { true }
        harness.change(ScreenBorrowReplay.request(ModeArbiter.TRANSFER_UNBORROW))
        assertFalse(borrow.awaitingRebuild)
        assertEquals(1, harness.recoveryCalls)
    }

    /** 确认回屏策略明确要求的重试不依赖尚未清除的让屏标记，无返回值。 */
    @Test
    fun explicitRetryStillRebuildsAnAlreadyRestoredScreen() {
        for (merged in listOf(false, true)) {
            val harness = Harness()
            harness.screenReturn = ScreenReturnStrategy.REBUILD_RETRY
            harness.recovery = { RecoveryOutcome.RESTORED }
            harness.queueUiRequest()
            harness.runNextControl()
            if (merged) harness.ownership.enqueueModesAssert(harness.token, "changeModes", requestKeyFrame = false)
            harness.runBackground("takeback-check")
            harness.runNextControl()
            assertEquals(1, harness.recoveryCalls)
            harness.runBackground("takeback-check")
            assertTrue(harness.controlTasks.isEmpty())
        }
    }

    /** 连续两次图标请求在出队前合并时，保留首次从车机接管的动作，不临时让屏，无返回值。 */
    @Test
    fun doubleUiRequestBeforeDispatchDoesNotGiveTheScreenBack() {
        val harness = Harness()
        harness.recovery = {
            harness.modes.onScreenStreamRestored()
            RecoveryOutcome.RESTORED
        }
        harness.change(ScreenBorrowReplay.request(ModeArbiter.TRANSFER_TAKE))
        harness.queueUiRequest()
        harness.queueUiRequest()
        harness.runNextControl()
        assertEquals(1, harness.recoveryCalls)
        assertTrue(harness.controlTasks.isEmpty())
        assertTrue(harness.releasePayloads.isEmpty())
        assertTrue(harness.sleeps.isEmpty())
    }

    /** 验证未启用、未出画、启动期、拒绝、旧轮与应答期间归还均不拆流，无返回值。 */
    @Test
    fun borrowCannotTearDownBeforeLiveAcknowledgement() {
        val normal = Harness()
        normal.change(ScreenBorrowReplay.request())
        normal.change(ScreenBorrowReplay.request(ModeArbiter.TRANSFER_UNBORROW))
        assertEquals(0, normal.recoveryCalls)
        val rejected = Harness().apply { acknowledge = { false } }
        val replaced =
            Harness().apply {
                acknowledge = {
                    connectionCurrent = false
                    true
                }
            }
        val returned =
            Harness().apply {
                acknowledge = {
                    modes.onChangeModes(ScreenBorrowReplay.request(ModeArbiter.TRANSFER_UNBORROW))
                    modes.onChangeModes(ScreenBorrowReplay.request())
                    true
                }
            }
        val starting = Harness().apply { sessionStarting = true }
        val inactive = Harness().apply { videoRunning = false }
        for (harness in listOf(rejected, replaced, returned, starting, inactive)) {
            harness.installHandoff { _, _ -> error("不能拆流") }
            harness.change(ScreenBorrowReplay.request())
            assertFalse(harness.handoff!!.awaitingRebuild)
        }
    }

    /** 验证非目标资源、低约束/低优先级借用与开场持屏不触发，无返回值。 */
    @Test
    fun onlyExplicitHighConstraintScreenBorrowFromPhoneQualifies() {
        val requests =
            listOf(
                ScreenBorrowReplay.request(resource = ModeArbiter.MAIN_AUDIO),
                ScreenBorrowReplay.request(resource = ScreenBorrowReplay.INVALID_SCREEN_ID),
                ScreenBorrowReplay.request(priority = ModeArbiter.PRIORITY_NICE_TO_HAVE),
                ScreenBorrowReplay.request(constraint = ModeArbiter.CONSTRAINT_ANYTIME),
                ScreenBorrowReplay.request(constraint = null),
            )
        for (params in requests) {
            val harness = Harness()
            harness.installHandoff { _, _ -> error("不应拆除非目标流") }
            harness.change(params)
        }
        val initial = Harness()
        initial.modes.applyInitial(ScreenBorrowReplay.request())
        initial.installHandoff { _, _ -> error("启动时车机已持有主屏") }
        initial.change(ScreenBorrowReplay.request())
    }

    /** 验证拆流未获确认时结束本轮，代次已更换时不误断新连接，无返回值。 */
    @Test
    fun failedReleaseEndsOnlyTheOriginalAttempt() {
        for (replaced in listOf(false, true)) {
            val harness = Harness()
            val borrow =
                harness.installHandoff { _, _ ->
                    if (replaced) harness.generation++
                    ScreenHandoffRelease.Outcome.Failed
                }
            harness.change(ScreenBorrowReplay.request())
            assertFalse(borrow.awaitingRebuild)
            assertEquals(!replaced, "FAILED" in harness.logs)
            assertEquals(0, harness.recoveryCalls)
        }
    }

    /** 验证借屏等待时控制通道关闭只收尾一次，恢复、迟到和换轮都不误断，无返回值。 */
    @Test
    fun controlEofEndsOnlyAnUnrestoredBorrowOnThatConnection() {
        val live = Harness()
        val reconnected = Harness()
        val retired = Harness()
        val restored = Harness()
        val open = Harness()
        val normal = Harness()
        for (harness in listOf(live, reconnected, retired, restored, open, normal)) {
            val borrow = harness.installHandoff()
            if (harness !== normal) harness.change(ScreenBorrowReplay.request())
            harness.ownership.onControlChannelClosed(harness.token) { harness !== open }
            harness.ownership.onControlChannelClosed(harness.token) { harness !== open }
            when (harness) {
                reconnected -> harness.generation++
                retired -> harness.installHandoff()
                restored -> borrow.endWait()
            }
            harness.runNextControl()
            harness.runNextControl()
            assertEquals(if (harness === live) 1 else 0, harness.logs.count { it == "FAILED" })
        }
        assertFalse(live.handoff!!.awaitingRebuild)
    }

    /** 验证归还未获确认、显示退出或恢复失败都不会挂在等待中，无返回值。 */
    @Test
    fun rejectedReturnAndLostDashboardEndTheBorrow() {
        for (outcome in listOf(null, RecoveryOutcome.ABORTED, RecoveryOutcome.FAILED)) {
            val harness = Harness()
            val borrow = harness.installHandoff()
            harness.change(ScreenBorrowReplay.request())
            harness.videoRunning = false
            harness.acknowledge = { outcome != null }
            harness.recovery = { checkNotNull(outcome) }
            harness.change(ScreenBorrowReplay.request(ModeArbiter.TRANSFER_UNBORROW))
            assertFalse(borrow.awaitingRebuild)
            assertTrue("FAILED" in harness.logs)
            assertEquals(0, harness.localFrameCalls)
        }
    }

    /** 验证原先的手动返回车机流程能重建流，无返回值。 */
    @Test
    fun requestUiAfterReturningToCarRestoresStreamAndClearsRelinquished() {
        val h = Harness()
        h.modes.onUserReturnedToCar()
        assertFalse(h.modes.phoneOwnsScreen)
        val ui =
            h.modes.onUserRequestedUi(takeAudio = false)
        assertTrue("归还后重新进入要求重建", ui.rebuildStream)
        assertFalse("主屏本归车机时不需要先让出", ui.retake)

        h.recovery = {
            h.modes.onScreenStreamRestored()
            RecoveryOutcome.RESTORED
        }
        h.ownership.enqueueModesAssert(
            h.token,
            "requestUI",
            requestKeyFrame = ui.allowed,
            retakeScreen = ui.retake,
            rebuildStream =
                ScreenReturnPolicy.rebuildStream(h.screenReturn, ui.rebuildStream),
        )
        h.runNextControl()

        assertEquals(1, h.recoveryCalls)
        assertEquals(1, h.reprimeCount)
        assertTrue(h.modes.phoneOwnsScreen)
        assertEquals("恢复后调度 3 秒检查", 1, h.backgroundTasks.size)
        assertTrue(h.logs.any { it.startsWith("EVENT: requestUI → modesChanged 已应答") })

        // 恢复已清 relinquished：再次 requestUI（主屏仍归手机）不再要求重建
        assertFalse(h.modes.onUserRequestedUi(takeAudio = false).rebuildStream)
    }

    @Test
    fun abortedRestoreKeepsRelinquishedPending() {
        val h = Harness()
        h.modes.onUserReturnedToCar()
        val ui = h.modes.onUserRequestedUi(takeAudio = false)
        h.recovery = { RecoveryOutcome.ABORTED }
        h.ownership.enqueueModesAssert(
            h.token,
            "requestUI",
            requestKeyFrame = ui.allowed,
            rebuildStream =
                ScreenReturnPolicy.rebuildStream(h.screenReturn, ui.rebuildStream),
        )
        h.runNextControl()
        assertEquals(1, h.recoveryCalls)
        assertEquals("ABORTED 不清理归还标记", 0, h.reprimeCount)
        assertTrue("恢复未成功，仍要求重建", h.modes.onUserRequestedUi(takeAudio = false).rebuildStream)
    }

    @Test
    fun alreadyOwningScreenRetakesByReleasingFirst() {
        val h = Harness()
        val ui = h.modes.onUserRequestedUi(takeAudio = false)
        assertTrue("主屏本就归手机", ui.retake)
        h.ownership.enqueueModesAssert(h.token, "requestUI", requestKeyFrame = true, retakeScreen = ui.retake)
        h.runNextControl()

        assertEquals(listOf(true to 7L, false to 7L), h.assertCalls)
        assertEquals("让出成功固定间隔 200ms", listOf(200L), h.sleeps)
        assertEquals("让出报文声明主屏归车机", ModeArbiter.Entity.ACCESSORY.code, h.releasePayloads.single().first()["entity"])
        assertTrue("让出只改报文，不改内部归属", h.modes.phoneOwnsScreen)
    }

    @Test
    fun highConstraintNeverIsNotTaken() {
        val h = Harness()
        h.modes.applyInitial(
            mapOf(
                "resources" to
                    listOf(
                        mapOf(
                            "resourceID" to ModeArbiter.SCREEN,
                            "transferType" to ModeArbiter.TRANSFER_TAKE,
                            "transferPriority" to ModeArbiter.CONSTRAINT_NEVER,
                            "takeConstraint" to ModeArbiter.CONSTRAINT_NEVER,
                        ),
                    ),
            ),
        )
        assertFalse(h.modes.phoneOwnsScreen)
        val ui = h.modes.onUserRequestedUi(takeAudio = false)
        assertFalse("约束高于 userInitiated 不抢", ui.allowed)
        assertFalse(ui.retake)

        h.ownership.enqueueModesAssert(h.token, "requestUI", requestKeyFrame = ui.allowed, retakeScreen = ui.retake)
        h.runNextControl()
        assertTrue("asserted=false 时不重建/不补帧", h.recoveryCalls == 0 && h.localFrameCalls == 0)
        assertTrue(h.controlTasks.isEmpty())
    }

    @Test
    fun threeSecondCheckUsesStrategyAtExpiryNotAtRequest() {
        val h = Harness()
        h.screenReturn = ScreenReturnStrategy.OFF
        h.ownership.enqueueModesAssert(h.token, "requestUI", requestKeyFrame = true)
        h.runNextControl()
        assertEquals("请求时 OFF 也会先安排检查", 1, h.backgroundTasks.size)

        h.screenReturn = ScreenReturnStrategy.REBUILD_RETRY
        h.runBackground("takeback-check")
        assertTrue(
            "3 秒到期才读策略：窗口内切到 REBUILD_RETRY 后应触发重建",
            h.logs.contains("PASSAT: 策略「失败后重建一次」——拿回主屏车机没反应，重建主屏流重试"),
        )
        assertEquals(1, h.controlTasks.size)
    }

    @Test
    fun enabledStreamingInviteReconnectsCapturedClientAndDebounces() {
        val h = Harness()
        h.reconnectEnabled = true
        h.clock = 20_000L
        h.ownership.onStreamingInvite(h.token)
        assertEquals(1, h.backgroundTasks.size)

        // 后台任务尚未执行时客户端已更替：组件仍用捕获的 client，不换最新
        h.currentToken = Any()
        h.runBackground("streaming-invite-reconnect")
        assertEquals(listOf<Any>(h.token), h.reconnects)

        h.clock = 34_999L
        h.ownership.onStreamingInvite(h.token)
        assertTrue(h.logs.any { it.startsWith("CTRL: 推流中收到车机邀请——距上次邀请重连 14999ms") })
        assertTrue(h.backgroundTasks.isEmpty())
    }

    @Test
    fun notEnabledStreamingInviteOnlyLogs() {
        val h = Harness()
        h.reconnectEnabled = false
        h.ownership.onStreamingInvite(h.token)
        assertTrue(h.logs.contains("CTRL: 推流中收到车机邀请——该车机未登记邀请重连，保持当前会话"))
        assertTrue(h.backgroundTasks.isEmpty())
        assertTrue(h.reconnects.isEmpty())
    }

    @Test
    fun nonStreamingInviteNeverReadsDecisionClock() {
        val h = Harness()
        h.videoRunning = false
        val before = h.clock
        h.ownership.onStreamingInvite(h.token)
        assertEquals(before, h.clock)
        assertTrue(h.backgroundTasks.isEmpty())
    }
}
