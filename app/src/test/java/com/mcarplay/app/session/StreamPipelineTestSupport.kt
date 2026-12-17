/** 为主屏生命周期测试提供可记录网络操作和控制器状态的替身。 */
package com.mcarplay.app.session

import com.mcarplay.app.airplay.AirPlayClient
import com.mcarplay.app.airplay.StreamFrameCipher
import com.mcarplay.app.audio.CarLifeAudioBridge
import com.mcarplay.app.carlife.CarLifeSession
import com.mcarplay.app.carlife.CarLifeVideoAccessUnit
import com.mcarplay.app.diagnostics.DiagnosticCode
import com.mcarplay.app.iap2.Iap2SenderSession
import com.mcarplay.app.video.ExternalVideoSource
import com.mcarplay.app.video.VideoSender
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean

/** [StreamPipeline] 的测试替身端口：记录日志、时间线与模式重申，不在装配期触碰 Android。 */
internal class FakeStreamPorts : CarLifeStreamPorts {
    val logs = mutableListOf<String>()
    val notes = mutableListOf<Pair<String, String>>()
    val media = mutableListOf<Triple<String, Boolean, Int>>()
    val finishes = mutableListOf<Finish>()
    var sourceFrames = 0
    var client: AirPlayClient? = null
    var bridge: CarLifeAudioBridge? = null

    /** 交接等待期间结束的 CarLife 输出对应的诊断轮次。 */
    val suspendedCarLifeEnds = mutableListOf<String>()

    data class Finish(
        val attempt: String,
        val code: DiagnosticCode,
        val failed: Boolean,
        val detail: String,
    )

    override fun log(line: String) {
        logs += line
    }

    override fun timelineSourceFrame(attempt: String) {
        sourceFrames++
    }

    override fun timelineNote(
        attempt: String,
        note: String,
    ) {
        notes += attempt to note
    }

    override fun timelineMedia(
        attempt: String,
        video: Boolean,
        bytes: Int,
    ) {
        media += Triple(attempt, video, bytes)
    }

    override fun timelineFinish(
        attempt: String,
        code: DiagnosticCode,
        failed: Boolean,
        detail: String,
    ) {
        finishes += Finish(attempt, code, failed, detail)
    }

    override fun currentClient(): AirPlayClient? = client

    override fun enqueueModesAssert(
        client: AirPlayClient,
        reason: String,
        requestKeyFrame: Boolean,
    ) {
        // 2g-1 不驱动回原车路径：需要 AirPlayClient 真实实例，留待 2g-2 的恢复测试。
    }

    override fun nativeBridge(): CarLifeAudioBridge? = bridge

    /**
     * 记录交接等待中已结束的 CarLife 源轮次。
     * @param attempt 结束源对应的诊断轮次。
     * @return 无；将轮次追加到测试记录中。
     */
    override fun onSuspendedCarLifeEnded(attempt: String) {
        suspendedCarLifeEnds += attempt
    }

    /** 测试里复用同一把监视器，验证恢复闭包确实经端口加锁而不是裸 synchronized(this)。 */
    val controllerLock = Any()

    /** 在线程进入控制器锁之前通知并发回归测试。 */
    @Volatile
    var onControllerLockRequest: (() -> Unit)? = null

    var lockCalls = 0

    override fun <T> withControllerLock(block: () -> T): T {
        onControllerLockRequest?.invoke()
        return synchronized(controllerLock) {
            lockCalls++
            block()
        }
    }
}

/** 2g-1 单测共用的 H.264 样本与 sender/session 构造。 */
internal object StreamPipelineTestSupport {
    /** 绑定本机回环端口时由操作系统分配空闲端口。 */
    private const val AUTO_PORT = 0

    /** 允许同一测试在不读取数据的情况下连续打开的回环连接数。 */
    private const val DATA_BACKLOG = 5

