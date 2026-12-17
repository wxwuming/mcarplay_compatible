/** 主屏发送端与真实回环数据端口的交接、重建和退役回归。 */
package com.mcarplay.app.session

import android.app.Application
import com.mcarplay.app.airplay.ModeArbiter
import com.mcarplay.app.airplay.ScreenBorrowReplay
import com.mcarplay.app.airplay.ScreenHandoffRelease
import com.mcarplay.app.carlife.CarLifeAudioEvent
import com.mcarplay.app.carlife.CarLifeChannel
import com.mcarplay.app.carlife.CarLifeSessionRegistry
import com.mcarplay.app.session.StreamPipelineTestSupport.client
import com.mcarplay.app.session.StreamPipelineTestSupport.plan
import com.mcarplay.app.session.StreamPipelineTestSupport.readyPort
import com.mcarplay.app.session.StreamPipelineTestSupport.sender
import com.mcarplay.app.session.StreamPipelineTestSupport.setFramesSent
import com.mcarplay.app.session.StreamPipelineTestSupport.setSenderRunning
import com.mcarplay.app.session.StreamPipelineTestSupport.withDataServer
import com.mcarplay.app.video.VideoSender
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Phase 2g-2 I 层：用真实 `VideoSender` + 本机回环数据端口串起「恢复重建 → 重新发布输出」，
 * 并验证旧 CarLife 源迟到 `onEnded` 不会停掉恢复后的新一轮发送端（B-18）。
 *
 * 不触达设备、实车或车机；数据端口只是接受 TCP 连接的本机回环端口。
 */
class StreamPipelineIntegrationTest {
    private val ports = FakeStreamPorts()
    private val pipeline = StreamPipeline(ports)
    private val client = client()
    private val hooks = RecordingScreenHooks()
    private val session = pipeline.newFormalSession(Application())

    /** 自绘屏替身：记录编码器交接，回环推流用 JVM 外部源替代硬件编码。 */
    private class Dashboard : DashboardScreenRecovery {
        /** 当前会话是否还持有显示。 */
        var current = true

        /** 接受编码器分离的次数。 */
        var detachCount = 0

        /** 归还时实际接入的发送端。 */
        var attached: VideoSender? = null

        /** 返回显示的模拟生命周期状态。 */
        override fun isCurrent(): Boolean = current

        /** 记录分离并返回成功。 */
        override fun detachEncoder(): Boolean {
            detachCount++
            return true
        }

        /** 启动回环 [sender] 并记录绑定，返回启动结果。 */
        override fun attachEncoder(sender: VideoSender): Boolean {
            attached = sender
            return sender.start {}
        }
    }

    /** 本轮保留的自绘显示，不由 CarWith 持有。 */
    private val dashboard = Dashboard()

    @Test
    fun recoveryRebuildsSenderAndReattachesOutput() {
        withDataServer { dataServer ->
            val port = readyPort(dataServer)
            val original = install(port, running = true)

            assertEquals(ScreenRecoveryResult.RESTORED, recover())

            assertFalse("旧发送端必须已停止", original.isRunning)
            val replacement = pipeline.sender
            assertNotSame(original, replacement)
            assertTrue("重建后的发送端必须已启动", replacement!!.isRunning)
            assertSame("输出槽必须指向新发送端", replacement, pipeline.currentOutput()!!.sender)
            assertEquals(
                listOf("teardown", "run", "record", "restored"),
                port.calls,
            )
            replacement.stop()
        }
    }

    /** 验证主动拆除旧发送端后仍能从空槽重建，保留自绘显示和本轮会话，无返回值。 */
    @Test
    fun borrowDetachesOnlyTheActiveVideoAndReturnCanStartFromEmptySlot() {
        withDataServer { server ->
            val port = readyPort(server)
            val previous = installDashboard(port)
            val handoff = checkNotNull(pipeline.screenHandoff)
            client.modes.onChangeModes(ScreenBorrowReplay.request())
            port.phoneOwns = false
            val epoch = client.connectionGeneration
            assertEquals(ScreenHandoffRelease.Outcome.Released, handoff.releaseAfterAck(handoff.ticket, epoch))
            assertEquals(listOf("handoff:$epoch"), port.calls)
            assertEquals(1, dashboard.detachCount)
            assertFalse(previous.isRunning)
            assertNull(pipeline.sender)
            assertNull(pipeline.currentOutput())
            assertNull(pipeline.currentFormalSession())
            assertTrue(hooks.suspended.last())
            assertEquals(ScreenRecoveryResult.ABORTED, recover())
            client.modes.onChangeModes(ScreenBorrowReplay.request(ModeArbiter.TRANSFER_UNBORROW))
            port.phoneOwns = true
            assertEquals(ScreenRecoveryResult.RESTORED, recover())
            handoff.endWait()
            val replacement = checkNotNull(pipeline.sender)
            try {
                assertTrue(replacement.isRunning)
                assertSame(replacement, dashboard.attached)
                assertEquals(1, dashboard.detachCount)
                assertNull(pipeline.outputSender())
                assertNull(pipeline.currentFormalSession())
                pipeline.clearRecovery()
                assertNull(pipeline.screenHandoff)
            } finally {
                replacement.stop()
            }
        }
    }

