/** 验证更新前对包名、版本、系统兼容性和签名的检查。 */
package com.mcarplay.app.update

import android.os.Build
import org.junit.Test

/** 无参创建的安装兼容性测试。 */
class ApkUpdateVerifierTest {
    /** 测试用预发布版本。 */
    private val version = requireNotNull(ReleaseVersion.parse("v0.1.2-test.2"))

    /** 用于判断安装兼容性的设备 API 级别。 */
    private val sdk = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    /** 与预发布标签一致的标准版 APK。 */
    private val candidate = ApkIdentity("com.mcarplay.app", "0.1.2", 1_020_000, setOf("certificate"), Build.VERSION_CODES.S)

    /** 已安装的同签名旧版。 */
    private val installed = candidate.copy(versionName = "0.1.1", versionCode = 1_010_000)

    /** 验证允许同签名升级及同编码预发布迭代；无入参和返回值。 */
    @Test
    fun acceptsSameSignerUpgradeAndEqualCodePreviewIteration() {
        ApkUpdateVerifier.requireCompatible(installed, candidate, version, sdk)
        ApkUpdateVerifier.requireCompatible(candidate, candidate, version, sdk)
    }

    /** 验证标准包不能覆盖其他包名或远程版；无入参和返回值。 */
    @Test
    fun wrongPackageAndRemoteFlavorCannotBeInstalled() {
        expectUpdateError("PACKAGE_MISMATCH") {
            ApkUpdateVerifier.requireCompatible(installed.copy(packageName = "com.mcarplay.app.rd"), candidate, version, sdk)
        }
        expectUpdateError("PACKAGE_MISMATCH") {
            ApkUpdateVerifier.requireCompatible(installed, candidate.copy(packageName = "attacker"), version, sdk)
        }
    }

    /** 验证版本名和编码均须与标签一致；无入参和返回值。 */
    @Test
    fun tagMustMatchBothVersionNameAndDerivedCode() {
        listOf(candidate.copy(versionName = "0.1.3"), candidate.copy(versionCode = candidate.versionCode + 1)).forEach {
            expectUpdateError("VERSION_MISMATCH") { ApkUpdateVerifier.requireCompatible(installed, it, version, sdk) }
        }
    }

    /** 验证阻止降级与不兼容的最低系统要求；无入参和返回值。 */
    @Test
    fun downgradeAndUnsupportedSdkAreRejected() {
        expectUpdateError("DOWNGRADE") {
            ApkUpdateVerifier.requireCompatible(installed.copy(versionCode = candidate.versionCode + 1), candidate, version, sdk)
        }
        expectUpdateError("SDK_UNSUPPORTED") {
            ApkUpdateVerifier.requireCompatible(installed, candidate.copy(minSdk = sdk + 1), version, sdk)
        }
    }

    /** 验证拒绝签名缺失或签名集合不同的 APK；无入参和返回值。 */
    @Test
    fun missingChangedAndAdditionalSignersAreRejected() {
        listOf(emptySet(), setOf("other"), setOf("certificate", "other")).forEach { signers ->
            expectUpdateError("SIGNATURE_MISMATCH") {
                ApkUpdateVerifier.requireCompatible(installed, candidate.copy(signerDigests = signers), version, sdk)
            }
        }
        expectUpdateError("SIGNATURE_MISMATCH") {
            ApkUpdateVerifier.requireCompatible(installed.copy(signerDigests = emptySet()), candidate, version, sdk)
        }
    }
}
