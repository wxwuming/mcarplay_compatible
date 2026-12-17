/** 验证主屏调试摘要的字段白名单、异常形状、有界输出和脱敏导出稳定性。 */
package com.mcarplay.app.airplay

import com.mcarplay.app.diagnostics.DiagnosticRedactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 不依赖设备或外部报告的主屏命令诊断回归。 */
class ScreenCommandDiagnosticsTest {
    /** 无入参；验证借用、音频接管和归还是不同的完整输入摘要，无返回值。 */
    @Test
    fun eachResourceTransferRetainsTheNumericFieldsNeededToExplainArbitration() {
        val borrow = ScreenCommandDiagnostics.describe(command(ScreenBorrowReplay.request()))
        assertTrue(borrow, borrow.contains("resourceID=1, transferType=3, transferPriority=500, unborrowConstraint=1000"))
        assertTrue(borrow, borrow.contains("borrowID=str(12)"))
        assertFalse(borrow, borrow.contains("synthetic-id"))

        val audio = describeResources(mapOf("resourceID" to ModeArbiter.MAIN_AUDIO, "transferType" to ModeArbiter.TRANSFER_TAKE))
        assertTrue(audio, audio.contains("resourceID=2, transferType=1"))
        assertFalse(audio, audio.contains("resourceID=1"))

        val returned = describeResources(mapOf("resourceID" to ModeArbiter.SCREEN, "transferType" to ModeArbiter.TRANSFER_UNBORROW))
        assertTrue(returned, returned.contains("resourceID=1, transferType=4"))
    }

    /** 无入参；验证任何形态的借用标识、未知键和值均不泄露，无返回值。 */
    @Test
    fun identifiersAndUnknownFieldsAreOpaqueEvenWhenNumericOrNested() {
        val privateValue = "private-marker"
        val variants =
            listOf(
                privateValue,
                987654321L,
                mapOf(privateValue to privateValue),
                listOf(privateValue),
                privateValue.toByteArray(),
            )
        variants.forEach { identifier ->
            val line =
                describeResources(
                    mapOf(
                        "resourceID" to ModeArbiter.SCREEN,
                        "borrowID" to identifier,
                        privateValue to privateValue,
                        "transferType" to mapOf(privateValue to privateValue),
                        "takeConstraint" to listOf(privateValue),
                    ),
                )
            assertFalse(line, line.contains(privateValue))
            assertFalse(line, line.contains("987654321"))
            assertTrue(line, line.contains("extraFields=1"))
            assertTrue(line, line.contains("transferType=dict(1)"))
            assertTrue(line, line.contains("takeConstraint=list(1)"))
            assertEquals(line, DiagnosticRedactor().redact(line))
        }
    }

    /** 无入参；验证缺失、空值和错型不被混成合法资源请求，无返回值。 */
    @Test
    fun absentNullWrongContainersAndFractionalNumbersStayDistinguishable() {
        assertTrue(ScreenCommandDiagnostics.describe(mapOf("type" to "requestUI")).contains("params=absent"))
        assertTrue(ScreenCommandDiagnostics.describe(command(null)).contains("params=null"))
        assertTrue(ScreenCommandDiagnostics.describe(command("private")).contains("params=str(7)"))
        val wrong = ScreenCommandDiagnostics.describe(command(mapOf("resources" to mapOf("private" to "private"))))
        assertTrue(wrong, wrong.contains("resources=dict(1)"))
        assertFalse(wrong, wrong.contains("private"))

        val fractional =
            describeResources(
                mapOf("resourceID" to ScreenBorrowReplay.INVALID_SCREEN_ID, "transferType" to "4", "transferPriority" to null),
            )
        assertTrue(fractional, fractional.contains("resourceID=1.5"))
        assertTrue(fractional, fractional.contains("transferType=str(1)"))
        assertTrue(fractional, fractional.contains("transferPriority=null"))
    }

