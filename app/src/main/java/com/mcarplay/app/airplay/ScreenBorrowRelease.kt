/** 单轮主屏借用实验：把车机借用、资源声明应答与屏幕流重建配成一次交接。 */
package com.mcarplay.app.airplay

/**
 * 只在控制队列处理已确认的借用，不推断归还，不替车机解除高优先级约束。
 * @constructor 绑定一次屏幕流安装，销毁本轮恢复闭包时一同移除。
 * @param modes 本控制连接的资源仲裁器。
 * @param generation 安装时的连接代次，旧代任务不得影响已重连的客户端。
 * @param release 按借用身份和控制连接代次仅拆除屏幕流，返回交接结果。
 */
internal class ScreenBorrowRelease(
    /** 提供事件线程最新的借用身份。 */
    private val modes: ModeArbiter,
    /** 本轮安装所绑定的控制连接代次。 */
    val generation: Long,
    /** 在控制队列执行，网络操作不占用资源仲裁锁。 */
    private val release: (Ticket, Long) -> Outcome,
) {
    /** 单次借屏的身份令牌，完全本地生成，无需保存或记录 borrowID。 */
    class Ticket

    /** 本轮借用操作的互斥结果。 */
    sealed interface Outcome {
        /** 身份、媒体或资源条件不再成立，发送端未动。 */
        data object Skipped : Outcome

        /** 已成功释放，在当前控制连接等待显式归还。 */
        data object Released : Outcome

        /** 已摘除本地发送端但未能完成交接，本轮须收尾。 */
        data object Failed : Outcome
    }

    /** 用 [arbiter] 与 [epoch] 判断是否为安装此交接的同一控制连接，返回匹配结果。 */
    fun belongsTo(
        arbiter: ModeArbiter,
        epoch: Long,
    ): Boolean = modes === arbiter && generation == epoch

    /** 当前借用的应答前快照，未命中时为空。 */
    val ticket: Ticket? get() = modes.screenBorrowTicket

    /** 最近尝试过的借用，重复声明和失败都不循环拆流。 */
    private var attempted: Ticket? = null

    /** 已开始拆流；收到有效归还且新发送端发布成功前保持会话。 */
    @Volatile
    var awaitingRebuild = false
        private set

    /**
     * 应答后复核借用身份，避免迟到的应答拆掉已归还或重新借出的屏幕。
     * @param snapshot 发送资源声明前观察到的本地借用身份。
     * @param epoch 该声明所在的控制连接代次。
     * @return 交接结果，只有成功才保留等待状态。
     */
    fun releaseAfterAck(
        snapshot: Ticket?,
        epoch: Long,
    ): Outcome {
        if (epoch != generation ||
            snapshot == null ||
            snapshot !== ticket ||
            attempted === snapshot ||
            awaitingRebuild ||
            modes.phoneOwnsScreen
        ) {
            return Outcome.Skipped
        }
        attempted = snapshot
        awaitingRebuild = true
        val result = release(snapshot, generation)
        awaitingRebuild = result == Outcome.Released
        return result
    }

    /** 交接成功或本轮失败后解除等待，不改变资源仲裁归属，无返回值。 */
    fun endWait() {
        awaitingRebuild = false
    }
}
