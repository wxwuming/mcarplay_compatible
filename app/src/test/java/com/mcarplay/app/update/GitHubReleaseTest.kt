/** 验证仓库来源、更新频道选择及发行资产解析。 */
package com.mcarplay.app.update

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 无参创建的 GitHub Releases 离线回归测试。 */
class GitHubReleaseTest {
    /** 两个查询频道和浏览器入口必须属于指定仓库；无入参和返回值。 */
    @Test
    fun pinsEveryChannelAndBrowserToTheConfiguredFork() {
        val api = "https://api.github.com/repos/$EXPECTED_REPOSITORY/releases"
        assertEquals(EXPECTED_REPOSITORY, UpdateSource.REPOSITORY)
        assertEquals("https://github.com/$EXPECTED_REPOSITORY/releases", UpdateSource.RELEASES_URL)
        assertEquals("$api/latest", UpdateSource.STABLE_API_URL)
        assertEquals("$api?per_page=20", UpdateSource.API_URL)
    }

    /** 新仓库尚未发布时应返回空结果，不访问备用源；无入参和返回值。 */
    @Test
    fun emptyRepositoryDoesNotFallBackToUpstream() {
        val transport = MemoryTransport(mapOf(UpdateSource.API_URL to "[]".toByteArray()))
        assertNull(UpdateSource.fetch(transport, true, UpdateJob()))
        assertEquals(listOf(UpdateSource.API_URL), transport.opened)
    }

    /** 验证忽略响应顺序，按频道选取最高版本；无入参和返回值。 */
    @Test
    fun choosesHighestVersionRegardlessOfResponseOrder() {
        val json = JSONArray().put(releaseJson("v0.1.2-test.10")).put(releaseJson("v0.1.1")).put(releaseJson("v0.1.2-test.2"))
        assertEquals("v0.1.2-test.10", UpdateSource.latest(json.toString(), true)?.version?.tag)
        assertEquals("v0.1.1", UpdateSource.latest(json.toString(), false)?.version?.tag)
    }

    /** 验证同一基础版本优先正式版；无入参和返回值。 */
    @Test
    fun stablePromotionWinsOverPreviewWithSameBase() {
        val json = JSONArray().put(releaseJson("v0.1.2-test.10")).put(releaseJson("v0.1.2"))
        assertEquals("v0.1.2", UpdateSource.latest(json.toString(), true)?.version?.tag)
    }

    /** 验证过滤草稿和非规范标签；无入参和返回值。 */
    @Test
    fun ignoresDraftsAndNonCanonicalTags() {
        val json = JSONArray().put(releaseJson().put("draft", true)).put(releaseJson().put("tag_name", "0.1.2-test.1"))
        assertNull(UpdateSource.latest(json.toString(), true))
    }

    /** 验证错误的 API 标记不能把测试版提升为正式版；无入参和返回值。 */
    @Test
    fun testTagIsPreviewEvenWhenApiFlagIsWrong() {
        val json = JSONArray().put(releaseJson().put("prerelease", false)).toString()
        assertNull(UpdateSource.latest(json, false))
        assertTrue(requireNotNull(UpdateSource.latest(json, true)).preview)
    }

    /** 验证没有唯一 APK 的发行项不可安装；无入参和返回值。 */
    @Test
    fun rejectsMissingOrAmbiguousApks() {
        val json = releaseJson()
        val assets = json.getJSONArray("assets")
        assets.put(assetJson("v0.1.2-test.1", "mcarplay-0.1.2-test.1.apk"))
        assertNull(UpdateSource.latest(JSONArray().put(json).toString(), true))
        json.put("assets", JSONArray())
        assertNull(UpdateSource.latest(JSONArray().put(json).toString(), true))
    }

    /** 验证拒绝原仓库、错误上传状态及非法文件信息；无入参和返回值。 */
    @Test
    fun rejectsWrongRepositoryUnfinishedAssetsAndOversizeApks() {
        listOf(
            "browser_download_url" to testRelease().apk.url.replace(EXPECTED_REPOSITORY, PREVIOUS_REPOSITORY),
            "browser_download_url" to "https://github.com/attacker/mcarplay/releases/download/v0.1.2-test.1/mcarplay-0.1.2.apk",
            "state" to "new",
            "size" to UpdateSource.MAX_APK_BYTES + 1,
            "size" to 0,
            "name" to "../mcarplay-0.1.2.apk",
        ).forEach { (field, value) ->
            val json = releaseJson()
            json.getJSONArray("assets").getJSONObject(0).put(field, value)
            assertNull("$field=$value", UpdateSource.latest(JSONArray().put(json).toString(), true))
        }
    }

