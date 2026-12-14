/** 按蓝牙服务能力和实际连接结果回放出站退避，验证等待期间仍能接收入站。 */
package com.mcarplay.app.bt

import android.bluetooth.BluetoothDevice
import com.mcarplay.app.architecture.SourceTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID

/** 不依赖车机名称的蓝牙回连策略回归。 */
class InboundWaitPolicyTest {
    /** 测试单调时钟（毫秒）。 */
    private var now = 10_000L

    /** 本次测试的拨号策略。 */
    private val policy = InboundWaitPolicy { now }

    /** 将短服务号 [id] 展开为蓝牙标准 UUID 并返回。 */
    private fun short(id: Int): UUID = UUID.fromString(String.format("0000%04x-0000-1000-8000-00805f9b34fb", id))

    /** 2026-11-02 艾瑞泽 8 雅 SDP（实时查询完成）：无 …caff，带厂商 UUID ec884348。 */
    private val arrizo =
        listOf(
            short(0x1101),
            short(0x110B),
            short(0x110E),
            short(0x111E),
            short(0x1133),
            UUID.fromString("4de17a00-52cb-11e6-bdf4-0800200c9a66"),
            InboundWaitPolicy.INBOUND_ONLY_SIGNATURE,
        )

    /** 未知车机，不含已知厂商服务。 */
    private val headUnitWithoutSignature = listOf(short(0x110B), short(0x110E), short(0x111E), short(0x1133))

    /** 验证奇瑞服务组合首次快失败后只提示一次，无返回值。 */
    @Test
    fun arrizoSignatureWaitsAfterFirstFastReadFailure() {
        assertFalse(policy.skipOutbound(ADDRESS))
        assertTrue(policy.failed(ADDRESS, arrizo, "READ_FAILED", 43))
        assertTrue(policy.isWaiting(ADDRESS))
        assertTrue(policy.skipOutbound(ADDRESS))
        // 已在等待：再次失败不重复提示
        assertFalse(policy.failed(ADDRESS, arrizo, "READ_FAILED", 50))
    }

    /** 回放已配对设备的连续拨号周期，验证配对历史不能绕过回连窗口，无返回值。 */
    @Test
    fun completedPairingStillWaitsAfterFastFailure() {
        var completed = false
        val pairings = Iap2Pairings({ completed }) { _, done -> completed = done }
        pairings.attempt(ADDRESS, BluetoothDevice.BOND_BONDED).complete()
        assertTrue(pairings.canRespond(ADDRESS, BluetoothDevice.BOND_BONDED))

        val mbux = headUnitWithoutSignature + InboundWaitPolicy.INBOUND_ONLY_SIGNATURE
        assertFalse(policy.skipOutbound(ADDRESS))
        assertTrue(policy.failed(ADDRESS, mbux, "READ_FAILED", MBUX_FAILURE_MS))
        val startedAt = now
        while (now - startedAt < InboundWaitPolicy.PROBE_INTERVAL_MILLIS) {
            assertTrue(policy.skipOutbound(ADDRESS))
            now += RETRY_TICK_MS
        }
        assertFalse(policy.skipOutbound(ADDRESS))
        assertTrue(policy.skipOutbound(ADDRESS))
        assertTrue(pairings.canRespond(ADDRESS, BluetoothDevice.BOND_BONDED))
    }

    /** 验证生产拨号路径先无条件检查退避，之后才为已配对目标设置单次超时，无返回值。 */
    @Test
    fun pairingOnlyBoundsTheDialAfterTheCallbackGate() {
        val client = SourceTree.scan("bt/Iap2BluetoothClient.kt").code
        val gate = client.indexOf("if (inboundWait.skipOutbound(device.address)) continue")
        val timeoutChoice = client.indexOf("val boundedDial = Iap2Pairings.current(context).canRespond(")
        val dial = client.indexOf("tryConnect(device, name, myGeneration, diagnosticEpoch, boundedDial,")
        assertTrue(gate >= 0 && gate < timeoutChoice && timeoutChoice < dial)
        assertTrue(client.indexOf("if (boundedDial)", dial) > dial)
    }

    /** 验证超时不按快速拒绝处理，无返回值。 */
    @Test
    fun dialTimeoutDoesNotSwitchToWaiting() {
        repeat(5) { assertFalse(policy.failed(ADDRESS, arrizo, "TIMED_OUT", 11_000)) }
        assertFalse(policy.isWaiting(ADDRESS))
        assertFalse(policy.skipOutbound(ADDRESS))
    }

    /** 验证未知服务组合的失败阈值，无返回值。 */
    @Test
    fun otherHeadUnitsNeedThreeConsecutiveFastFailures() {
        assertFalse(policy.failed(ADDRESS, headUnitWithoutSignature, "READ_FAILED", 60))
        assertFalse(policy.failed(ADDRESS, headUnitWithoutSignature, "READ_FAILED", 70))
        assertFalse(policy.skipOutbound(ADDRESS))
        assertTrue(policy.failed(ADDRESS, headUnitWithoutSignature, "READ_FAILED", 80))
        assertTrue(policy.skipOutbound(ADDRESS))
    }

    /** 验证非连续快速失败不会误触发，无返回值。 */
    @Test
    fun slowOrOtherFailuresResetTheCount() {
        policy.failed(ADDRESS, headUnitWithoutSignature, "READ_FAILED", 60)
        policy.failed(ADDRESS, headUnitWithoutSignature, "READ_FAILED", 60)
        assertFalse(policy.failed(ADDRESS, headUnitWithoutSignature, "READ_FAILED", 5_000))
        assertFalse(policy.failed(ADDRESS, headUnitWithoutSignature, "READ_FAILED", 60))
        assertFalse(policy.failed(ADDRESS, headUnitWithoutSignature, "CONNECTION_REFUSED", 60))
        assertFalse(policy.failed(ADDRESS, headUnitWithoutSignature, "READ_FAILED", 60))
        assertFalse(policy.isWaiting(ADDRESS))
    }

