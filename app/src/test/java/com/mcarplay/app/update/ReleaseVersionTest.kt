/** 验证 GitHub 发行版本与本地 Android 版本的比较规则。 */
package com.mcarplay.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 无参创建的发行版本测试。 */
class ReleaseVersionTest {
    /** 验证标签还原及 Android 版本编码；无入参和返回值。 */
    @Test
    fun tagsRoundTripAndMatchGradleVersionCode() {
        val version = requireNotNull(ReleaseVersion.parse("v0.1.1-test.2"))
        assertEquals("0.1.1", version.base)
        assertEquals("v0.1.1-test.2", version.tag)
        assertEquals(1_010_000L, version.versionCode)
        assertEquals(version, ReleaseVersion.parse("0.1.1-test.2"))
    }

    /** 验证同一基础版本中预发布按数字排序且早于正式版；无入参和返回值。 */
    @Test
    fun semanticOrderUsesNumericPreviewAndStableLast() {
        val tags = listOf("v0.1.1-test.2", "v0.1.1-test.10", "v0.1.1", "v0.1.2-test.1", "v0.2.0", "v1.0.0")
        val versions = tags.map { requireNotNull(ReleaseVersion.parse(it)) }
        assertEquals(versions, versions.reversed().sorted())
        assertTrue(versions.zipWithNext().all { (left, right) -> left < right })
    }

    /** 验证非法或无法编码的版本不参与更新；无入参和返回值。 */
    @Test
    fun malformedAndUnrepresentableVersionsAreRejected() {
        listOf(
            "",
            "v1.2",
            "v01.2.3",
            "v1.02.3",
            "v1.2.03",
            "v1.2.3-test.01",
            "v1.2.3-beta.1",
            "v1.2.3.4",
            "v1.2.3+abc",
            "v1.2.3 ",
            "v-1.2.3",
            "v1.100.0",
            "v1.0.100",
            "v2147483648.0.0",
            "v1.2.3-test.2147483648",
            "v100.0.0",
        ).forEach { assertNull(it, ReleaseVersion.parse(it)) }
    }

    /** 验证已知标签时可判定预发布升级和转正式版；无入参和返回值。 */
    @Test
    fun knownTagsAllowSameBasePreviewUpgradeAndStablePromotion() {
        val base = requireNotNull(ReleaseVersion.parse("0.1.1"))
        assertEquals(UpdateRelation.Newer, compareRelease(base.copy(test = 3), base, "v0.1.1-test.2"))
        assertEquals(UpdateRelation.Newer, compareRelease(base, base, "v0.1.1-test.2"))
        assertEquals(UpdateRelation.Same, compareRelease(base, base, "v0.1.1"))
        assertEquals(UpdateRelation.Older, compareRelease(base.copy(test = 3), base, "v0.1.1"))
    }

    /** 验证未知发行标签时不猜测同版本预发布顺序；无入参和返回值。 */
    @Test
    fun unknownLocalTagNeverGuessesPreviewOrder() {
        val base = requireNotNull(ReleaseVersion.parse("0.1.1"))
        listOf("", "invalid", "v0.1.0-test.1").forEach { tag ->
            assertEquals(UpdateRelation.UnknownSameBase, compareRelease(base.copy(test = 3), base, tag))
        }
        assertEquals(UpdateRelation.Newer, compareRelease(base.copy(patch = 2, test = 1), base, ""))
        assertEquals(UpdateRelation.Older, compareRelease(base.copy(patch = 0), base, ""))
    }
}
