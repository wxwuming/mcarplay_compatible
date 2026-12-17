/** 只控制主屏视频帧的放行与解码恢复，不参与屏幕资源仲裁。 */
package com.mcarplay.app.video

/**
 * 主屏视频输出门控：主屏归车机时默认暂停；只有显式允许的临时借用可维持已有传输。
 *
 * 帕萨特 2025（VW4211）2026-11-06 报告：车机通过 `changeModes` 拿走主屏后，mcarplay 仍持续发送
 * CarWith 视频帧；倒车影像期间车机并不显示这路视频。这个门控只影响屏幕视频帧，不关闭 CarPlay、
 * CarWith、音频或屏幕流 socket，keepAlive 仍由 [VideoSender] 照常发送。
 *
 * 非线程安全：由 [VideoSender] 串行调用。
 * @constructor 建立初始正常输出的门控。
 * @param keyFrameRetryMs 归还后两次请求关键帧之间的最小毫秒数。
 */
internal class ScreenOutputGate(
    /** 关键帧重试间隔，单位毫秒。 */
    private val keyFrameRetryMs: Long = DEFAULT_KEY_FRAME_RETRY_MS,
) {
    /** 一次状态变化的目标；只在切换时通知发送端。 */
    sealed class Transition {
        /** 主屏刚归车机，开始暂停视频帧。 */
        data object PAUSED : Transition()

        /** 车机临时借屏，已有视频流仍持续输出。 */
        data object CONTINUING : Transition()

        /** 主屏刚归还手机，等待新的 IDR。 */
        data object RESUMING : Transition()

        /** 正常输出；若刚归还，首个 IDR 已放行。 */
        data object RESUMED : Transition()
    }

    /** 单帧放行结果，供发送端同步诊断和关键帧请求。 */
    data class Decision(
        /** 当前视频帧能否送往既有连接。 */
        val send: Boolean,
        /** 本帧引发的状态变化，未变化时为空。 */
        val transition: Transition? = null,
        /** 本次让屏以来丢弃的帧数。 */
        val skippedThisPause: Long = 0L,
        /** 当前发送端累计丢弃的帧数。 */
        val skippedTotal: Long = 0L,
        /** 调用方现在应请求一个新的 IDR；请求失败时，后续 P 帧会按间隔再次触发。 */
        val requestKeyFrame: Boolean = false,
        /** 本次暂停中的第几次关键帧请求（0 = 本帧不请求）。 */
        val keyFrameRequestAttempt: Int = 0,
    )

    /** 当前门控状态，和上次通知发送端的目标一致。 */
    private var state: Transition = Transition.RESUMED

    /** 本次让屏以来被门控拦下的帧数。 */
    private var skippedThisPause = 0L

    /** 本发送端被门控拦下的总帧数。 */
    private var skippedTotal = 0L

    /** 最近一次请求关键帧的单调时钟毫秒值。 */
    private var lastKeyFrameRequestAtMs: Long? = null

    /** 当前恢复周期已请求关键帧的次数。 */
    private var keyFrameRequestAttempt = 0

    init {
        require(keyFrameRetryMs > 0) { "keyFrameRetryMs must be positive" }
    }

    /** 当前发送端累计跳帧数。 */
    val skippedFramesTotal: Long get() = skippedTotal

    /**
     * 已确认主屏归车机并处于暂停。转码路径可据此停止向编码器喂帧以省功耗；
     * 持续送帧和等待 IDR 时都必须继续喂帧。
     */
    val isSuspended: Boolean get() = state == Transition.PAUSED

    /**
     * 输出被门控主动扣住：完全暂停，或已归还主屏但还在等新的 IDR。
     *
     * 这两段本来就不写视频帧，健康监测不得把它们算成传输停滞；恢复本身由门控每秒重试关键帧。
     */
    val isHoldingOutput: Boolean get() = isSuspended || state == Transition.RESUMING

    /**
     * 对当前帧执行门控，临时借屏不能使已暂停或正在等待 IDR 的流恢复。
     * @param phoneOwnsScreen 手机是否实际持有且可使用主屏。
     * @param keyFrame 当前帧是否为 IDR。
     * @param nowMs 当前单调时钟毫秒值。
     * @param continueBorrow 是否允许当前已出帧的发送端在本次借用中继续传输。
     * @return 当前帧的放行与恢复操作。
     */
    fun admit(
        phoneOwnsScreen: Boolean,
        keyFrame: Boolean,
        nowMs: Long,
        continueBorrow: Boolean = false,
    ): Decision {
        if (!phoneOwnsScreen) {
            val next = if (continueBorrow && !isHoldingOutput) Transition.CONTINUING else Transition.PAUSED
            val transition =
                if (state == next) {
                    null
                } else {
                    state = next
                    skippedThisPause = 0L
                    lastKeyFrameRequestAtMs = null
                    keyFrameRequestAttempt = 0
                    next
                }
            if (isSuspended) skip()
            return Decision(!isSuspended, transition, skippedThisPause, skippedTotal)
        }
        if (state == Transition.RESUMED) return Decision(true, null, skippedThisPause, skippedTotal)
        if (keyFrame) {
            state = Transition.RESUMED
            return Decision(true, Transition.RESUMED, skippedThisPause, skippedTotal)
        }
        val first = state != Transition.RESUMING
        state = Transition.RESUMING
        skip()
        val last = lastKeyFrameRequestAtMs
        val request = last == null || nowMs - last >= keyFrameRetryMs
        if (request) {
            lastKeyFrameRequestAtMs = nowMs
            keyFrameRequestAttempt++
        }
        return Decision(
            send = false,
            transition = if (first) Transition.RESUMING else null,
            skippedThisPause = skippedThisPause,
            skippedTotal = skippedTotal,
            requestKeyFrame = request,
            keyFrameRequestAttempt = if (request) keyFrameRequestAttempt else 0,
        )
    }

    /** 返回当前发送端的累计跳帧和恢复请求摘要。 */
    fun summary(): String =
        "主屏归车机时累计跳过 $skippedTotal 帧，最近一次暂停 $skippedThisPause 帧，" +
            "最近一次暂停请求关键帧 $keyFrameRequestAttempt 次"

    /** 累加本次与总跳帧计数，无返回值。 */
    private fun skip() {
        skippedThisPause++
        skippedTotal++
    }

    companion object {
        /** 等待 IDR 时重试关键帧请求的最小间隔。 */
        const val DEFAULT_KEY_FRAME_RETRY_MS = 1_000L
    }
}
