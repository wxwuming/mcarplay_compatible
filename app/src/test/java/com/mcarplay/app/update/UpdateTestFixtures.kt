/** 提供独立于生产更新源的发行样本及不联网的传输替身。 */
package com.mcarplay.app.update

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import java.io.ByteArrayInputStream
import java.security.MessageDigest

/** 固定期望的更新仓库，不引用生产常量，以便发现误切回上游的问题。 */
internal const val EXPECTED_REPOSITORY = "wxwuming/mcarplay_compatible"

/** 用于验证拒绝旧仓库地址的负例，不能作为备用下载源。 */
internal const val PREVIOUS_REPOSITORY = "wangxso/mcarplay"

/** 返回 [bytes] 的小写 SHA-256 测试摘要。 */
internal fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/** 用发行标签 [tag]、文件名 [name] 和内容 [bytes] 返回模拟 GitHub 资产。 */
internal fun assetJson(
    tag: String,
    name: String = "mcarplay-${requireNotNull(ReleaseVersion.parse(tag)).base}.apk",
    bytes: ByteArray = "test apk".toByteArray(),
): JSONObject =
    JSONObject()
        .put("name", name)
        .put("state", "uploaded")
        .put("browser_download_url", "https://github.com/$EXPECTED_REPOSITORY/releases/download/$tag/$name")
        .put("size", bytes.size)
        .put("digest", "sha256:${sha256(bytes)}")

/** 返回以 [tag] 为标签且包含一个标准 APK 的模拟发行项。 */
internal fun releaseJson(tag: String = "v0.1.2-test.1"): JSONObject =
    JSONObject()
        .put("tag_name", tag)
        .put("name", "Release $tag")
        .put("body", "Release notes")
        .put("draft", false)
        .put("prerelease", tag.contains("-test."))
        .put("assets", JSONArray().put(assetJson(tag)))

/** 以 [bytes] 作为 APK 内容，返回经生产解析器解析的发行项。 */
internal fun testRelease(bytes: ByteArray = "test apk".toByteArray()): GitHubRelease {
    val tag = "v0.1.2-test.1"
    val json = releaseJson(tag).put("assets", JSONArray().put(assetJson(tag, bytes = bytes)))
    return requireNotNull(UpdateSource.latest(JSONArray().put(json).toString(), true))
}

/** 执行 [block] 并断言抛出错误码为 [code] 的更新异常，无返回值。 */
internal fun expectUpdateError(
    code: String,
    block: () -> Unit,
) {
    assertEquals(code, assertThrows(UpdateException::class.java, block).code)
}

/** 通过 [contents] 的地址到响应字节映射构造内存传输，不访问网络。 */
internal class MemoryTransport(
    /** 地址对应的响应数据。 */
    private val contents: Map<String, ByteArray>,
) : UpdateTransport {
    /** 按请求顺序记录访问地址。 */
    val opened = mutableListOf<String>()

    /** 已关闭响应的个数。 */
    var closed = 0

    /** 检查 [job] 并按 [url] 返回内存响应，访问未声明的地址时抛出异常。 */
    override fun open(
        url: String,
        job: UpdateJob,
    ): UpdateResponse {
        job.check()
        opened.add(url)
        return UpdateResponse(ByteArrayInputStream(requireNotNull(contents[url]) { "Unexpected URL $url" })) { closed++ }
    }
}
