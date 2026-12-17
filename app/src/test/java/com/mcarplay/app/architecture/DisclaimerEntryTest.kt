/** 钉住声明在新启动及手动入口出现，并保留 remote 台架的实际权限边界。 */
package com.mcarplay.app.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 启动链涉及完整主页，用既有源码扫描器检查调用边，不驱动连接，无构造参数。 */
class DisclaimerEntryTest {
    /** 新启动先显示声明、关闭后再显示更新提示；菜单仍可随时手动重看，无入参和返回值。 */
    @Test
    fun disclaimerIsShownOnFreshLaunchAndManualEntry() {
        val activity = SourceTree.scan("MainActivity.kt").code.replace(Regex("\\s+"), " ")

        assertEquals(3, Regex("\\bshowDisclaimer\\s*\\(").findAll(activity).count())
        assertTrue(activity.contains("findViewById<LinearLayout>(R.id.btnDisclaimer).setOnClickListener { showDisclaimer() }"))
        assertTrue(activity.contains("if (savedInstanceState == null) { showDisclaimer(afterDismiss = ::maybeShowWhatsNew) }"))
        assertTrue(activity.contains("if (!suppressDisclaimerAfterDismiss && !isFinishing && !isDestroyed) afterDismiss?.invoke()"))
        assertTrue(activity.contains("else { maybeShowWhatsNew() }"))
        assertFalse(activity.contains("DisclaimerPrefs"))
    }

    /** Activity 销毁时声明清理不触发安装更新提示，无入参和返回值。 */
    @Test
    fun destroyingActivitySuppressesDisclaimerDismissFollowUp() {
        val activity = SourceTree.scan("MainActivity.kt").code.replace(Regex("\\s+"), " ")

        assertTrue(activity.contains("suppressDisclaimerAfterDismiss = true super.onDestroy()"))
        assertTrue(activity.contains("if (!suppressDisclaimerAfterDismiss && !isFinishing && !isDestroyed) afterDismiss?.invoke()"))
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