    /** 测试中用于标识模拟主屏连接的本地编号。 */
    private const val SCREEN_CONNECTION_ID = 7L

    /** 打开临时回环数据端口交给 [block]，结束后自动关闭，无返回值。 */
    fun withDataServer(block: (ServerSocket) -> Unit) {
        ServerSocket(AUTO_PORT, DATA_BACKLOG, InetAddress.getByName("127.0.0.1")).use(block)
    }

    /** 返回协商结果指向 [dataServer] 的主屏恢复端口。 */
    fun readyPort(dataServer: ServerSocket): FakeRecoveryPort =
        FakeRecoveryPort().apply {
            screenInfo = AirPlayClient.ScreenStreamInfo(SCREEN_CONNECTION_ID, dataServer.localPort, cipher())
        }

    /** 1280×720 baseline SPS（与 CarLifeVideoParserTest 同源，`spsDimensions` 可解析）。 */
    val sps720: ByteArray =
        byteArrayOf(
            0x67,
            0x42,
            0x80.toByte(),
            0x1F,
            0xDA.toByte(),
            0x01,
            0x40,
            0x16,
            0xE9.toByte(),
            0xA8.toByte(),
            0x28,
            0x30,
        )
    val pps: ByteArray = byteArrayOf(0x68, 0xCE.toByte(), 0x3C, 0x80.toByte())
    val idr: ByteArray = byteArrayOf(0x65, 0x88.toByte(), 0x84.toByte())
    val slice: ByteArray = byteArrayOf(0x41, 0x9A.toByte())

    fun annexB(vararg nals: ByteArray): ByteArray = nals.fold(ByteArray(0)) { acc, nal -> acc + byteArrayOf(0, 0, 0, 1) + nal }

    fun accessUnit(
        data: ByteArray,
        keyFrame: Boolean,
        sps: ByteArray? = sps720,
        ppsBytes: ByteArray? = pps,
    ): CarLifeVideoAccessUnit = CarLifeVideoAccessUnit(timestamp = 1, data = data, keyFrame = keyFrame, sps = sps, pps = ppsBytes)

    fun idrUnit(): CarLifeVideoAccessUnit = accessUnit(annexB(sps720, pps, idr), keyFrame = true)

    /** 真实 [VideoSender]（JVM 可构造）；[running] 控制 `submitExternalFrame` 是否接受帧。 */
    fun sender(running: Boolean = false): VideoSender {
        val sender =
            VideoSender(
                host = "127.0.0.1",
                dataPort = 9,
                frameCipher = StreamFrameCipher.AesCtr(ByteArray(16), ByteArray(16)),
                width = 1280,
                height = 720,
                targetFps = 30,
                log = {},
                externalVideoSource =
                    object : ExternalVideoSource {
                        override fun requestKeyFrame(): Boolean = true
                    },
            )
        if (running) setSenderRunning(sender, true)
        return sender
    }

    fun setSenderRunning(
        sender: VideoSender,
        value: Boolean,
    ) {
        val field = VideoSender::class.java.getDeclaredField("running").apply { isAccessible = true }
        (field.get(sender) as AtomicBoolean).set(value)
    }

    /**
     * 为屏幕交接测试设置模拟发送端已成功写出的帧数。
     * @param sender 被修改发送计数的测试发送端。
     * @param value 用于满足交接准入条件的已发送帧数。
     * @return 无；仅修改测试发送端的私有帧计数。
     */
    fun setFramesSent(
        sender: VideoSender,
        value: Long,
    ) {
        VideoSender::class.java
            .getDeclaredField("framesSent")
            .apply { isAccessible = true }
            .setLong(sender, value)
    }

    fun setSessionRunning(
        session: CarLifeSession,
        value: Boolean,
    ) {
        val field = CarLifeSession::class.java.getDeclaredField("running").apply { isAccessible = true }
        (field.get(session) as AtomicBoolean).set(value)
    }