    /** 验证普通 TAKE 的显式实验只释放屏幕流，并在车机 UNTAKE 后恢复自绘发送端。 */
    @Test
    fun ordinaryTakeReleasesDashboardStreamAndUntakeRestoresIt() {
        withDataServer { server ->
            val port = readyPort(server)
            val previous = installDashboard(port)
            val handoff = checkNotNull(pipeline.screenHandoff)
            val epoch = client.connectionGeneration
            client.modes.onChangeModes(ScreenBorrowReplay.request(ModeArbiter.TRANSFER_TAKE))
            port.phoneOwns = false

            assertEquals(ScreenHandoffRelease.Outcome.Released, handoff.releaseAfterAck(handoff.ticket, epoch))
            assertEquals(listOf("handoff:$epoch"), port.calls)
            assertFalse(previous.isRunning)
            assertNull(pipeline.sender)
            assertTrue(client.modes.phoneOwnsAudio)

            client.modes.onChangeModes(ScreenBorrowReplay.request(ModeArbiter.TRANSFER_UNTAKE))
            port.phoneOwns = true
            assertEquals(ScreenRecoveryResult.RESTORED, recover())
            handoff.endWait()

            val replacement = checkNotNull(pipeline.sender)
            try {
                assertTrue(replacement.isRunning)
                assertSame(replacement, dashboard.attached)
                assertEquals(
                    listOf("handoff:$epoch", "teardown", "run", "record", "restored"),
                    port.calls,
                )
            } finally {
                replacement.stop()
            }
        }
    }

    /** 验证出首帧前的高约束借屏不拆除正在启动的发送端，无返回值。 */
    @Test
    fun beforeFirstFrameBorrowDoesNotDetachTheSender() {
        val port = FakeRecoveryPort().apply { phoneOwns = false }
        val original = installDashboard(port, firstFrame = false)
        try {
            client.modes.onChangeModes(ScreenBorrowReplay.request())
            val handoff = checkNotNull(pipeline.screenHandoff)
            handoff.releaseAfterAck(handoff.ticket, client.connectionGeneration)
            assertFalse(handoff.awaitingRebuild)
            assertTrue(port.calls.isEmpty())
            assertSame(original, pipeline.sender)
        } finally {
            original.stop()
        }
    }

    /** 验证 CarWith 借屏只暂停下游屏幕输出，显式归还后重新接入仍运行的 CarLife 源。 */
    @Test
    fun carLifeBorrowReleasesOnlyScreenOutputAndRestoresTheLiveSource() {
        assertCarLifeHandoffRoundTrip(
            handoff = ScreenBorrowReplay.request(),
            release = ScreenBorrowReplay.request(ModeArbiter.TRANSFER_UNBORROW),
        )
    }

    /** 验证 CarWith 普通主屏 TAKE 也等待明确 UNTAKE，不停止 CarLife 音频与源会话。 */
    @Test
    fun carLifeTakeReleasesOnlyScreenOutputAndRestoresTheLiveSource() {
        assertCarLifeHandoffRoundTrip(
            handoff = ScreenBorrowReplay.request(ModeArbiter.TRANSFER_TAKE),
            release = ScreenBorrowReplay.request(ModeArbiter.TRANSFER_UNTAKE),
        )
    }

