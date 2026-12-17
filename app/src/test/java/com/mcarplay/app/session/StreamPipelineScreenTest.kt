/** 回放主屏发送端的替换、输出观察和回滚，验证回屏期间的实例隔离。 */
package com.mcarplay.app.session

import android.app.Application
import com.mcarplay.app.airplay.AirPlayClient
import com.mcarplay.app.airplay.AirPlayLivenessMonitor
import com.mcarplay.app.airplay.AirPlayRecordLifecycleTest
import com.mcarplay.app.carlife.CarLifeSession
import com.mcarplay.app.carlife.CarLifeSessionRegistry
import com.mcarplay.app.session.StreamPipelineTestSupport.cipher
import com.mcarplay.app.session.StreamPipelineTestSupport.client
import com.mcarplay.app.session.StreamPipelineTestSupport.plan
import com.mcarplay.app.session.StreamPipelineTestSupport.readyPort
import com.mcarplay.app.session.StreamPipelineTestSupport.sender
import com.mcarplay.app.session.StreamPipelineTestSupport.setSenderRunning
import com.mcarplay.app.session.StreamPipelineTestSupport.withDataServer
import com.mcarplay.app.video.VideoSender
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 2g-2 J 层：`StreamPipeline` 的发送端槽与主屏流重建三态/原子回滚。
 *
 * 端口全部为假实现；只在需要 `openDataPort()` 成功的分支起一个本机回环端口，
 * 不触达设备或实车。真实 [VideoSender] 用来观察停止与身份。
 */
class StreamPipelineScreenTest {
    private val ports = FakeStreamPorts()
    private val pipeline = StreamPipeline(ports)
    private val client = client()
    private val hooks = RecordingScreenHooks()
    private val session = pipeline.newFormalSession(Application())

    /** 当前发送端才能读取计划中的后台送帧许可，退役回调不能借用新发送端的许可，无返回值。 */
    @Test
    @Suppress("UNCHECKED_CAST")
    fun backgroundPermissionBelongsOnlyToThePublishedSender() {
        var permissionCalls = 0
        val configured =
            plan(hooks, continueBorrow = {
                permissionCalls++
                true
            })
        val stale = pipeline.newScreenSender(configured, unreachableStream())
        val active = pipeline.newScreenSender(configured, unreachableStream())
        val permission = VideoSender::class.java.getDeclaredField("continueScreenBorrow").apply { isAccessible = true }
        pipeline.sender = active
        assertFalse((permission.get(stale) as () -> Boolean).invoke())
        assertEquals(0, permissionCalls)
        assertTrue((permission.get(active) as () -> Boolean).invoke())
        pipeline.sender = null
        assertFalse((permission.get(active) as () -> Boolean).invoke())
        assertEquals(1, permissionCalls)
    }

    @Test
    fun senderSlotReadsAndWritesThroughComponent() {
        assertNull(pipeline.sender)
        val first = sender()
        pipeline.sender = first
        assertSame(first, pipeline.sender)
        pipeline.sender = null
        assertNull(pipeline.sender)
    }

    @Test
    fun abortsBeforeAnySideEffectWhenScopeInactive() {
        val port = FakeRecoveryPort().apply { scopeActive = false }
        val original = prepare(port)

        assertEquals(ScreenRecoveryResult.ABORTED, recover())

        assertSame(original, pipeline.sender)
        assertSame(original, pipeline.currentOutput()!!.sender)
        assertEquals(emptyList<String>(), port.calls)
        assertFalse(original.isRunning)
    }

    @Test
    fun abortsWhenOutputSlotIsEmpty() {
        val port = FakeRecoveryPort()
        val original = sender()
        pipeline.claim(CarLifeSessionRegistry.Owner.FORMAL, session)
        pipeline.sender = original
        pipeline.installRecovery(plan(hooks), client, { session }, null, "display", "a", port)

        assertEquals(ScreenRecoveryResult.ABORTED, recover())

        assertSame(original, pipeline.sender)
        assertNull(pipeline.currentOutput())
        assertTrue(port.calls.isEmpty())
    }

    @Test
    fun abortsWhenSenderSlotIsEmpty() {
        val port = FakeRecoveryPort()
        val original = sender()
        pipeline.claim(CarLifeSessionRegistry.Owner.FORMAL, session)
        pipeline.publishOutput("a", original)
        pipeline.installRecovery(plan(hooks), client, { session }, null, "display", "a", port)

        assertEquals(ScreenRecoveryResult.ABORTED, recover())

        assertNull(pipeline.sender)
        assertSame(original, pipeline.currentOutput()!!.sender)
        assertTrue(port.calls.isEmpty())
    }

