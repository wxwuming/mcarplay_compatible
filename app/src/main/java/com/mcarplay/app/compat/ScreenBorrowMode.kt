/** 借屏时视频策略的互斥偏好值，不代表屏幕资源的实际归属。 */
package com.mcarplay.app.compat

/**
 * 单次连接只能选择一种借屏视频策略，默认继续使用既有暂停行为。
 * @constructor 定义一个可持久化的策略值。
 * @param key 本地设置中的稳定键值。
 */
sealed class ScreenBorrowMode(
    /** 本地持久化与脱敏诊断共用的值，不含车机信息。 */
    val key: String,
) {
    /** 按既有规则暂停视频帧，保留数据口和 keepAlive。 */
    data object PAUSE : ScreenBorrowMode("pause")

    /** 实验：有效临时借屏时维持已开始的视频传输，不改变持屏权。 */
    data object CONTINUE : ScreenBorrowMode("continue")

    /** 车机接管或借用主屏时释放 CarPlay 视频流，明确归还后重建。 */
    data object RELEASE : ScreenBorrowMode("release")

    companion object {
        /** 三种互斥策略，按设置面板展示顺序排列。 */
        val entries: List<ScreenBorrowMode> by lazy { listOf(PAUSE, CONTINUE, RELEASE) }

        /** 从设置值 [key] 返回对应策略，未知或缺失值安全回退为暂停。 */
        fun fromKey(key: String?): ScreenBorrowMode = entries.firstOrNull { it.key == key } ?: PAUSE
    }
}
