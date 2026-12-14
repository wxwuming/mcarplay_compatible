/** 验证更新传输的仓库边界、重定向限制和任务互斥。 */
package com.mcarplay.app.update

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 无参创建的更新传输离线测试。 */
class UpdateHttpTest {
    /** 验证下载地址必须与仓库、标签和文件名精确匹配；无入参和返回值。 */
    @Test
    fun permitsOnlyFixedRepositoryAssetUrl() {
        val release = testRelease()
        UpdateSource.requireDownloadUrl(release.apk.url, release.version.tag, release.apk.name)
        listOf(
            release.apk.url.replace("https:", "http:"),
            release.apk.url.replace("github.com", "github.com.attacker.invalid"),
            release.apk.url.replace("github.com", "user@github.com"),
            release.apk.url.replace("github.com", "github.com:443"),
            release.apk.url + "?download=1",
            release.apk.url + "#fragment",
            release.apk.url.replace(EXPECTED_REPOSITORY, PREVIOUS_REPOSITORY),
            release.apk.url.replace(EXPECTED_REPOSITORY, "other/mcarplay_compatible"),
            release.apk.url.replace("v0.1.2-test.1", "v0.1.1"),
        ).forEach { url ->
            expectUpdateError("UNTRUSTED_URL") { UpdateSource.requireDownloadUrl(url, release.version.tag, release.apk.name) }
        }
    }

    /** 验证仅允许当前仓库请求和可信的 GitHub CDN 跳转；无入参和返回值。 */
    @Test
    fun redirectsAllowGithubAssetCdnButRejectHttpCredentialsAndForeignHosts() {
        val asset = testRelease().apk.url
        listOf(
            UpdateSource.STABLE_API_URL,
            UpdateSource.API_URL,
            asset,
            "https://release-assets.githubusercontent.com/path?signature=example",
        ).forEach { UpdateSource.requireTransportUrl(it) }
        listOf(
            UpdateSource.API_URL.replace(EXPECTED_REPOSITORY, PREVIOUS_REPOSITORY),
            asset.replace(EXPECTED_REPOSITORY, PREVIOUS_REPOSITORY),
            asset.replace(EXPECTED_REPOSITORY, "${EXPECTED_REPOSITORY}_other"),
            "${UpdateSource.RELEASES_URL}/download/../../../../other/project/releases/download/v0.1.2/app.apk",
            "${UpdateSource.RELEASES_URL}/download/%2e%2e/other/app.apk",
            "http://github.com/x",
            "https://github.com:444/x",
            "https://user@github.com/x",
            "file:///tmp/app.apk",
            "https://githubusercontent.com/x",
            "https://github.com.attacker.invalid/x",
            "https://evilgithubusercontent.com/x",
            "https://release-assets.githubusercontent.com.attacker.invalid/x",
            "bad url",
        ).forEach { expectUpdateError("UNTRUSTED_REDIRECT") { UpdateSource.requireTransportUrl(it) } }
    }

    /** 验证已取消任务不发起连接；无入参和返回值。 */
    @Test
    fun cancelledJobFailsBeforeAnyNetworkRequest() {
        val job = UpdateJob().apply { cancel() }
        assertTrue(job.isCancelled)
        expectUpdateError("CANCELLED") { GitHubHttp.open(UpdateSource.API_URL, job) }
    }

    /** 验证只允许持有者释放当前任务；无入参和返回值。 */
    @Test
    fun oneActiveJobAndOnlyItsOwnerCanReleaseIt() {
        val first = requireNotNull(UpdateJobs.acquire())
        try {
            assertNull(UpdateJobs.acquire())
            UpdateJobs.release(UpdateJob())
            assertNull(UpdateJobs.acquire())
        } finally {
            UpdateJobs.release(first)
        }
        val next = UpdateJobs.acquire()
        assertNotNull(next)
        if (next != null) UpdateJobs.release(next)
    }
}