    /** 验证 CarLife 在借屏等待期间结束时清除挂起输出并结束源会话。 */
    @Test
    fun carLifeEndDuringHandoffClearsTheSuspendedOutput() {
        val port = FakeRecoveryPort().apply { phoneOwns = false }
        val original = install(port, running = true, releaseOnHandoff = true)
        val handoff = checkNotNull(pipeline.screenHandoff)
        client.modes.onChangeModes(ScreenBorrowReplay.request())

        assertEquals(ScreenHandoffRelease.Outcome.Released, handoff.releaseAfterAck(handoff.ticket, client.connectionGeneration))
        pipeline.handleEnded(session, "CarWith 通道断开")

        assertFalse(original.isRunning)
        assertNull(pipeline.currentOutput())
        assertNull(pipeline.currentFormalSession())
        assertFalse(handoff.awaitingRebuild)
        assertEquals(listOf("a"), ports.suspendedCarLifeEnds)
    }

    /** 验证 CarLife 先结束并摘除输出时，等待控制器锁的迟到释放不会重建借屏等待状态。 */
    @Test
    fun carLifeEndBeforeReleaseLockSkipsTheHandoff() {
        val port = FakeRecoveryPort().apply { phoneOwns = false }
        val original = install(port, running = true, releaseOnHandoff = true)
        val handoff = checkNotNull(pipeline.screenHandoff)
        client.modes.onChangeModes(ScreenBorrowReplay.request())
        val releaseRequestedLock = CountDownLatch(1)
        ports.onControllerLockRequest = { releaseRequestedLock.countDown() }
        var result: ScreenHandoffRelease.Outcome? = null
        lateinit var releaseThread: Thread

        try {
            synchronized(ports.controllerLock) {
                releaseThread =
                    Thread {
                        result = handoff.releaseAfterAck(handoff.ticket, client.connectionGeneration)
                    }
                releaseThread.start()
                assertTrue(releaseRequestedLock.await(5, TimeUnit.SECONDS))
                pipeline.handleEnded(session, "CarWith 先于屏幕释放结束")
            }
            releaseThread.join(5_000)

            assertFalse(releaseThread.isAlive)
            assertEquals(ScreenHandoffRelease.Outcome.Skipped, result)
            assertFalse(handoff.awaitingRebuild)
            assertFalse(original.isRunning)
            assertSame(original, pipeline.currentOutput()?.sender)
            assertTrue(pipeline.currentOutput()?.sourceEnded == true)
            assertTrue(ports.suspendedCarLifeEnds.isEmpty())
        } finally {
            ports.onControllerLockRequest = null
            original.stop()
        }
    }

    /** 验证源在屏幕拆流期间结束会撤销待提交票据，不能留下无源的归还等待。 */
    @Test
    fun carLifeEndDuringTeardownCancelsThePendingHandoff() {
        val teardownEntered = CountDownLatch(1)
        val allowTeardownToFinish = CountDownLatch(1)
        val port =
            FakeRecoveryPort().apply {
                phoneOwns = false
                onTeardown = {
                    teardownEntered.countDown()
                    assertTrue(allowTeardownToFinish.await(5, TimeUnit.SECONDS))
                }
            }
        val original = install(port, running = true, releaseOnHandoff = true)
        val handoff = checkNotNull(pipeline.screenHandoff)
        client.modes.onChangeModes(ScreenBorrowReplay.request())
        var result: ScreenHandoffRelease.Outcome? = null
        val releaseThread =
            Thread {
                result = handoff.releaseAfterAck(handoff.ticket, client.connectionGeneration)
            }
        releaseThread.start()

        try {
            assertTrue(teardownEntered.await(5, TimeUnit.SECONDS))
            pipeline.handleEnded(session, "CarWith 在屏幕拆流期间结束")
        } finally {
            allowTeardownToFinish.countDown()
            releaseThread.join(5_000)
        }

        assertFalse(releaseThread.isAlive)
        assertEquals(ScreenHandoffRelease.Outcome.Skipped, result)
        assertFalse(handoff.awaitingRebuild)
        assertFalse(handoff.pending)
        assertFalse(original.isRunning)
        assertNull(pipeline.currentOutput())
        assertNull(pipeline.currentFormalSession())
        assertEquals(listOf("a"), ports.suspendedCarLifeEnds)
    }

    /** 验证 UNTAKE 在网络拆流期间归还主屏后仍可完成恢复，无返回值。 */
    @Test
    fun untakeDuringTeardownKeepsRecoveryPending() {
        assertReturnDuringTeardown(ModeArbiter.TRANSFER_BORROW) { port ->
            client.modes.onChangeModes(ScreenBorrowReplay.request(ModeArbiter.TRANSFER_UNTAKE))
            port.phoneOwns = true
        }
    }