    @Test
    fun abortsWhenClientIsNoLongerCurrent() {
        val port = FakeRecoveryPort().apply { currentClientMatches = false }
        val original = prepare(port)

        assertEquals(ScreenRecoveryResult.ABORTED, recover())

        assertSame(original, pipeline.sender)
        assertSame(original, pipeline.currentOutput()!!.sender)
        assertTrue(port.calls.isEmpty())
    }

    @Test
    fun abortsWhenFormalSessionBindingChanged() {
        val port = FakeRecoveryPort()
        val original = prepare(port, carLife = { null })

        assertEquals(ScreenRecoveryResult.ABORTED, recover())

        assertSame(original, pipeline.sender)
        assertTrue(port.calls.isEmpty())
    }

    @Test
    fun abortsWhenScreenNoLongerOwnedByPhone() {
        val port = FakeRecoveryPort().apply { phoneOwns = false }
        val original = prepare(port)

        assertEquals(ScreenRecoveryResult.ABORTED, recover())

        assertSame(original, pipeline.sender)
        assertTrue(port.calls.isEmpty())
    }

    @Test
    fun failsAndLeavesBothSlotsEmptyWhenTeardownFails() {
        val port = FakeRecoveryPort().apply { teardownResult = false }
        prepare(port, originalRunning = true)

        assertEquals(ScreenRecoveryResult.FAILED, recover())

        assertNull(pipeline.sender)
        assertNull(pipeline.currentOutput())
        assertEquals(listOf("teardown"), port.calls)
        assertTrue("恢复必须经控制器锁端口", ports.lockCalls >= 1)
    }

    @Test
    fun abortsWhenScopeIsLostDuringTeardown() {
        val port =
            FakeRecoveryPort().apply {
                onTeardown = { scopeActive = false }
            }
        prepare(port)

        assertEquals(ScreenRecoveryResult.ABORTED, recover())

        assertNull(pipeline.sender)
        assertNull(pipeline.currentOutput())
        assertEquals(listOf("teardown"), port.calls)
    }

    /** 验证回屏重建被再次借屏中断后可在下一次归还时继续，无返回值。 */
    @Test
    fun resumesInterruptedRebuildWhenReceiverReturnsScreenAgain() {
        withDataServer { dataServer ->
            val port = readyPort(dataServer).apply { onTeardown = { phoneOwns = false } }
            prepare(port, rebuildOnResourceReturn = true)

            assertEquals(ScreenRecoveryResult.ABORTED, recover())
            assertNull(pipeline.sender)
            assertNull(pipeline.currentOutput())

            port.onTeardown = {}
            port.phoneOwns = true
            assertEquals(ScreenRecoveryResult.RESTORED, recover())
            try {
                assertSame(pipeline.sender, pipeline.currentOutput()!!.sender)
                assertEquals(listOf("teardown", "teardown", "run", "record", "restored"), port.calls)
            } finally {
                pipeline.sender?.stop()
            }
        }
    }

    @Test
    fun failsWhenRunScreenStreamReturnsNull() {
        val port = FakeRecoveryPort().apply { screenInfo = null }
        prepare(port)

        assertEquals(ScreenRecoveryResult.FAILED, recover())

        assertNull(pipeline.sender)
        assertNull(pipeline.currentOutput())
        assertEquals(listOf("teardown", "run"), port.calls)
    }

    @Test
    fun abortsAndStopsReplacementWhenClientChangesBeforePublish() {
        val port =
            FakeRecoveryPort().apply {
                screenInfo = unreachableStream()
                onRun = { currentClientMatches = false }
            }
        prepare(port)

        assertEquals(ScreenRecoveryResult.ABORTED, recover())

        assertNull(pipeline.sender)
        assertNull(pipeline.currentOutput())
        assertEquals(listOf("teardown", "run"), port.calls)
    }

    @Test
    fun failsWhenDataPortCannotOpen() {
        val port = FakeRecoveryPort().apply { screenInfo = unreachableStream() }
        prepare(port)

        assertEquals(ScreenRecoveryResult.FAILED, recover())

        assertNull(pipeline.sender)
        assertNull(pipeline.currentOutput())
        assertEquals(listOf("teardown", "run"), port.calls)
    }

    /** 验证会话激活失败时回滚已经发布的新发送端，无返回值。 */
    @Test
    fun failsAndRollsBackReplacementWhenRecordFails() {
        withDataServer { dataServer ->
            val port = readyPort(dataServer).apply { recordResult = false }
            prepare(port)

            assertEquals(ScreenRecoveryResult.FAILED, recover())

            assertNull(pipeline.sender)
            assertNull(pipeline.currentOutput())
            assertEquals(listOf("teardown", "run", "record"), port.calls)
            assertTrue("失败回滚必须经控制器锁端口", ports.lockCalls >= 2)
        }
    }

