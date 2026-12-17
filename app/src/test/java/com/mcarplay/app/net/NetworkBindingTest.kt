/** 回放专属网络绑定、丢失、同请求恢复与旧回调淘汰。 */
package com.mcarplay.app.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkBindingTest {
    /** 同请求恢复后不可复用旧发现，且不重复申请网络。无入参，返回测试断言结果。 */
    @Test
    fun recoveredPrivateRequestRequiresFreshDiscoveryEvenWithTheSameNetworkId() {
        val environment = Environment()
        val owner = Any()
        val network = environment.liveNetwork(111)
        val binding = environment.binding
        binding.replaceRequest(owner, localSsid = "projection")
        assertTrue(binding.bind(owner, network))
        val lease = binding.discoveryLease()
        assertFalse(lease.interrupted())
        assertTrue(binding.bind(owner, network.copy()))
        assertFalse(lease.interrupted())
        assertTrue(binding.lost(owner, network))
        assertTrue(lease.interrupted())
        val restored =
            lease.recover(
                ssid = "projection",
                cancelled = { false },
                sleep = { binding.bind(owner, network.copy()) },
                confirm = { error("同一请求自行恢复时不应询问") },
                retry = { error("不应重复申请") },
            )
        assertTrue(lease.interrupted())
        assertFalse(requireNotNull(restored).interrupted())
        assertFalse(lease.retireIfLost())
        assertEquals(network, binding.current())
        val other = Any()
        binding.replaceRequest(other, localSsid = "projection")
        binding.bind(other, network)
        assertTrue(restored.interrupted())
        assertNull(restored.renewed())
        assertFalse(restored.retireIfLost())
        assertTrue(binding.isCurrent(other))
    }

    /** 拒绝非专属、换车、已取消和已换请求的重试。无入参，无返回值。 */
    @Test
    fun recoveryNeverReplacesAnUnrelatedRequest() {
        val environment = Environment()
        val owner = Any()
        val network = environment.liveNetwork(111)
        val binding = environment.binding
        binding.replaceRequest(owner)
        binding.bind(owner, network)
        val system = binding.discoveryLease()
        binding.lost(owner, network)
        val reject: () -> Nothing = { error("不应触发重试") }
        assertNull(system.recover("car", { false }, { true }, { reject() }, reject))
        assertFalse(system.retireIfLost())
        binding.replaceRequest(owner, localSsid = "car")
        binding.bind(owner, network)
        val lease = binding.discoveryLease()
        binding.lost(owner, network)
        assertNull(lease.recover("other", { false }, { true }, { reject() }, reject))
        assertNull(lease.recover("car", { true }, { true }, { reject() }, reject))
        assertNull(lease.recover("car", { false }, { false }, { reject() }, reject))
        val replacement = Any()
        assertNull(
            lease.recover("car", { false }, { true }, {
                binding.replaceRequest(replacement, localSsid = "car")
                binding.bind(replacement, network)
            }, reject),
        )
        assertTrue(binding.isCurrent(replacement))
        assertEquals(network, binding.current())
    }

    /** 拒绝重试或轮次取消后，迟到的原回调不能重新绑定进程。无入参，无返回值。 */
    @Test
    fun retiringALostRequestRejectsLateAvailabilityWithoutReleasingItsSuccessor() {
        for (cancelled in listOf(false, true)) {
            val environment = Environment()
            val owner = Any()
            val network = environment.liveNetwork(111)
            val binding = environment.binding
            binding.replaceRequest(owner, localSsid = "projection")
            binding.bind(owner, network)
            val lease = binding.discoveryLease()
            binding.lost(owner, network)
            assertNull(lease.recover("projection", { cancelled }, { true }, { false }, { error("不能重试") }))
            assertTrue(lease.retireIfLost())
            assertFalse(binding.bind(owner, network))
            assertNull(binding.current())
            val successor = Any()
            binding.replaceRequest(successor, localSsid = "projection")
            assertFalse(lease.retireIfLost())
            assertTrue(binding.bind(successor, network))
            assertEquals(listOf(owner), environment.unregistered)
        }
    }

    @Test
    fun lossWithRecreatedNetworkValueClearsProcessBinding() {
        val environment = Environment()
        val owner = Any()
        val available = environment.liveNetwork(111)
        val lost = TestNetwork(111)
        assertNotSame(available, lost)
        environment.binding.replaceRequest(owner)
        assertTrue(environment.binding.bind(owner, available))

        assertTrue(environment.binding.lost(owner, lost))
        assertNull(environment.binding.current())
        assertEquals(listOf(available, null), environment.bindings)
    }

    @Test
    fun deadNetworkIsNotReusedEvenWhenLossCallbackWasMissed() {
        val environment = Environment()
        val owner = Any()
        val network = environment.liveNetwork(111)
        environment.binding.replaceRequest(owner)
        assertTrue(environment.binding.bind(owner, network))
        environment.liveIds.clear()

        assertNull(environment.binding.current())
        assertNull(environment.binding.current())
        assertEquals(listOf(network, null), environment.bindings)
    }

    @Test
    fun retiredRequestCannotBindOrClearReplacementNetwork() {
        val environment = Environment()
        val oldOwner = Any()
        val newOwner = Any()
        val oldNetwork = environment.liveNetwork(111)
        val newNetwork = environment.liveNetwork(112)
        environment.binding.replaceRequest(oldOwner)
        assertTrue(environment.binding.bind(oldOwner, oldNetwork))
        assertSame(oldOwner, environment.binding.replaceRequest(newOwner))
        assertTrue(environment.binding.bind(newOwner, newNetwork))

        assertFalse(environment.binding.bind(oldOwner, oldNetwork))
        assertFalse(environment.binding.lost(oldOwner, TestNetwork(112)))
        assertSame(newNetwork, environment.binding.current())
        assertEquals(listOf(oldNetwork, null, newNetwork), environment.bindings)
    }

    @Test
    fun failedProcessBindingIsNotReportedAsConnected() {
        val environment = Environment()
        val owner = Any()
        val network = environment.liveNetwork(111)
        environment.binding.replaceRequest(owner)
        environment.allowBinding = false

        assertFalse(environment.binding.bind(owner, network))
        assertNull(environment.binding.current())
        assertTrue(environment.bindings.isEmpty())
    }

    @Test
    fun lossOfAnotherNetworkDoesNotClearCurrentBinding() {
        val environment = Environment()
        val owner = Any()
        val network = environment.liveNetwork(112)
        environment.binding.replaceRequest(owner)
        assertTrue(environment.binding.bind(owner, network))

        assertFalse(environment.binding.lost(owner, TestNetwork(111)))
        assertSame(network, environment.binding.current())
    }

    @Test
    fun releaseRejectsCallbacksThatArriveAfterUnregistration() {
        val environment = Environment()
        val owner = Any()
        val network = environment.liveNetwork(111)
        environment.binding.replaceRequest(owner)
        assertTrue(environment.binding.bind(owner, network))

        assertSame(owner, environment.binding.replaceRequest(null))
        assertFalse(environment.binding.isCurrent(owner))
        assertFalse(environment.binding.bind(owner, network))
        assertNull(environment.binding.current())
        assertEquals(listOf(network, null), environment.bindings)
    }

    @Test
    fun lossAfterProactiveInvalidationIsStillReportedOnce() {
        val environment = Environment()
        val owner = Any()
        val network = environment.liveNetwork(111)
        environment.binding.replaceRequest(owner)
        assertTrue(environment.binding.bind(owner, network))
        environment.liveIds.clear()
        assertNull(environment.binding.current())

        assertTrue("Async onLost after current() must still notify", environment.binding.lost(owner, TestNetwork(111)))
        assertFalse("Notification is one-shot", environment.binding.lost(owner, TestNetwork(111)))
        assertEquals(listOf(network, null), environment.bindings)
    }

    @Test
    fun invalidatedNetworkOfRetiredRequestIsNotReported() {
        val environment = Environment()
        val owner = Any()
        val network = environment.liveNetwork(111)
        environment.binding.replaceRequest(owner)
        assertTrue(environment.binding.bind(owner, network))
        environment.liveIds.clear()
        assertNull(environment.binding.current())
        val next = Any()
        environment.binding.replaceRequest(next)

        assertFalse(environment.binding.lost(owner, network))
        assertFalse(environment.binding.lost(next, network))
    }

    private data class TestNetwork(
        val id: Int,
    )

    private class Environment {
        val liveIds = mutableSetOf<Int>()
        val bindings = mutableListOf<TestNetwork?>()
        val unregistered = mutableListOf<Any>()
        var allowBinding = true
        val binding =
            NetworkBinding<TestNetwork, Any>(
                bindProcess = { network ->
                    if (network != null && !allowBinding) {
                        false
                    } else {
                        bindings += network
                        true
                    }
                },
                isUsable = { it.id in liveIds },
                unregister = { unregistered += it },
            )

        fun liveNetwork(id: Int): TestNetwork = TestNetwork(id).also { liveIds += id }
    }
}