    /** 验证 UNBORROW 在网络拆流期间归还主屏后仍可完成恢复，无返回值。 */
    @Test
    fun unborrowDuringTeardownKeepsRecoveryPending() {
        assertReturnDuringTeardown(ModeArbiter.TRANSFER_BORROW) { port ->
            client.modes.onChangeModes(ScreenBorrowReplay.request(ModeArbiter.TRANSFER_UNBORROW))
            port.phoneOwns = true
        }
    }

    /** 验证约束允许的 requestUI 在网络拆流期间归还主屏后仍可完成恢复，无返回值。 */
    @Test
    fun allowedRequestUiDuringTeardownKeepsRecoveryPending() {
        assertReturnDuringTeardown(ModeArbiter.TRANSFER_TAKE) { port ->
            val request = client.modes.onUserRequestedUi(takeAudio = false)
            assertTrue(request.allowed)
            assertTrue(request.rebuildStream)
            port.phoneOwns = true
        }
    }

    /** 验证旧 CarLife 源结束回调不能清除新连接安装的交接对象或停止新发送端。 */
    @Test
    fun staleCarLifeEndCannotClearTheNewHandoff() {
        val port = FakeRecoveryPort().apply { phoneOwns = false }
        val original = install(port, running = true, releaseOnHandoff = true)
        val oldHandoff = checkNotNull(pipeline.screenHandoff)
        pipeline.stopFormal()
        original.stop()
        pipeline.clearRecovery()

        val nextSession = pipeline.newFormalSession(Application())
        assertTrue(pipeline.claim(CarLifeSessionRegistry.Owner.FORMAL, nextSession))
        val nextSender = sender(running = true)
        setFramesSent(nextSender, 1L)
        pipeline.sender = nextSender
        pipeline.publishOutput("next", nextSender)
        pipeline.installRecovery(plan(hooks), client, { nextSession }, null, "display", "next", port, releaseOnHandoff = true)
        val nextHandoff = checkNotNull(pipeline.screenHandoff)
        client.modes.onChangeModes(ScreenBorrowReplay.request())

        pipeline.handleEnded(session, "旧 CarWith 源迟到结束")

        assertNotSame(oldHandoff, nextHandoff)
        assertSame(nextHandoff, pipeline.screenHandoff)
        assertSame(nextSession, pipeline.currentFormalSession())
        assertSame(nextSender, pipeline.outputSender())
        assertTrue(nextSender.isRunning)
        assertTrue(ports.suspendedCarLifeEnds.isEmpty())
        nextSender.stop()
        pipeline.clearRecovery()
    }

    /**
     * 回放 CarWith 源在借屏期间保持音频事件，在显式归还后仅向新发送端恢复视频。
     * @param handoff CarWith 请求接管或临时借用主屏的资源事件。
     * @param release CarWith 明确归还主屏的资源事件。
     */
    private fun assertCarLifeHandoffRoundTrip(
        handoff: Map<String, List<Map<String, Any>>>,
        release: Map<String, List<Map<String, Any>>>,
    ) {
        withDataServer { server ->
            val port = readyPort(server)
            val original = install(port, running = true, releaseOnHandoff = true)
            StreamPipelineTestSupport.setSessionRunning(session, true)
            val handoffController = checkNotNull(pipeline.screenHandoff)
            pipeline.handleAccessUnit(session, StreamPipelineTestSupport.idrUnit())
            assertEquals(1, ports.sourceFrames)
            client.modes.onChangeModes(handoff)
            port.phoneOwns = false

            assertEquals(
                ScreenHandoffRelease.Outcome.Released,
                handoffController.releaseAfterAck(handoffController.ticket, client.connectionGeneration),
            )
            assertFalse(original.isRunning)
            assertSame(session, pipeline.currentFormalSession())
            assertSame(original, pipeline.outputSender())
            assertTrue(pipeline.currentOutput()!!.screenSuspended)
            pipeline.handleAccessUnit(session, StreamPipelineTestSupport.idrUnit())
            pipeline.handleAudioEvent(session, CarLifeChannel.MEDIA, CarLifeAudioEvent.Pcm(byteArrayOf(1, 2), 48_000, 2))
            assertEquals(1, ports.sourceFrames)
            assertEquals(1, ports.media.size)

            client.modes.onChangeModes(release)
            port.phoneOwns = true
            assertEquals(ScreenRecoveryResult.RESTORED, recover())
            handoffController.endWait()
            val replacement = checkNotNull(pipeline.sender)
            try {
                assertTrue(replacement.isRunning)
                assertSame(session, pipeline.currentFormalSession())
                assertSame(replacement, pipeline.outputSender())
                assertFalse(pipeline.currentOutput()!!.screenSuspended)
                pipeline.handleAccessUnit(
                    session,
                    StreamPipelineTestSupport.accessUnit(
                        StreamPipelineTestSupport.annexB(StreamPipelineTestSupport.slice),
                        keyFrame = false,
                        sps = null,
                        ppsBytes = null,
                    ),
                )
                assertEquals(1, ports.sourceFrames)
                pipeline.handleAccessUnit(session, StreamPipelineTestSupport.idrUnit())
                assertEquals(2, ports.sourceFrames)
                assertEquals(1, ports.media.size)
            } finally {
                replacement.stop()
                pipeline.clearRecovery()
            }
        }
    }