    /** 验证未开启借屏实验时的正常重建也要等到持屏且实际写帧才解除暂停，无返回值。 */
    @Test
    fun replacementWaitsForAnOwnedWriteAndCanSuspendAgain() {
        withDataServer { server ->
            val port = readyPort(server)
            prepare(port)
            hooks.onScreenOutputSuspended(true)
            assertEquals(ScreenRecoveryResult.RESTORED, recover())
            val replacement = checkNotNull(pipeline.sender)
            try {
                assertEquals(listOf(true), hooks.suspended)
                port.phoneOwns = false
                invokeVideoCallback(replacement, "onVideoFrameSent", StreamPipelineTestSupport.idr.size)
                assertEquals(listOf(true), hooks.suspended)
                port.phoneOwns = true
                invokeVideoCallback(replacement, "onVideoFrameSent", StreamPipelineTestSupport.idr.size)
                invokeVideoCallback(replacement, "onVideoFrameSent", StreamPipelineTestSupport.slice.size)
                assertEquals(listOf(true, false), hooks.suspended)
                invokeVideoBooleanCallback(replacement, "onScreenOutputSuspended", true)
                assertEquals(listOf(true, false, true), hooks.suspended)
            } finally {
                replacement.stop()
            }
        }
    }

    /** 验证只记录当前发送端写出的帧，旧发送端结束仍走独立清理回调，无返回值。 */
    @Test
    fun activeScreenSenderForwardsVideoActivityAndEndToClientMonitor() {
        AirPlayRecordLifecycleTest.Peer().use { peer ->
            val endpoint =
                com.mcarplay.app.iap2.Iap2SenderSession.CarPlayEndpoint(
                    ssid = "test",
                    passphrase = "",
                    channel = 0,
                    securityType = 0,
                    airPlayPort = peer.port,
                    deviceIdentifier = null,
                    publicKey = null,
                    sourceVersion = null,
                    ipAddresses = listOf("127.0.0.1"),
                )
            val liveClient = AirPlayClient(endpoint, log = {})
            try {
                assertTrue(liveClient.reconnect())
                ports.client = liveClient

                val stale = pipeline.newScreenSender(plan(hooks), AirPlayClient.ScreenStreamInfo(1L, 9, cipher()))
                val active = pipeline.newScreenSender(plan(hooks), AirPlayClient.ScreenStreamInfo(2L, 9, cipher()))
                pipeline.sender = active

                // Stale sender callbacks must not affect active client's media liveness
                invokeVideoCallback(stale, "onVideoFrameSent", 512)
                assertEquals(
                    AirPlayLivenessMonitor.State.IDLE,
                    liveClient.livenessSnapshot().channels[AirPlayLivenessMonitor.Channel.MEDIA_STREAM]?.state,
                )
                invokeVideoCallback(stale, "onEnded")
                assertFalse(liveClient.livenessSnapshot().confirmedDisconnected)

                // Active sender forwards frame activity & termination
                invokeVideoCallback(active, "onVideoFrameSent", 1024)
                assertEquals(
                    AirPlayLivenessMonitor.State.HEALTHY,
                    liveClient.livenessSnapshot().channels[AirPlayLivenessMonitor.Channel.MEDIA_STREAM]?.state,
                )
                invokeVideoCallback(active, "onEnded")
                val endedSnap = liveClient.livenessSnapshot()
                assertEquals(AirPlayLivenessMonitor.State.CONFIRMED_DISCONNECTED, endedSnap.overallState)
                assertEquals(AirPlayLivenessMonitor.Channel.MEDIA_STREAM, endedSnap.dominantChannel)
                assertEquals("video_ended", endedSnap.confirmedDisconnectReason)
                assertEquals(listOf(1024), hooks.frames)
                assertEquals(listOf(stale, active), hooks.ended)
            } finally {
                liveClient.close()
            }
        }
    }

