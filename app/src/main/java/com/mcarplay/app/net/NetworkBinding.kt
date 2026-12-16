/** 维护当前 Wi-Fi 请求与进程绑定的归属，隔离退役回调和旧发现结果。 */
package com.mcarplay.app.net

/**
 * 按请求身份和网络值管理绑定。
 * @constructor 建立单请求绑定槽。
 * @param bindProcess 绑定进程到指定网络，null 表示解绑，返回是否成功。
 * @param isUsable 判断网络是否仍可用于车机通信。
 * @param unregister 发现放弃失效请求后，在绑定锁外注销原回调。
 */
internal class NetworkBinding<N : Any, R : Any>(
    private val bindProcess: (N?) -> Boolean,
    private val isUsable: (N) -> Boolean,
    private val unregister: (R) -> Unit,
) {
    /** 当前请求回调，以对象身份比较。 */
    private var request: R? = null

    /** 当前绑定的网络句柄，允许回调重建等值对象。 */
    private var network: N? = null

    /** 只有专属网络请求才可在发现中断后重试同一目标。 */
    private var privateSsid: String? = null

    /** 每次失去绑定或换网时使旧快照失效，避免轮询期间反复调用 Android 网络服务。 */
    @Volatile
    private var link: Any? = null

    /** current() 主动清掉、但同一请求的 onLost 尚未到达的网络；onLost 到达时仍需通知一次。 */
    private var invalidated: N? = null

    /** 替换请求并清理原绑定。@param next 新回调或 null。@param localSsid 专属请求目标。@return 原回调。 */
    @Synchronized
    fun replaceRequest(
        next: R?,
        localSsid: String? = null,
    ): R? {
        val previous = request
        request = next
        privateSsid = localSsid
        clearNetwork()
        invalidated = null
        return previous
    }

    /** 判断请求归属。@param owner 待核验回调。@return 是否为当前请求。 */
    @Synchronized
    fun isCurrent(owner: R): Boolean = request === owner

    /** 捕获当前发现的绑定，不把同一请求后来获得的新网络视为原链路。@return 本次发现快照。 */
    @Synchronized
    fun discoveryLease(): WifiDiscoveryLease {
        val owner = request
        val initial = link
        return WifiDiscoveryLease(
            privateSsid = privateSsid,
            ownsRequest = { owner != null && isCurrent(owner) },
            renewed = {
                synchronized(this) {
                    if (owner != null && request === owner && current() != null) discoveryLease() else null
                }
            },
            interrupted = { initial == null || link !== initial },
            retireIfLost = { owner != null && retireLostRequest(owner) },
        )
    }

    /** 先作废失效请求再注销，防止旧回调重新绑定。@param owner 发现所属请求。@return 是否已撤回。 */
    private fun retireLostRequest(owner: R): Boolean {
        synchronized(this) {
            if (request !== owner || privateSsid == null || network != null) return false
            replaceRequest(null)
        }
        unregister(owner)
        return true
    }

    /** 绑定新网络。@param owner 请求回调。@param candidate 候选网络。@return 是否成功绑定当前请求。 */
    @Synchronized
    fun bind(
        owner: R,
        candidate: N,
    ): Boolean {
        if (request !== owner || !bindProcess(candidate)) return false
        if (network != candidate) link = Any()
        network = candidate
        invalidated = null
        return true
    }

    /** 处理断开。@param owner 请求回调。@param lost 丢失的网络。@return 是否需要上报本次丢网。 */
    @Synchronized
    fun lost(
        owner: R,
        lost: N,
    ): Boolean {
        if (request !== owner) return false
        if (network == lost) {
            clearNetwork()
            return true
        }
        if (invalidated == lost) {
            invalidated = null
            return true
        }
        return false
    }

    /** 复核网络可用性。@return 仍有效的绑定；无绑定时返回 null。 */
    @Synchronized
    fun current(): N? {
        val current = network ?: return null
        if (!isUsable(current)) {
            clearNetwork()
            invalidated = current
            return null
        }
        return current
    }

    /** 清除进程绑定与发现代次。@return 无返回值。 */
    private fun clearNetwork() {
        if (network == null) return
        link = null
        network = null
        bindProcess(null)
    }
}