    /**
     * 在模拟 RTSP 拆流暂停期间应用 [returnScreen]，验证成功拆流仍登记等待并可重建。
     * @param initialTransfer 用于建立可释放屏幕交接的 TAKE 或 BORROW 操作。
     * @param returnScreen 在屏幕拆流尚未返回时模拟车机归还屏幕的操作。
     * @return 无；断言拆流、交接等待和新发送端恢复顺序。
     */
    private fun assertReturnDuringTeardown(
        initialTransfer: Int,
        returnScreen: (FakeRecoveryPort) -> Unit,
    ) {
        withDataServer { dataServer ->
            val teardownEntered = CountDownLatch(1)
            val allowTeardownToFinish = CountDownLatch(1)
            val port =
                readyPort(dataServer).apply {
                    phoneOwns = false
                    onTeardown = {
                        teardownEntered.countDown()
                        assertTrue(allowTeardownToFinish.await(5, TimeUnit.SECONDS))
                    }
                }
            val original = install(port, running = true, releaseOnHandoff = true)
            client.modes.onChangeModes(ScreenBorrowReplay.request(initialTransfer))
            val handoff = checkNotNull(pipeline.screenHandoff)
            var result: ScreenHandoffRelease.Outcome? = null
            val releaseThread =
                Thread {
                    result = handoff.releaseAfterAck(handoff.ticket, client.connectionGeneration)
                }
            releaseThread.start()

            try {
                assertTrue(teardownEntered.await(5, TimeUnit.SECONDS))
                assertTrue(handoff.pending)
                assertFalse(handoff.awaitingRebuild)
                returnScreen(port)
            } finally {
                allowTeardownToFinish.countDown()
                releaseThread.join(5_000)
            }

            assertFalse(releaseThread.isAlive)
            assertEquals(ScreenHandoffRelease.Outcome.Released, result)
            assertTrue(handoff.pending)
            assertTrue(handoff.awaitingRebuild)
            assertFalse(original.isRunning)
            assertNull(pipeline.sender)
            assertEquals(ScreenRecoveryResult.RESTORED, recover())
            handoff.endWait()
            val replacement = checkNotNull(pipeline.sender)
            try {
                assertTrue(replacement.isRunning)
                assertFalse(handoff.pending)
                assertSame(replacement, pipeline.currentOutput()?.sender)
            } finally {
                replacement.stop()
                pipeline.clearRecovery()
            }
        }
    }

    /** 验证 TEARDOWN 拒绝和超时都会显式报告失败并停止旧发送端，无返回值。 */
    @Test
    fun refusedOrTimedOutReleaseCannotLeaveAnEmptySenderWaiting() {
        for (timeout in listOf(false, true)) {
            val port = FakeRecoveryPort()
            port.phoneOwns = false
            port.teardownResult = false
            if (timeout) port.onTeardown = { throw SocketTimeoutException() }
            val original = installDashboard(port)
            val handoff = checkNotNull(pipeline.screenHandoff)
            client.modes.onChangeModes(ScreenBorrowReplay.request())
            assertEquals(ScreenHandoffRelease.Outcome.Failed, handoff.releaseAfterAck(handoff.ticket, client.connectionGeneration))
            assertFalse(handoff.awaitingRebuild)
            assertFalse(original.isRunning)
            assertNull(pipeline.sender)
            client.modes.onChangeModes(ScreenBorrowReplay.request(ModeArbiter.TRANSFER_UNBORROW))
        }
    }

