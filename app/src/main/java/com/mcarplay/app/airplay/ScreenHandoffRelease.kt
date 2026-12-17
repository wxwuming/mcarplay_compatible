/** 单轮主屏让出实验：将资源声明、屏幕流释放与显式归还后的恢复绑定。 */
package com.mcarplay.app.airplay

/**
 * 只在控制队列处理已确认的让屏，不推断归还，不替车机解除资源约束。
 * @constructor 绑定一次屏幕流安装，销毁本轮恢复闭包时一同移除。
 * @param modes 本控制连接的资源仲裁器。
 * @param generation 安装时的连接代次，旧代任务不得影响已重连的客户端。
 * @param release 按让屏身份和控制连接代次仅拆除屏幕流，返回交接结果。
 */
internal class ScreenHandoffRelease(
    /** 提供事件线程最新的主屏让出身份。 */
    private val modes: ModeArbiter,
    /** 本轮安装时的控制连接代次。 */
    val generation: Long,
    /** 在控制队列执行，网络操作不占用资源仲裁锁。 */
    private val release: (Ticket, Long) -> Outcome,
) {
    /** 单次让屏的本地身份令牌，无需保存或记录车机提供的借用标识。 */
    class Ticket

    /** 本轮屏幕流释放操作的互斥结果。 */
    sealed interface Outcome {
        /** 身份、媒体或资源条件不再成立，发送端未动。 */
        data object Skipped : Outcome

        /** 已成功释放，在当前控制连接等待显式归还。 */
        data object Released : Outcome

        /** 已摘除本地发送端但未能完成交接，本轮须收尾。 */
        data object Failed : Outcome
    }

    /** 用 [arbiter] 与 [epoch] 判断是否仍为本轮连接，返回是否匹配。 */
    fun belongsTo(
        arbiter: ModeArbiter,
        epoch: Long,
    ): Boolean = modes === arbiter && generation == epoch

    /** 当前资源让出声明的身份快照；未命中时为空。 */
    val ticket: Ticket? get() = modes.screenHandoffTicket

    /** 最近已尝试释放的让屏身份，避免重复声明时循环拆流。 */
    private var attempted: Ticket? = null

    /** 同步拆流完成与源结束竞态的状态监视器；网络释放回调在锁外执行。 */
    private val stateLock = Any()

    /** 表示网络拆流回调仍在执行，会话保护在回调结束前保持有效。 */
    @Volatile
    private var releaseInProgress = false

    /** 源结束发生在拆流回调期间时，阻止回调返回后重新进入等待。 */
    private var cancelPendingRelease = false

    /** 已开始拆流；显式归还且新发送端发布成功前保持会话等待状态。 */
    @Volatile
    var awaitingRebuild = false
        private set

    /** 已释放或正在释放主屏流的连接状态，供连接保护覆盖网络拆流窗口。 */
    val pending: Boolean get() = awaitingRebuild || releaseInProgress

    /**
     * 在资源声明应答后复核让屏身份，避免迟到应答拆掉已归还或重新让出的屏幕。
     * @param snapshot 发送资源声明前观察到的本地让屏身份。
     * @param epoch 该声明所在的控制连接代次。
     * @return 交接结果，只有成功才保留等待状态。
     */
    fun releaseAfterAck(
        snapshot: Ticket?,
        epoch: Long,
    ): Outcome {
        synchronized(stateLock) {
            if (epoch != generation ||
                snapshot == null ||
                snapshot !== ticket ||
                attempted === snapshot ||
                awaitingRebuild ||
                releaseInProgress ||
                modes.phoneOwnsScreen
            ) {
                return Outcome.Skipped
            }
            attempted = snapshot
            releaseInProgress = true
            cancelPendingRelease = false
        }
        var result: Outcome = Outcome.Skipped
        var completed = false
        var cancelled = false
        try {
            result = release(checkNotNull(snapshot), generation)
            completed = true
        } finally {
            synchronized(stateLock) {
                cancelled = cancelPendingRelease
                awaitingRebuild = completed && result == Outcome.Released && !cancelled
                releaseInProgress = false
                cancelPendingRelease = false
            }
        }
        return if (cancelled && result == Outcome.Released) Outcome.Skipped else result
    }

    /** 交接成功或本轮失败后解除等待，不改变资源仲裁归属，无返回值。 */
    fun endWait() {
        synchronized(stateLock) {
            awaitingRebuild = false
            if (releaseInProgress) cancelPendingRelease = true
        }
    }
}