    /** 声明了 …caff 的车机（奥迪等）失败只是暂时现象，永不放弃主动连入。 */
    @Test
    fun receiversAdvertisingIap2NeverSwitchToWaiting() {
        val audi = arrizo + Iap2BluetoothClient.ACCESSORY_IAP2_UUID
        repeat(5) { assertFalse(policy.failed(ADDRESS, audi, "READ_FAILED", 40)) }
        assertFalse(policy.skipOutbound(ADDRESS))
    }

    /** 验证等待窗口边界只放行一次探测，无返回值。 */
    @Test
    fun waitingStillProbesOncePerInterval() {
        policy.failed(ADDRESS, arrizo, "READ_FAILED", 43)
        now += InboundWaitPolicy.PROBE_INTERVAL_MILLIS - 1
        assertTrue(policy.skipOutbound(ADDRESS))
        now += 1
        assertFalse(policy.skipOutbound(ADDRESS))
        assertTrue(policy.skipOutbound(ADDRESS))
    }

    /** 验证出站成功或新一轮清除等待，无返回值。 */
    @Test
    fun successOrNewRoundClearsWaiting() {
        policy.failed(ADDRESS, arrizo, "READ_FAILED", 43)
        policy.connected(ADDRESS)
        assertFalse(policy.skipOutbound(ADDRESS))

        policy.failed(ADDRESS, arrizo, "READ_FAILED", 43)
        policy.reset()
        assertFalse(policy.isWaiting(ADDRESS))
    }

    /** 验证不同地址互不退避，无返回值。 */
    @Test
    fun waitingIsPerDevice() {
        policy.failed(ADDRESS, arrizo, "READ_FAILED", 43)
        assertFalse(policy.skipOutbound("11:22:33:44:55:66"))
    }

    /** 验证 Android 读失败映射及时间边界，无返回值。 */
    @Test
    fun androidReadFailureFeedsThePolicyReason() {
        val reason = BluetoothFailure.reason(IOException("read failed, socket might closed or timeout, read ret: -1"))
        assertEquals("READ_FAILED", reason)
        assertTrue(InboundWaitPolicy.isFastReadFailure(reason, 127))
        assertFalse(InboundWaitPolicy.isFastReadFailure(reason, InboundWaitPolicy.FAST_FAILURE_MILLIS))
        assertFalse(InboundWaitPolicy.isFastReadFailure(null, 10))
    }

    /** 验证连通后秒断仍触发独立的回连窗口，无返回值。 */
    @Test
    fun twoPostConnectFastDropsPauseOutboundForCallbackWindow() {
        assertFalse(policy.postConnectDroppedBeforeEndpoint(ADDRESS, 90))
        assertFalse(policy.skipOutbound(ADDRESS))
        assertTrue(policy.postConnectDroppedBeforeEndpoint(ADDRESS, 95))
        assertTrue(policy.isWaiting(ADDRESS))
        assertTrue(policy.skipOutbound(ADDRESS))

        // 12s 回连窗口内保持静默，不打第 3 次出站去踩 180s 自动重连熔断
        now += 12_000L
        assertTrue(policy.skipOutbound(ADDRESS))

        // 30s 静默窗口结束后若对端仍未回连，放行下一次出站探测
        now += InboundWaitPolicy.POST_CONNECT_WAIT_MILLIS - 12_000L
        assertFalse(policy.skipOutbound(ADDRESS))
        assertFalse(policy.isWaiting(ADDRESS))
    }

    /** 验证长握手超时不会当作秒断，无返回值。 */
    @Test
    fun longNegotiationTimeoutsDoNotTriggerPostConnectCallbackPause() {
        // 保时捷 bug #66 形态：60s/90s 协商超时不属于「秒断拒绝出站」，重置秒断计数并维持原有 3 轮熔断
        assertFalse(policy.postConnectDroppedBeforeEndpoint(ADDRESS, 90))
        assertFalse(policy.postConnectDroppedBeforeEndpoint(ADDRESS, 60_000L))
        assertFalse(policy.postConnectDroppedBeforeEndpoint(ADDRESS, 90))
        assertFalse(policy.skipOutbound(ADDRESS))
    }

    /** 验证仅统计本轮仍持有的通道，无返回值。 */
    @Test
    fun onlyOwnedCurrentGenerationCountsAsPostConnectDrop() {
        assertTrue(countsAsPostConnectDrop(ownedChannel = true, running = true, sameGeneration = true))
        assertFalse(countsAsPostConnectDrop(ownedChannel = false, running = true, sameGeneration = true))
        assertFalse(countsAsPostConnectDrop(ownedChannel = true, running = false, sameGeneration = true))
        assertFalse(countsAsPostConnectDrop(ownedChannel = true, running = true, sameGeneration = false))
    }

    private companion object {
        /** 测试设备的合成地址。 */
        const val ADDRESS = "AA:BB:CC:DD:EE:FF"

        /** MBUX 首次拒绝已配对手机主动连入的耗时（毫秒）。 */
        const val MBUX_FAILURE_MS = 103L

        /** 出站循环的模拟重试间隔（毫秒）。 */
        const val RETRY_TICK_MS = 3_000L
    }
}