    /** 验证旧发送端的暂停不影响当前连接，放行但未写出的帧不能解除暂停，无返回值。 */
    @Test
    fun activeScreenSenderForwardsScreenPauseAndResumeToClientMonitor() {
        AirPlayRecordLifecycleTest.Peer().use { peer ->
            val endpoint =
                com.mcarplay.app.iap2.Iap2SenderSession.CarPlayEndpoint(
                    ssid = "test",
                    passphrase = "",
                    channel = 0,
                    securityType = 0,
                    airPlayPort = peer.port,
                    deviceIdentifier = null,
                    publicKey = null,
                    sourceVersion = null,
                    ipAddresses = listOf("127.0.0.1"),
                )
            val liveClient = AirPlayClient(endpoint, log = {})
            val clock =
                java.util.concurrent.atomic
                    .AtomicLong(1_000L)
            liveClient.configureLivenessForTest(nowMillis = { clock.get() })
            try {
                assertTrue(liveClient.reconnect())
                ports.client = liveClient

                val stale = pipeline.newScreenSender(plan(hooks), AirPlayClient.ScreenStreamInfo(1L, 9, cipher()))
                val active = pipeline.newScreenSender(plan(hooks), AirPlayClient.ScreenStreamInfo(2L, 9, cipher()))
                pipeline.sender = active

                invokeVideoCallback(active, "onVideoFrameSent", 512)
                assertEquals(
                    AirPlayLivenessMonitor.State.HEALTHY,
                    liveClient.livenessSnapshot().channels[AirPlayLivenessMonitor.Channel.MEDIA_STREAM]?.state,
                )

                // Stale sender pause must not suspend active client monitor
                invokeVideoBooleanCallback(stale, "onScreenOutputSuspended", true)
                assertTrue(hooks.suspended.isEmpty())
                assertEquals(
                    AirPlayLivenessMonitor.State.HEALTHY,
                    liveClient.livenessSnapshot().channels[AirPlayLivenessMonitor.Channel.MEDIA_STREAM]?.state,
                )

                // Active sender pause suspends watchdog across long silence; resume restores HEALTHY with silentMs=0
                invokeVideoBooleanCallback(active, "onScreenOutputSuspended", true)
                clock.set(200_000L)
                val pausedSnap = liveClient.livenessSnapshot()
                assertEquals(AirPlayLivenessMonitor.State.HEALTHY, pausedSnap.overallState)
                assertEquals(AirPlayLivenessMonitor.State.IDLE, pausedSnap.channels[AirPlayLivenessMonitor.Channel.MEDIA_STREAM]?.state)

                invokeVideoBooleanCallback(active, "onScreenOutputSuspended", false)
                assertEquals(listOf(true), hooks.suspended)
                assertEquals(
                    AirPlayLivenessMonitor.State.IDLE,
                    liveClient.livenessSnapshot().channels[AirPlayLivenessMonitor.Channel.MEDIA_STREAM]?.state,
                )
                invokeVideoCallback(active, "onVideoFrameSent", StreamPipelineTestSupport.idr.size)
                val resumedMedia = liveClient.livenessSnapshot().channels[AirPlayLivenessMonitor.Channel.MEDIA_STREAM]
                assertEquals(AirPlayLivenessMonitor.State.HEALTHY, resumedMedia?.state)
                assertEquals(0L, resumedMedia?.silentMs)
                assertEquals(listOf(true, false), hooks.suspended)
            } finally {
                liveClient.close()
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun invokeVideoBooleanCallback(
        target: VideoSender,
        fieldName: String,
        arg: Boolean,
    ) {
        val field = VideoSender::class.java.getDeclaredField(fieldName).apply { isAccessible = true }
        val callback = field.get(target) as (Boolean) -> Unit
        callback.invoke(arg)
    }

    @Suppress("UNCHECKED_CAST")
    private fun invokeVideoCallback(
        target: VideoSender,
        fieldName: String,
        arg: Int? = null,
    ) {
        val field = VideoSender::class.java.getDeclaredField(fieldName).apply { isAccessible = true }
        val callback = field.get(target)
        if (arg != null) {
            (callback as (Int) -> Unit).invoke(arg)
        } else {
            (callback as () -> Unit).invoke()
        }
    }

    private fun unreachableStream(): AirPlayClient.ScreenStreamInfo = AirPlayClient.ScreenStreamInfo(7L, 9, cipher())

    /**
     * 安装恢复闭包并预先发布输出。
     * @param port 模拟主屏归属和协商的端口。
     * @param originalRunning 旧发送端是否已启动。
     * @param carLife 获取当前绑定的 CarLife 源。
     * @param rebuildOnResourceReturn 是否使用资源归还时自动重建的策略。
     * @return 用于检查停止与替换的原发送端。
     */
    private fun prepare(
        port: FakeRecoveryPort,
        originalRunning: Boolean = false,
        carLife: () -> CarLifeSession? = { session },
        rebuildOnResourceReturn: Boolean = false,
    ): VideoSender {
        val original = sender()
        if (originalRunning) setSenderRunning(original, true)
        pipeline.claim(CarLifeSessionRegistry.Owner.FORMAL, session)
        pipeline.sender = original
        pipeline.publishOutput("a", original)
        val screenPlan = plan(hooks, phoneOwnsScreen = { port.phoneOwns })
        pipeline.installRecovery(screenPlan, client, carLife, null, "display", "a", port, rebuildOnResourceReturn)
        return original
    }

    private fun recover(): ScreenRecoveryResult = pipeline.recoveryOrNull()!!.invoke()
}