    /** 验证旧代应答和已经销毁的自绘屏均不会摘除发送端，无返回值。 */
    @Test
    fun lateBorrowDoesNotDetachTheCurrentSender() {
        val port = FakeRecoveryPort().apply { phoneOwns = false }
        val original = installDashboard(port)
        try {
            val handoff = checkNotNull(pipeline.screenHandoff)
            client.modes.onChangeModes(ScreenBorrowReplay.request())
            assertEquals(ScreenHandoffRelease.Outcome.Skipped, handoff.releaseAfterAck(handoff.ticket, client.connectionGeneration - 1))
            dashboard.current = false
            assertEquals(ScreenHandoffRelease.Outcome.Skipped, handoff.releaseAfterAck(handoff.ticket, client.connectionGeneration))
            assertSame(original, pipeline.sender)
            assertEquals(0, dashboard.detachCount)
            assertFalse(handoff.awaitingRebuild)
        } finally {
            original.stop()
        }
    }

    @Test
    fun consecutiveRecoveriesKeepReplacingTheLiveSender() {
        withDataServer { dataServer ->
            val port = readyPort(dataServer)
            install(port, running = true)

            assertEquals(ScreenRecoveryResult.RESTORED, recover())
            val first = pipeline.sender
            assertEquals(ScreenRecoveryResult.RESTORED, recover())
            val second = pipeline.sender

            assertNotSame(first, second)
            assertFalse("第一轮替代发送端必须已停止", first!!.isRunning)
            assertTrue("第二轮替代发送端必须已启动", second!!.isRunning)
            assertSame(second, pipeline.currentOutput()!!.sender)
            assertEquals(
                listOf(
                    "teardown",
                    "run",
                    "record",
                    "restored",
                    "teardown",
                    "run",
                    "record",
                    "restored",
                ),
                port.calls,
            )
            second!!.stop()
        }
    }

    @Test
    fun staleCarLifeEndedAfterRecoveryDoesNotStopNewSender() {
        withDataServer { dataServer ->
            val port = readyPort(dataServer)
            install(port, running = true)
            assertEquals(ScreenRecoveryResult.RESTORED, recover())
            val replacement = pipeline.sender!!

            val staleSession = pipeline.newFormalSession(Application())
            pipeline.handleEnded(staleSession, "旧源迟到结束")

            assertSame("旧源迟到不得换掉当前发送端", replacement, pipeline.sender)
            assertTrue("旧源迟到不得停掉当前发送端", replacement.isRunning)
            assertTrue(ports.logs.any { it == "CARLIFE: 未接入推流的旧会话结束 - 旧源迟到结束" })

            pipeline.handleEnded(session, "会话结束")
            assertFalse("当前会话结束时才停止发送端", replacement.isRunning)
            assertTrue(ports.logs.any { it == "CARLIFE: 会话结束 - 会话结束" })
        }
    }

    /** 用 [port] 绑定自绘显示，按 [firstFrame] 模拟是否已出画，返回旧发送端。 */
    private fun installDashboard(
        port: FakeRecoveryPort,
        firstFrame: Boolean = true,
    ): VideoSender {
        val original = sender(running = true)
        if (firstFrame) setFramesSent(original, 1L)
        pipeline.sender = original
        pipeline.installRecovery(plan(hooks), client, { null }, null, "display", "a", port, dashboard = dashboard, releaseOnHandoff = true)
        return original
    }

    /** 用 [port] 安装恢复操作；按 [running] 与 [releaseOnHandoff] 初始化发送状态和实验，返回原发送端。 */
    private fun install(
        port: FakeRecoveryPort,
        running: Boolean,
        releaseOnHandoff: Boolean = false,
    ): VideoSender {
        val original = sender()
        if (running) {
            setSenderRunning(original, true)
            if (releaseOnHandoff) setFramesSent(original, 1L)
        }
        pipeline.claim(CarLifeSessionRegistry.Owner.FORMAL, session)
        pipeline.sender = original
        pipeline.publishOutput("a", original)
        pipeline.installRecovery(plan(hooks), client, { session }, null, "display", "a", port, releaseOnHandoff = releaseOnHandoff)
        return original
    }

    private fun recover(): ScreenRecoveryResult = pipeline.recoveryOrNull()!!.invoke()
}
