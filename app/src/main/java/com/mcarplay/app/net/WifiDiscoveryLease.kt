/** 跟踪一次无线端点发现所使用的网络，禁止跨绑定复用发现结果。 */
package com.mcarplay.app.net

/**
 * 只在发现线程使用的绑定快照，不持有热点密码，不操作系统默认网络。
 * @constructor 捕获一次发现所依赖的网络请求和绑定代次。
 * @property privateSsid 仅应用专属请求记录目标热点；其他绑定为 null。
 * @property ownsRequest 原网络请求是否仍有效。
 * @property renewed 原请求重新取得可用 Wi-Fi 时捕获其新代次，否则返回 null。
 * @property interrupted 初始绑定是否已丢失或被替换；一旦失效就不能复用旧端点。
 * @property retireIfLost 仅撤回尚未恢复的原专属请求，成功撤回时返回 true。
 */
internal class WifiDiscoveryLease(
    private val privateSsid: String?,
    val ownsRequest: () -> Boolean,
    val renewed: () -> WifiDiscoveryLease?,
    val interrupted: () -> Boolean,
    val retireIfLost: () -> Boolean,
) {
    /** 检查专属请求目标。@param ssid 本轮车机热点。@return 是否为指定热点的专属请求。 */
    fun isPrivateFor(ssid: String): Boolean = ssid.isNotBlank() && privateSsid == ssid

    /**
     * 等待同一专属请求自行恢复；仅在明确同意后允许一次专属重试。
     * @param ssid 本轮车机端点提供的热点名。
     * @param cancelled 轮次失效、目标改变或用户取消时为 true。
     * @param sleep 可被轮次取消打断的等待，参数为毫秒。
     * @param confirm 向用户询问是否重新申请专属网络，参数用于撤销已无必要的询问。
     * @param retry 仅重试原目标专属请求，不得切换系统网络。
     * @return 恢复时的确切绑定；未恢复、换请求或用户拒绝时为 null。
     */
    fun recover(
        ssid: String,
        cancelled: () -> Boolean,
        sleep: (Long) -> Boolean,
        confirm: (() -> Boolean) -> Boolean,
        retry: () -> WifiDiscoveryLease?,
    ): WifiDiscoveryLease? {
        if (!isPrivateFor(ssid) || !interrupted()) return null
        repeat(REBIND_POLLS) {
            if (cancelled() || !ownsRequest()) return null
            renewed()?.let { return it }
            if (!sleep(REBIND_POLL_MS)) return null
        }
        if (cancelled() || !ownsRequest()) return null
        renewed()?.let { return it }
        val accepted = confirm { cancelled() || !ownsRequest() || renewed() != null }
        if (cancelled() || !ownsRequest()) return null
        return renewed() ?: if (accepted) retry() else null
    }

    private companion object {
        /** 发现阶段等待原请求恢复的检查间隔，单位毫秒。 */
        const val REBIND_POLL_MS = 100L

        /** 原请求最多等待两秒，不无限阻塞蓝牙交接。 */
        const val REBIND_POLLS = 20
    }
}
