/** 钉住声明仅从手动入口打开，以及移除接受状态后 remote 台架的实际权限边界。 */
package com.mcarplay.app.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 启动链涉及完整主页，用既有源码扫描器检查调用边，不驱动连接，无构造参数。 */
class DisclaimerEntryTest {
    /** 主页面只保留声明函数及手动点击调用，启动和恢复不得再打开，无入参和返回值。 */
    @Test
    fun disclaimerCanOnlyBeOpenedFromItsManualEntry() {
        val activity = SourceTree.scan("MainActivity.kt").code.replace(Regex("\\s+"), " ")

        assertEquals(2, Regex("\\bshowDisclaimer\\s*\\(").findAll(activity).count())
        assertTrue(activity.contains("findViewById<LinearLayout>(R.id.btnDisclaimer).setOnClickListener { showDisclaimer() }"))
        assertFalse(activity.contains("DisclaimerPrefs"))
        assertFalse(activity.contains("disclaimerDeadlineAt"))
        assertFalse(activity.contains("needsDisclaimerAtLaunch"))
        assertTrue(activity.contains("maybeShowWhatsNew()"))
    }

    /** 只读窗口立即可关闭且不读写接受偏好，不引入退出任务或断连回调，无入参和返回值。 */
    @Test
    fun manualDialogIsReadOnlyAndCancelable() {
        val dialog = SourceTree.scan("legal/DisclaimerDialog.kt").code
        val layout = SourceTree.repoRoot.resolve("app/src/main/res/layout/dialog_disclaimer.xml").readText()

        assertTrue(dialog.contains("dialog.setCancelable(true)"))
        assertTrue(dialog.contains("dialog.setCanceledOnTouchOutside(true)"))
        assertTrue(dialog.contains("closeButton.setOnClickListener { dialog.dismiss() }"))
        assertFalse(dialog.contains("requireAcceptance"))
        assertFalse(dialog.contains("getSharedPreferences"))
        assertFalse(dialog.contains("SessionController"))
        assertFalse(dialog.contains("Handler"))
        assertTrue(layout.contains("android:text=\"@string/action_close\""))
        assertFalse(layout.contains("android:enabled=\"false\""))
    }

    /** remote 台架只移除旧接受状态，仍需 DEBUG 构建和 DUMP 调用权限，无入参和返回值。 */
    @Test
    fun remoteBenchRetainsItsDebugAndManifestPermissionGuards() {
        val remoteRoot = SourceTree.repoRoot.resolve("app/src/remote")
        val bench = KotlinSource.scan(remoteRoot.resolve("java/com/mcarplay/app/bridge/UsbMediaBenchActivity.kt").readText()).code
        val manifest = remoteRoot.resolve("AndroidManifest.xml").readText()
        val declaration =
            checkNotNull(Regex("""<activity\b[^>]*android:name="\.bridge\.UsbMediaBenchActivity"[^>]*>""").find(manifest)).value

        assertTrue(bench.contains("if (!BuildConfig.DEBUG)"))
        assertFalse(bench.contains("DisclaimerPrefs"))
        assertTrue(declaration.contains("android:permission=\"android.permission.DUMP\""))
    }
}
