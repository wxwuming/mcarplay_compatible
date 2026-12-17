/** 用本地屏幕数据口验证持屏、临时借屏和归还时的真实写帧顺序。 */
package com.mcarplay.app.video

import com.mcarplay.app.airplay.ModeArbiter
import com.mcarplay.app.airplay.ScreenBorrowReplay
import com.mcarplay.app.airplay.StreamFrameCipher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class VideoScreenOwnershipTest {
    /** 回放借用、保持、显式归还和普通接管，验证未接管主屏且归还后先写配置再写完整 IDR，无返回值。 */
    @Test
    fun activeLoanKeepsWritingWithoutClaimingScreenAndReturnReprimesTheStream() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { receiver ->
            val modes = ModeArbiter()
            val configsBeforeFrame = CopyOnWriteArrayList<Long>()
            val sizes = CopyOnWriteArrayList<Int>()
            val pauses = CopyOnWriteArrayList<Boolean>()
            val requests = AtomicInteger()
            val logs = CopyOnWriteArrayList<String>()
            val clock = AtomicLong(ScreenOutputGate.DEFAULT_KEY_FRAME_RETRY_MS)
            val sender =
                VideoSender(
                    receiver.inetAddress.hostAddress!!,
                    receiver.localPort,
                    StreamFrameCipher.ChaCha(ByteArray(KEY_BYTES)),
                    WIDTH,
                    HEIGHT,
                    log = { logs += it },
                    externalVideoSource =
                        object : ExternalVideoSource {
                            /** 记录本地请求并返回成功。 */
                            override fun requestKeyFrame(): Boolean = requests.incrementAndGet() > 0
                        },
                    phoneOwnsScreen = { modes.phoneOwnsScreen },
                    continueScreenBorrow = { modes.screenBorrowTicket != null },
                    onVideoFrameSent = { sizes += it },
                    onScreenOutputSuspended = { pauses += it },
                    uptimeMs = clock::get,
                )
            sender.onVideoConfigSent = { _, _ -> configsBeforeFrame += sender.framesSentTotal }
            try {
                assertTrue(sender.start {})
                receiver.accept().use {
                    assertTrue(sender.submitExternalFrame(keyFrame(0)))
                    awaitFrames(sender, 1)
                    modes.onChangeModes(ScreenBorrowReplay.request())
                    val borrowed = modes.resourcesPayload()
                    assertTrue(sender.submitExternalFrame(pFrame(1)))
                    assertTrue(sender.submitExternalFrame(keyFrame(2)))
                    awaitFrames(sender, 3)
                    assertFalse(modes.onUserRequestedUi().allowed)
                    assertFalse(modes.phoneOwnsScreen)
                    assertEquals(borrowed, modes.resourcesPayload())
                    assertEquals(0L, sender.screenFramesSkippedTotal)
                    assertFalse(pauses.contains(true))
                    assertEquals(1, logs.count { it.contains("借屏持续送帧已放行") })
                    clock.addAndGet(NO_INPUT_MS)
                    sender.sampleOutputHealthForTest()
                    assertTrue(logs.any { it.contains("视频输出停滞") && it.contains("无输入") })

                    modes.onChangeModes(ScreenBorrowReplay.request(ModeArbiter.TRANSFER_UNBORROW))
                    assertTrue(sender.submitExternalFrame(pFrame(3)))
                    awaitSkipped(sender, 1)
                    awaitCondition { requests.get() == 1 }
                    assertEquals(3L, sender.framesSentTotal)
                    assertTrue(sender.submitExternalFrame(keyFrame(4, inlineSets = false)))
                    awaitFrames(sender, 4)
                    awaitCondition { sizes.size == 4 }
                    assertEquals(listOf(0L, 3L), configsBeforeFrame)
                    assertEquals("恢复 IDR 应补齐与首帧相同的 SPS/PPS", sizes.first(), sizes.last())
                    assertFalse(pauses.contains(true))

                    modes.onChangeModes(ScreenBorrowReplay.request())
                    assertTrue(sender.submitExternalFrame(pFrame(5)))
                    awaitFrames(sender, 5)
                    modes.onChangeModes(ScreenBorrowReplay.request(ModeArbiter.TRANSFER_TAKE))
                    assertTrue(sender.submitExternalFrame(keyFrame(6)))
                    awaitSkipped(sender, 2)
                    awaitCondition { pauses.last() }
                    assertEquals(5L, sender.framesSentTotal)
                }
            } finally {
                sender.stop()
            }
        }
    }

    /** 首帧前的借屏和持屏读取异常都必须拒绝后台输出，无返回值。 */
    @Test
    fun coldSenderAndFailedOwnershipCheckNeverUseBackgroundPermission() {
        for (fail in listOf(false, true)) {
            val sender =
                VideoSender(
                    "127.0.0.1",
                    1,
                    StreamFrameCipher.ChaCha(ByteArray(KEY_BYTES)),
                    WIDTH,
                    HEIGHT,
                    log = {},
                    phoneOwnsScreen = { if (fail) error("no ownership") else false },
                    continueScreenBorrow = { throw AssertionError("cold sender cannot use a ticket") },
                )
            assertFalse(sender.admitScreenFrame(keyFrame = true, passthrough = false))
            assertEquals(1L, sender.screenFramesSkippedTotal)
        }
    }

    /** 热发送端失去许可、读取异常或已收尾时均回到暂停，无返回值。 */
    @Test
    fun activeSenderLosesBackgroundPermissionOnFailureRevocationAndShutdown() {
        for (failure in listOf("revoked", "error", "quiescing", "stopped")) {
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { receiver ->
                val owns = AtomicBoolean(true)
                var throwPermission = false
                val allowed = AtomicBoolean(true)
                val sender =
                    admissionOnlySender(owns, receiver.localPort) {
                        if (throwPermission) error("no permission")
                        allowed.get()
                    }
                try {
                    assertTrue(sender.start {})
                    receiver.accept().use {
                        assertTrue(sender.submitExternalFrame(keyFrame(0)))
                        awaitFrames(sender, 1)
                        owns.set(false)
                        assertTrue(sender.admitScreenFrame(keyFrame = false, passthrough = true))
                        when (failure) {
                            "revoked" -> allowed.set(false)
                            "error" -> throwPermission = true
                            "quiescing" -> sender.quiesceForOrderlyStop()
                            "stopped" -> sender.stop()
                        }
                        assertFalse(sender.admitScreenFrame(keyFrame = true, passthrough = true))
                        assertEquals(1L, sender.framesSentTotal)
                        assertFalse(sender.isPassthroughReprimePending)
                    }
                } finally {
                    sender.stop()
                }
            }
        }
    }

    /** 编码门控无论归还时先到 P 还是 IDR，都只设置编码配置重发标记，无返回值。 */
    @Test
    fun backgroundEncoderReturnAlwaysReprimesItsOwnConfiguration() {
        for (directIdr in listOf(false, true)) {
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { receiver ->
                val owns = AtomicBoolean(true)
                val sender = admissionOnlySender(owns, receiver.localPort) { true }
                try {
                    assertTrue(sender.start {})
                    receiver.accept().use {
                        assertTrue(sender.submitExternalFrame(keyFrame(0)))
                        awaitFrames(sender, 1)
                        owns.set(false)
                        assertTrue(sender.admitScreenFrame(keyFrame = false, passthrough = false))
                        assertFalse(sender.isEncoderReprimePending)
                        owns.set(true)
                        assertEquals(directIdr, sender.admitScreenFrame(keyFrame = directIdr, passthrough = false))
                        assertTrue(sender.isEncoderReprimePending)
                        assertFalse(sender.isPassthroughReprimePending)
                    }
                } finally {
                    sender.stop()
                }
            }
        }
    }

    @Test
    fun senderPausesWhileCarOwnsScreenAndRetriesTheIdrRequest() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { receiver ->
            val phoneOwnsScreen = AtomicBoolean(true)
            val nowMs = AtomicLong()
            val keyFrameRequestCount = AtomicInteger()
            val firstRequestFailed = CountDownLatch(1)
            val secondRequestSucceeded = CountDownLatch(1)
            val screenPaused = CountDownLatch(1)
            val screenResumed = CountDownLatch(1)
            val screenStates = CopyOnWriteArrayList<Boolean>()
            val ended = CountDownLatch(1)
            val sender =
                VideoSender(
                    "127.0.0.1",
                    receiver.localPort,
                    StreamFrameCipher.ChaCha(ByteArray(KEY_BYTES)),
                    WIDTH,
                    HEIGHT,
                    log = {},
                    onEnded = { ended.countDown() },
                    externalVideoSource =
                        object : ExternalVideoSource {
                            override fun requestKeyFrame(): Boolean =
                                when (keyFrameRequestCount.incrementAndGet()) {
                                    1 -> {
                                        firstRequestFailed.countDown()
                                        false
                                    }

                                    2 -> {
                                        secondRequestSucceeded.countDown()
                                        true
                                    }

                                    else -> true
                                }
                        },
                    phoneOwnsScreen = { phoneOwnsScreen.get() },
                    onScreenOutputSuspended = { suspended ->
                        screenStates.add(suspended)
                        if (suspended) {
                            screenPaused.countDown()
                        } else if (screenPaused.count == 0L) {
                            screenResumed.countDown()
                        }
                    },
                    uptimeMs = { nowMs.get() },
                )
            try {
                assertTrue(sender.start {})
                receiver.accept().use {
                    assertTrue(sender.submitExternalFrame(keyFrame(0)))
                    awaitFrames(sender, 1)

                    phoneOwnsScreen.set(false)
                    assertTrue(sender.submitExternalFrame(pFrame(1)))
                    assertTrue(sender.submitExternalFrame(keyFrame(2)))
                    awaitSkipped(sender, 2)
                    assertTrue(screenPaused.await(2, TimeUnit.SECONDS))
                    assertEquals("No video frame may reach the car while it owns the screen", 1L, sender.framesSentTotal)

                    phoneOwnsScreen.set(true)
                    nowMs.set(1_000)
                    assertTrue(sender.submitExternalFrame(pFrame(3)))
                    assertTrue(firstRequestFailed.await(2, TimeUnit.SECONDS))
                    awaitSkipped(sender, 3)
                    assertEquals("A P frame after screen return must wait for a new IDR", 1L, sender.framesSentTotal)

                    nowMs.addAndGet(ScreenOutputGate.DEFAULT_KEY_FRAME_RETRY_MS)
                    assertTrue(sender.submitExternalFrame(pFrame(4)))
                    assertTrue("A failed IDR request must be retried", secondRequestSucceeded.await(2, TimeUnit.SECONDS))
                    awaitSkipped(sender, 4)
                    assertEquals("Retrying the IDR request must not leak video frames", 1L, sender.framesSentTotal)

                    assertTrue(sender.submitExternalFrame(keyFrame(5)))
                    awaitFrames(sender, 2)
                    assertTrue("Screen diagnostics must resume only after the fresh IDR", screenResumed.await(2, TimeUnit.SECONDS))
                    assertTrue(screenStates.contains(true))
                    assertFalse(screenStates.last())
                    assertTrue("P frames may resume after the first new IDR", sender.submitExternalFrame(pFrame(6)))
                    awaitFrames(sender, 3)
                }
            } finally {
                sender.stop()
                assertTrue(ended.await(2, TimeUnit.SECONDS))
            }
        }
    }

    @Test
    fun encoderPathResumesWithAFreshVideoConfig() {
        val ownsScreen = AtomicBoolean(false)
        val sender = admissionOnlySender(ownsScreen)

        assertFalse(sender.admitScreenFrame(keyFrame = true, passthrough = false))
        assertFalse("Pausing must not arm a resume reprime", sender.isEncoderReprimePending)

        ownsScreen.set(true)
        assertFalse("P frames after return must wait for a fresh IDR", sender.admitScreenFrame(keyFrame = false, passthrough = false))
        assertTrue("Encoder path must re-send VideoConfig when output resumes", sender.isEncoderReprimePending)
        assertFalse("Encoder path must not arm the passthrough parameter-set reprime", sender.isPassthroughReprimePending)

        assertTrue(sender.admitScreenFrame(keyFrame = true, passthrough = false))
    }

    /** 用归属 [phoneOwnsScreen]、本地端口 [dataPort] 及借屏许可 [continueBorrow] 返回测试发送端。 */
    private fun admissionOnlySender(
        phoneOwnsScreen: AtomicBoolean,
        dataPort: Int = 1,
        continueBorrow: () -> Boolean = { false },
    ): VideoSender =
        VideoSender(
            "127.0.0.1",
            dataPort,
            StreamFrameCipher.ChaCha(ByteArray(KEY_BYTES)),
            WIDTH,
            HEIGHT,
            log = {},
            externalVideoSource =
                object : ExternalVideoSource {
                    override fun requestKeyFrame(): Boolean = true
                },
            phoneOwnsScreen = { phoneOwnsScreen.get() },
            continueScreenBorrow = continueBorrow,
            uptimeMs = { 0 },
        )

    private fun awaitSkipped(
        sender: VideoSender,
        expected: Long,
    ) {
        awaitCondition { sender.screenFramesSkippedTotal >= expected }
        assertEquals(expected, sender.screenFramesSkippedTotal)
    }

    private fun awaitFrames(
        sender: VideoSender,
        expected: Long,
    ) {
        awaitCondition { sender.framesSentTotal >= expected }
        assertEquals(expected, sender.framesSentTotal)
    }

    private fun awaitCondition(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (System.nanoTime() < deadline && !condition()) {
            Thread.sleep(10)
        }
        assertTrue("Timed out waiting for video sender state", condition())
    }

    /** 用时间戳 [timestampUs] 和内联参数集选项 [inlineSets] 返回带缓存参数的测试 IDR。 */
    private fun keyFrame(
        timestampUs: Long,
        inlineSets: Boolean = true,
    ): ExternalVideoFrame {
        val slice = byteArrayOf(0x65, 0x88.toByte(), 0x84.toByte())
        return ExternalVideoFrame(
            if (inlineSets) accessUnit(slice) else START_CODE + slice,
            keyFrame = true,
            timestampUs = timestampUs,
            sps = byteArrayOf(0x67, 0x42, 0, 0x1f),
            pps = byteArrayOf(0x68, 0xce.toByte(), 6, 0xe2.toByte()),
        )
    }

    private fun pFrame(timestampUs: Long): ExternalVideoFrame =
        ExternalVideoFrame(
            accessUnit(byteArrayOf(0x41, 0x9a.toByte(), 0x22)),
            keyFrame = false,
            timestampUs = timestampUs,
        )

    private fun accessUnit(slice: ByteArray): ByteArray =
        listOf(
            byteArrayOf(0x67, 0x42, 0, 0x1f),
            byteArrayOf(0x68, 0xce.toByte(), 6, 0xe2.toByte()),
            slice,
        ).fold(ByteArray(0)) { bytes, nal -> bytes + START_CODE + nal }

    private companion object {
        /** 本地回环流密钥的字节数。 */
        const val KEY_BYTES = 32

        /** 测试画布宽度，单位像素。 */
        const val WIDTH = 640

        /** 测试画布高度，单位像素。 */
        const val HEIGHT = 480

        /** 超过无输入告警线的模拟空闲时长，单位毫秒。 */
        const val NO_INPUT_MS = 6_000L

        /** Annex B 单个 NAL 的四字节起始码。 */
        val START_CODE = byteArrayOf(0, 0, 0, 1)
    }
}
