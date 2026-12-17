/** 校验手动查看的声明保留完整中英文风险说明，且不引用已删除的接受控件。 */
package com.mcarplay.app.legal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 只读正文与上游风险、权限及许可边界的回归，无构造参数。 */
class DisclaimerContentTest {
    /** 核对中文正文仍包含必需的风险和权限说明，无入参和返回值。 */
    @Test
    fun contentCoversMandatoryTopics() {
        val text = DisclaimerContent.sections.joinToString("\n") { it.title + "\n" + it.body }
        assertTrue(text.contains("本轮 CarWith 桥接测试组合"))
        assertTrue(text.contains("小米 17 Pro Max"))
        assertTrue(text.contains("真实车机仍待验收"))
        assertTrue(text.contains("驾驶安全"))
        assertTrue(text.contains("Shizuku"))
        assertTrue(text.contains("非官方"))
        assertTrue(text.contains("商标"))
    }

    /** 核对英文与中文节数相同且保留关键条款，无入参和返回值。 */
    @Test
    fun englishContentMirrorsChineseSections() {
        assertEquals(DisclaimerContent.sections.size, DisclaimerContent.sectionsEn.size)
        val text = DisclaimerContent.sectionsEn.joinToString("\n") { it.title + "\n" + it.body }
        assertTrue(text.contains("Xiaomi 17 Pro Max"))
        assertTrue(text.contains("Driving safety"))
        assertTrue(text.contains("Shizuku"))
        assertTrue(text.contains("unofficial"))
        assertTrue(text.contains("trademarks"))
        assertFalse(text.contains("**"))
    }

    /** 正文直接显示在 TextView 中，不允许遗留 Markdown 标记，无入参和返回值。 */
    @Test
    fun contentHasNoMarkdownMarkers() {
        val text = DisclaimerContent.sections.joinToString("") { it.body }
        assertFalse(text.contains("**"))
        assertFalse(text.contains("##"))
        assertFalse(text.contains("`"))
    }

    /** 两种语言均不再指示用户点击已删除的接受或放弃按钮，无入参和返回值。 */
    @Test
    fun contentDoesNotReferToRemovedAcceptanceControls() {
        assertFalse(DisclaimerContent.sections.any { it.body.contains("放弃使用") })
        assertFalse(DisclaimerContent.sectionsEn.any { it.body.contains("tap Don't use") })
    }
}