    fun cipher(): StreamFrameCipher = StreamFrameCipher.AesCtr(ByteArray(16), ByteArray(16))

    /** 最小 [AirPlayClient]（不连接网络）：2g-2 恢复闭包只把它当作本轮身份令牌。 */
    fun client(): AirPlayClient {
        val endpoint =
            Iap2SenderSession.CarPlayEndpoint(
                "test",
                "",
                0,
                0,
                1,
                null,
                null,
                null,
                listOf("127.0.0.1"),
            )
        return AirPlayClient(endpoint, log = {})
    }

    /** 用 [hooks] 记录输出，按 [width]、[height] 像素、实时归属 [phoneOwnsScreen] 与借用许可 [continueBorrow] 返回发送计划。 */
    fun plan(
        hooks: ScreenSenderHooks,
        width: Int = 1280,
        height: Int = 720,
        phoneOwnsScreen: () -> Boolean = { true },
        continueBorrow: () -> Boolean = { false },
    ): ScreenSenderPlan =
        ScreenSenderPlan(
            host = "127.0.0.1",
            width = width,
            height = height,
            targetFps = 30,
            keepAliveWithStats = false,
            receiverMaxFps = 30,
            externalVideoSource =
                object : ExternalVideoSource {
                    override fun requestKeyFrame(): Boolean = true
                },
            phoneOwnsScreen = phoneOwnsScreen,
            continueScreenBorrow = continueBorrow,
            hooks = hooks,
        )
}

/** 记录发送端回调的测试钩子。 */
internal class RecordingScreenHooks : ScreenSenderHooks {
    val suspended = mutableListOf<Boolean>()
    val frames = mutableListOf<Int>()
    val ended = mutableListOf<VideoSender>()
    val configs = mutableListOf<Pair<Int, Int>>()

    override fun onScreenOutputSuspended(suspended: Boolean) {
        this.suspended += suspended
    }

    override fun newVideoFrameObserver(): (bytes: Int) -> Unit = { bytes -> frames += bytes }

    override fun newVideoConfigObserver(): ((width: Int, height: Int) -> Unit)? = { width, height -> configs += width to height }

    override fun onEnded(sender: VideoSender) {
        ended += sender
    }
}

/** 可编排的恢复端口：记录调用顺序，按字段返回各叶子的结果。 */
internal class FakeRecoveryPort : ScreenRecoveryPort {
    var scopeActive = true
    var currentClientMatches = true
    var clientCancelled = false
    var phoneOwns = true
    var teardownResult = true
    var recordResult = true
    var screenInfo: AirPlayClient.ScreenStreamInfo? = null

    val calls = mutableListOf<String>()
    var onTeardown: (() -> Unit)? = null
    var onRun: (() -> Unit)? = null

    override fun isScopeActive(): Boolean = scopeActive

    override fun isCurrentClient(client: AirPlayClient): Boolean = currentClientMatches

    override fun isClientCancelled(client: AirPlayClient): Boolean = clientCancelled

    override fun phoneOwnsScreen(client: AirPlayClient): Boolean = phoneOwns

    /** 记录 [client] 的屏幕拆除及可选借屏代次 [expectedEpoch]，返回模拟应答。 */
    override fun teardownScreenStream(
        client: AirPlayClient,
        expectedEpoch: Long?,
    ): Boolean {
        calls += if (expectedEpoch == null) "teardown" else "handoff:$expectedEpoch"
        onTeardown?.invoke()
        return teardownResult
    }

    override fun runScreenStream(
        client: AirPlayClient,
        sessionKey: ByteArray?,
        displayUuid: String?,
    ): AirPlayClient.ScreenStreamInfo? {
        calls += "run"
        onRun?.invoke()
        return screenInfo
    }

    override fun record(client: AirPlayClient): Boolean {
        calls += "record"
        return recordResult
    }

    override fun onScreenStreamRestored(client: AirPlayClient) {
        calls += "restored"
    }
}
