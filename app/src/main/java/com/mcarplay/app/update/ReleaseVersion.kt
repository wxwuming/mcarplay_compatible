/** 解析与比较 GitHub 发行标签，按 Gradle 编码规则计算标准 APK 的版本号。 */
package com.mcarplay.app.update

/**
 * 可参与更新比较的发行版本。
 * @constructor 根据 [major]、[minor]、[patch] 和可选的 [test] 构造版本。
 * @property major 主版本号。
 * @property minor 次版本号。
 * @property patch 修订号。
 * @property test 预发布序号，正式版为 null。
 */
data class ReleaseVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val test: Int?,
) : Comparable<ReleaseVersion> {
    /** APK 中不包含预发布后缀的基础版本名。 */
    val base: String get() = "$major.$minor.$patch"

    /** 规范化的 GitHub 发行标签。 */
    val tag: String get() = "v$base" + (test?.let { "-test.$it" } ?: "")

    /** 与 Gradle 中不带开发构建号的 Android 版本编码一致。 */
    val versionCode: Long get() = ((major * COMPONENT_RADIX + minor) * COMPONENT_RADIX + patch) * BUILD_RADIX

    /** 与 [other] 按数字和预发布顺序比较，返回负数、零或正数表示较旧、相同或较新。 */
    override fun compareTo(other: ReleaseVersion): Int {
        val baseOrder = compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch })
        if (baseOrder != 0) return baseOrder
        return when {
            test == null && other.test == null -> 0
            test == null -> 1
            other.test == null -> -1
            else -> test.compareTo(other.test)
        }
    }

    companion object {
        /** 次版本号与修订号各占两位十进制数。 */
        private const val COMPONENT_RADIX = 100L

        /** 版本编码最低四位留给开发构建号。 */
        private const val BUILD_RADIX = 10_000L

        /** 解析 [value] 的基础版本或发行标签，格式错误或超出 Android 版本编码范围时返回 null。 */
        fun parse(value: String): ReleaseVersion? {
            val match =
                Regex("v?(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)(?:-test\\.(0|[1-9][0-9]*))?")
                    .matchEntire(value) ?: return null
            val (major, minor, patch, preview) = match.destructured
            val version =
                ReleaseVersion(
                    major.toIntOrNull() ?: return null,
                    minor.toIntOrNull() ?: return null,
                    patch.toIntOrNull() ?: return null,
                    preview.takeIf { it.isNotEmpty() }?.let { it.toIntOrNull() ?: return null },
                )
            if (version.minor >= COMPONENT_RADIX || version.patch >= COMPONENT_RADIX) return null
            return version.takeIf { it.versionCode <= Int.MAX_VALUE }
        }
    }
}

/** 发行版本相对本地版本的比较结果；无参构造，仅由下列单例表示。 */
sealed class UpdateRelation {
    /** 可升级。 */
    data object Newer : UpdateRelation()

    /** 与本地版本相同。 */
    data object Same : UpdateRelation()

    /** 低于本地版本。 */
    data object Older : UpdateRelation()

    /** 基础版本相同但本地发行标签未知，不能判定预发布顺序。 */
    data object UnknownSameBase : UpdateRelation()
}

/** 将 [candidate] 与本地基础版本 [installedBase] 和发行标签 [installedTag] 比较，返回能否升级的判定。 */
fun compareRelease(
    candidate: ReleaseVersion,
    installedBase: ReleaseVersion,
    installedTag: String,
): UpdateRelation {
    val tagged = ReleaseVersion.parse(installedTag)?.takeIf { it.base == installedBase.base }
    if (tagged == null && candidate.base == installedBase.base) return UpdateRelation.UnknownSameBase
    val comparison = candidate.compareTo(tagged ?: installedBase)
    return when {
        comparison > 0 -> UpdateRelation.Newer
        comparison < 0 -> UpdateRelation.Older
        else -> UpdateRelation.Same
    }
}
