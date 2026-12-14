/** 复用脱敏的主屏切换协议形状，不依赖车机身份、抓包或外部文件。 */
package com.mcarplay.app.airplay

/** 构造主屏借用及其反例的事件参数。 */
internal object ScreenBorrowReplay {
    /** 非整数资源编号，截断后会误命中主屏。 */
    const val INVALID_SCREEN_ID = 1.5

    /**
     * 构造 changeModes 的资源请求。
     * @param transfer 资源操作，默认临时借用。
     * @param resource 资源编号，默认主屏。
     * @param priority 车机请求优先级。
     * @param constraint 归还限制，空值模拟未声明。
     * @return 供仲裁器处理的单条事件参数。
     */
    fun request(
        transfer: Int = ModeArbiter.TRANSFER_BORROW,
        resource: Number = ModeArbiter.SCREEN,
        priority: Int = ModeArbiter.PRIORITY_USER_INITIATED,
        constraint: Int? = ModeArbiter.CONSTRAINT_NEVER,
    ): Map<String, List<Map<String, Any>>> {
        val entry =
            buildMap<String, Any> {
                put("resourceID", resource)
                put("transferType", transfer.toLong())
                put("transferPriority", priority.toLong())
                if (constraint != null) put("unborrowConstraint", constraint.toLong())
                if (transfer == ModeArbiter.TRANSFER_BORROW) put("borrowID", "synthetic-id")
            }
        return mapOf("resources" to listOf(entry))
    }
}