    /** 验证没有资产摘要时必须具备校验文件；无入参和返回值。 */
    @Test
    fun requiresDigestOrChecksumAsset() {
        val json = releaseJson()
        json.getJSONArray("assets").getJSONObject(0).remove("digest")
        assertNull(UpdateSource.latest(JSONArray().put(json).toString(), true))
        json.getJSONArray("assets").put(assetJson("v0.1.2-test.1", "SHA256SUMS.txt"))
        assertEquals("SHA256SUMS.txt", UpdateSource.latest(JSONArray().put(json).toString(), true)?.checksums?.name)
    }

    /** 验证校验文件与 APK 受同一仓库限制；无入参和返回值。 */
    @Test
    fun rejectsUpstreamChecksumForForkApk() {
        val release = releaseJson()
        val assets = release.getJSONArray("assets")
        assets.getJSONObject(0).remove("digest")
        val checksum = assetJson(release.getString("tag_name"), "SHA256SUMS.txt")
        val url = checksum.getString("browser_download_url").replace(EXPECTED_REPOSITORY, PREVIOUS_REPOSITORY)
        assets.put(checksum.put("browser_download_url", url))
        assertNull(UpdateSource.latest(JSONArray().put(release).toString(), true))
    }

    /** 验证忽略响应中的外部链接并限制说明长度；无入参和返回值。 */
    @Test
    fun derivesReleasePageAndBoundsNotesInsteadOfUsingUntrustedHtmlUrl() {
        val json = releaseJson().put("html_url", "https://attacker.invalid").put("body", "x".repeat(30_000))
        val release = requireNotNull(UpdateSource.latest(JSONArray().put(json).toString(), true))
        assertEquals("https://github.com/$EXPECTED_REPOSITORY/releases/tag/v0.1.2-test.1", release.pageUrl)
        assertEquals(24_000, release.notes.length)
    }

    /** 验证仅查正式版时使用 latest 端点；无入参和返回值。 */
    @Test
    fun stableFetchUsesLatestEndpointRatherThanLimitedPreviewList() {
        val transport = MemoryTransport(mapOf(UpdateSource.STABLE_API_URL to releaseJson("v0.1.1").toString().toByteArray()))
        assertEquals("v0.1.1", UpdateSource.fetch(transport, false, UpdateJob())?.version?.tag)
        assertEquals(listOf(UpdateSource.STABLE_API_URL), transport.opened)
        assertEquals(1, transport.closed)
    }

    /** 验证包含预发布时查询列表；无入参和返回值。 */
    @Test
    fun previewFetchUsesListEndpoint() {
        val transport = MemoryTransport(mapOf(UpdateSource.API_URL to JSONArray().put(releaseJson()).toString().toByteArray()))
        assertEquals("v0.1.2-test.1", UpdateSource.fetch(transport, true, UpdateJob())?.version?.tag)
        assertEquals(listOf(UpdateSource.API_URL), transport.opened)
    }

    /** 验证仅正式版缺失时允许 404，其他错误不得隐藏；无入参和返回值。 */
    @Test
    fun noStableReleaseIsNormalButOtherHttpErrorsPropagate() {
        val missing = UpdateTransport { _, _ -> throw UpdateException("HTTP_404", "Not found") }
        assertNull(UpdateSource.fetch(missing, false, UpdateJob()))
        expectUpdateError("HTTP_404") { UpdateSource.fetch(missing, true, UpdateJob()) }
        val limited = UpdateTransport { _, _ -> throw UpdateException("RATE_LIMIT", "Rate limited") }
        expectUpdateError("RATE_LIMIT") { UpdateSource.fetch(limited, false, UpdateJob()) }
    }

    /** 验证兼容常用校验文件格式；无入参和返回值。 */
    @Test
    fun checksumAcceptsTextBinaryAndRelativeFormats() {
        val hash = "A".repeat(64)
        listOf("$hash  mcarplay.apk", "$hash *mcarplay.apk", "$hash  ./mcarplay.apk\r\n").forEach {
            assertEquals(hash.lowercase(), UpdateSource.checksumFor(it, "mcarplay.apk"))
        }
    }

    /** 验证拒绝缺失、重复或带路径的校验值；无入参和返回值。 */
    @Test
    fun checksumRejectsMissingDuplicateAndPathEntries() {
        val hash = "a".repeat(64)
        listOf("", "$hash  another.apk", "$hash  ../mcarplay.apk", "$hash  mcarplay.apk\n$hash  mcarplay.apk").forEach {
            expectUpdateError("MISSING_CHECKSUM") { UpdateSource.checksumFor(it, "mcarplay.apk") }
        }
    }
}