    /** 无入参；验证两处可能的字段位置可辨，文本及额外字段只留形状，无返回值。 */
    @Test
    fun requestUiAndUnexpectedRootFieldsNeverPrintUrlsReasonsOrKeys() {
        val line =
            ScreenCommandDiagnostics.describe(
                mapOf(
                    "type" to "requestUI",
                    "params" to mapOf("url" to "phone", "reasonStr" to "private-reason", "private-key" to "private-value"),
                    "resources" to listOf(mapOf("resourceID" to ModeArbiter.SCREEN, "transferType" to ModeArbiter.TRANSFER_UNBORROW)),
                    "private-root" to "private-value",
                ),
            )
        assertTrue(line, line.contains("url=str(5)"))
        assertTrue(line, line.contains("reasonStr=str(14)"))
        assertTrue(line, line.contains("root={resources=list(total=1"))
        assertTrue(line, line.contains("resourceID=1, transferType=4"))
        assertFalse(line, line.contains("private"))
        assertFalse(line, line.contains("phone"))
    }

    /** 无入参；验证列表截断、嵌套和未知对象不引发内容递归或不可信 toString，无返回值。 */
    @Test
    fun largeListsAreTruncatedAndUnsupportedObjectsAreNotStringified() {
        val line =
            ScreenCommandDiagnostics.describe(
                command(
                    mapOf(
                        "resources" to List(20) { mapOf("resourceID" to it, "borrowID" to "private") },
                        "appStates" to listOf(mapOf("appStateID" to 2L, "state" to true)),
                        "url" to
                            object {
                                /** 无入参；若诊断意外展开未知对象则显式失败，无正常返回值。 */
                                override fun toString(): String = error("must-not-stringify")
                            },
                    ),
                ),
            )
        assertTrue(line, line.contains("total=20, omitted=12"))
        assertTrue(line, line.contains("resourceID=7"))
        assertFalse(line, line.contains("resourceID=8"))
        assertTrue(line, line.contains("appStateID=2, state=true"))
        assertTrue(line, line.contains("url=unsupported"))
        assertFalse(line, line.contains("private"))
    }

    /** 无入参；验证诊断读取不改变仲裁，显示请求不能解除高约束，明确归还才恢复，无返回值。 */
    @Test
    fun stateSnapshotsAreObservationalAndIncludePermanentOwnership() {
        val modes = ModeArbiter()
        modes.onChangeModes(ScreenBorrowReplay.request())
        val before = modes.resourcesPayload()
        val ticket = modes.screenBorrowTicket
        val state = ScreenCommandDiagnostics.state(modes)
        assertTrue(state, state.contains("主屏=车机借用(约束 1000)"))
        assertTrue(state, state.contains("resourceID=1, entity=2, permanentEntity=1"))
        assertTrue(state, state.contains("borrowTicket=true needsRebuild=true"))
        assertTrue(state, state.contains("handoffTicket=true"))
        assertEquals(before, modes.resourcesPayload())
        assertEquals(ticket, modes.screenBorrowTicket)
        assertFalse(modes.onUserRequestedUi().allowed)
        modes.onChangeModes(ScreenBorrowReplay.request(ModeArbiter.TRANSFER_UNBORROW))
        assertTrue(ScreenCommandDiagnostics.state(modes).contains("resourceID=1, entity=1, permanentEntity=1"))
    }

    /** 无入参；验证普通 TAKE 的让屏票据可见且不会误报为高约束借用，无返回值。 */
    @Test
    fun stateSeparatesOrdinaryTakeHandoffFromExclusiveBorrow() {
        val modes = ModeArbiter()
        modes.onChangeModes(ScreenBorrowReplay.request(ModeArbiter.TRANSFER_TAKE))

        val state = ScreenCommandDiagnostics.state(modes)

        assertTrue(state, state.contains("borrowTicket=false"))
        assertTrue(state, state.contains("handoffTicket=true"))
        assertTrue(state, state.contains("needsRebuild=true"))
    }

    /** 将 [params] 包装成测试命令，返回固定类型的输入字典。 */
    private fun command(params: Any?): Map<String, Any?> = mapOf("type" to "changeModes", "params" to params)

    /** 对单条 [resource] 返回生产摘要，不依赖外部日志。 */
    private fun describeResources(resource: Map<String, Any?>): String =
        ScreenCommandDiagnostics.describe(command(mapOf("resources" to listOf(resource))))
}
