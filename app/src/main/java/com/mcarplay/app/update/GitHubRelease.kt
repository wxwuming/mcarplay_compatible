/** 解析指定 GitHub 仓库的发行元数据，筛选更新并校验发行资产的来源。 */
package com.mcarplay.app.update

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/**
 * 更新流程的可展示错误。
 * @constructor 用 [code] 错误码和 [message] 默认提示构造异常。
 * @property code 供界面本地化和日志分类使用的错误码。
 */
class UpdateException(
    val code: String,
    message: String,
) : Exception(message)

/**
 * 已上传的发行文件。
 * @constructor 由仓库提供的文件信息构造下载元数据。
 * @property name 无路径的文件名。
 * @property url 本仓库下的 HTTPS 下载地址。
 * @property size 声明的字节数。
 * @property sha256 小写摘要；未提供时从校验文件读取。
 */
data class ReleaseAsset(
    val name: String,
    val url: String,
    val size: Long,
    val sha256: String?,
)

/**
 * 通过来源、版本和资产筛选的发行项。
 * @constructor 用版本信息和对应资产构造发行项。
 * @property version 解析后的发行标签。
 * @property title 发行标题。
 * @property notes 双语发行说明。
 * @property preview 是否属于预发布频道。
 * @property apk 唯一的标准版安装包。
 * @property checksums 可选的校验文件。
 */
data class GitHubRelease(
    val version: ReleaseVersion,
    val title: String,
    val notes: String,
    val preview: Boolean,
    val apk: ReleaseAsset,
    val checksums: ReleaseAsset?,
) {
    /** 只从固定仓库和规范标签构造页面地址，不使用响应内的外部链接。 */
    val pageUrl: String get() = "${UpdateSource.RELEASES_URL}/tag/${version.tag}"
}

/** 统一限定正式版、预发布版、浏览器入口与下载校验使用的更新源。 */
object UpdateSource {
    /** 唯一可信的 GitHub 仓库，格式为所有者/仓库名。 */
    const val REPOSITORY = "wxwuming/mcarplay_compatible"

    /** 浏览器发行列表及发行资产的共同前缀。 */
    const val RELEASES_URL = "https://github.com/$REPOSITORY/releases"

    /** APK 和校验文件在当前仓库的固定下载前缀，含目录分隔符。 */
    private const val DOWNLOAD_PREFIX = "$RELEASES_URL/download/"

    /** 两个更新频道共用的 GitHub Releases API。 */
    private const val RELEASES_API = "https://api.github.com/repos/$REPOSITORY/releases"

    /** 包含预发布时查询的最近发行项数，单位为条。 */
    private const val RELEASE_COUNT = 20

    /** 包含预发布的发行列表请求地址。 */
    const val API_URL = "$RELEASES_API?per_page=$RELEASE_COUNT"

    /** 仅正式版的最新发行请求地址。 */
    const val STABLE_API_URL = "$RELEASES_API/latest"

    /** 单个 APK 允许下载的最大字节数。 */
    const val MAX_APK_BYTES = 100_000_000L

    /** 发行元数据响应的最大字节数。 */
    private const val MAX_METADATA_BYTES = 1_048_576

    /** SHA256SUMS.txt 元数据和下载共同遵守的字节上限。 */
    internal const val MAX_CHECKSUM_BYTES = 65_536

    /** 界面允许显示的发行标题字符数上限。 */
    private const val MAX_TITLE_CHARS = 160

    /** 界面允许显示的发行说明字符数上限。 */
    private const val MAX_NOTES_CHARS = 24_000

    /** HTTPS 默认端口，重定向不允许使用其他显式端口。 */
    private const val HTTPS_PORT = 443

    /** 通过 [transport] 按 [includePreviews] 查询指定频道，受 [job] 取消控制；返回最新可用发行项，无匹配时返回 null。 */
    fun fetch(
        transport: UpdateTransport,
        includePreviews: Boolean,
        job: UpdateJob,
    ): GitHubRelease? {
        val json =
            try {
                transport.text(if (includePreviews) API_URL else STABLE_API_URL, MAX_METADATA_BYTES, job)
            } catch (error: UpdateException) {
                if (!includePreviews && error.code == "HTTP_404") return null
                throw error
            }
        return latest(if (includePreviews) json else JSONArray().put(JSONObject(json)).toString(), includePreviews)
    }

    /** 验证 [url] 精确指向本仓库 [tag] 标签的 [name] 文件；成功无返回值，不匹配时抛出异常。 */
    fun requireDownloadUrl(
        url: String,
        tag: String,
        name: String,
    ) {
        if (url != "$DOWNLOAD_PREFIX$tag/$name") {
            throw UpdateException("UNTRUSTED_URL", "更新下载地址不属于本仓库，已拒绝")
        }
    }

    /** 检查 [url] 是否为本仓库的请求或 GitHub 资产分发地址；成功无返回值，非法跳转抛出异常。 */
    fun requireTransportUrl(url: String) {
        val uri = runCatching { URI(url) }.getOrNull()
        val host = uri?.host?.lowercase().orEmpty()
        val allowed =
            when (host) {
                "api.github.com" -> url == API_URL || url == STABLE_API_URL
                "github.com" -> uri != null && url.startsWith(DOWNLOAD_PREFIX) && uri.rawPath == uri.path && uri.normalize() == uri
                else -> host.endsWith(".githubusercontent.com")
            }
        if (uri?.scheme != "https" ||
            uri.userInfo != null ||
            uri.port !in listOf(-1, HTTPS_PORT) ||
            !allowed
        ) {
            throw UpdateException("UNTRUSTED_REDIRECT", "更新地址不属于本仓库或可信的 GitHub 下载服务，已拒绝")
        }
    }

    /** 从 [json] 列表中按 [includePreviews] 筛选并返回最高版本的合规发行项，无匹配时返回 null。 */
    fun latest(
        json: String,
        includePreviews: Boolean,
    ): GitHubRelease? {
        val array = JSONArray(json)
        val candidates = mutableListOf<GitHubRelease>()
        for (releaseIndex in 0 until array.length()) {
            val release = array.optJSONObject(releaseIndex) ?: continue
            if (release.optBoolean("draft")) continue
            val tag = release.optString("tag_name")
            val version = ReleaseVersion.parse(tag) ?: continue
            if (tag != version.tag) continue
            val preview = release.optBoolean("prerelease") || version.test != null
            if (preview && !includePreviews) continue
            val assets = release.optJSONArray("assets") ?: continue
            val parsed =
                (0 until assets.length()).mapNotNull { index ->
                    assets.optJSONObject(index)?.let { asset(it, version.tag) }
                }
            val names = setOf("mcarplay-${version.base}.apk", "mcarplay-${version.tag.removePrefix("v")}.apk")
            val apks = parsed.filter { it.name in names && it.size in 1..MAX_APK_BYTES }
            if (apks.size != 1) continue
            val checksums = parsed.singleOrNull { it.name == "SHA256SUMS.txt" && it.size in 1..MAX_CHECKSUM_BYTES }
            if (apks.single().sha256 == null && checksums == null) continue
            candidates.add(
                GitHubRelease(
                    version,
                    release.optString("name", tag).take(MAX_TITLE_CHARS),
                    release.optString("body").take(MAX_NOTES_CHARS),
                    preview,
                    apks.single(),
                    checksums,
                ),
            )
        }
        return candidates.maxByOrNull { it.version }
    }

    /** 从 [json] 解析 [tag] 的单个已上传资产，文件名或来源不符合要求时返回 null。 */
    private fun asset(
        json: JSONObject,
        tag: String,
    ): ReleaseAsset? {
        if (json.optString("state") != "uploaded") return null
        val name = json.optString("name")
        if (!Regex("[A-Za-z0-9._-]+").matches(name)) return null
        val url = json.optString("browser_download_url")
        if (runCatching { requireDownloadUrl(url, tag, name) }.isFailure) return null
        val digest =
            json
                .optString("digest")
                .takeIf { Regex("sha256:[a-fA-F0-9]{64}").matches(it) }
                ?.substringAfter(':')
                ?.lowercase()
        return ReleaseAsset(name, url, json.optLong("size", -1), digest)
    }

    /** 从 [text] 中返回 [fileName] 唯一对应的小写 SHA-256，缺失或重复时抛出异常。 */
    fun checksumFor(
        text: String,
        fileName: String,
    ): String {
        val matches =
            text
                .lineSequence()
                .mapNotNull { line ->
                    val match = Regex("([a-fA-F0-9]{64})\\s+\\*?(?:\\./)?([^/\\s]+)\\s*").matchEntire(line) ?: return@mapNotNull null
                    if (match.groupValues[2] == fileName) match.groupValues[1].lowercase() else null
                }.toList()
        if (matches.size != 1) throw UpdateException("MISSING_CHECKSUM", "发行包缺少唯一有效的 SHA-256 校验值")
        return matches.single()
    }
}
