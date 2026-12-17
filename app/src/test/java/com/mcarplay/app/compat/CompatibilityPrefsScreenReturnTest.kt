/** 验证回屏和借屏实验的偏好持久化与默认隔离。 */
package com.mcarplay.app.compat

import android.content.Context
import android.content.SharedPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * 回屏偏好中性 API 的持久化契约：底层仍是 `settings` 文件里的历史键
 * `compat_passat_return_strategy`，只改 Kotlin 符号，不做键迁移。
 */
@RunWith(RobolectricTestRunner::class)
class CompatibilityPrefsScreenReturnTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        settings().edit().clear().commit()
    }

    @After
    fun tearDown() {
        settings().edit().clear().commit()
    }

    /** 验证默认暂停、三选一持久化及回退旧版本时不能同时打开释放，无返回值。 */
    @Test
    fun borrowReleaseIsOffByDefaultAndIndependentOfReturnStrategy() {
        assertEquals(ScreenBorrowMode.PAUSE, CompatibilityPrefs.screenBorrowMode(context))
        ScreenBorrowMode.entries.forEach { mode ->
            CompatibilityPrefs.setScreenBorrowMode(context, mode)
            assertEquals(mode, CompatibilityPrefs.screenBorrowMode(context))
            assertEquals(mode == ScreenBorrowMode.RELEASE, settings().getBoolean(BORROW_LEGACY_KEY, false))
            assertEquals(mode == ScreenBorrowMode.RELEASE, CompatibilityPrefs.screenBorrowReleaseCarWithEnabled(context))
        }
        assertEquals(ScreenReturnStrategy.OFF, CompatibilityPrefs.screenReturnStrategy(context))
        CompatibilityPrefs.setScreenBorrowMode(context, ScreenBorrowMode.PAUSE)
        assertEquals(ScreenBorrowMode.PAUSE, CompatibilityPrefs.screenBorrowMode(context))
    }

    /** 原释放开关只迁移为释放；新键优先，冲突或非法值不能同时激活两个实验，无返回值。 */
    @Test
    fun legacyReleaseAndConflictingSettingsNeverEnableBothExperiments() {
        settings().edit().putBoolean(BORROW_LEGACY_KEY, true).commit()
        assertEquals(ScreenBorrowMode.RELEASE, CompatibilityPrefs.screenBorrowMode(context))
        assertFalse(CompatibilityPrefs.screenBorrowReleaseCarWithEnabled(context))
        CompatibilityPrefs.confirmScreenBorrowReleaseCarWith(context)
        assertTrue(CompatibilityPrefs.screenBorrowReleaseCarWithEnabled(context))
        settings().edit().putString(BORROW_KEY, ScreenBorrowMode.CONTINUE.key).commit()
        assertEquals(ScreenBorrowMode.CONTINUE, CompatibilityPrefs.screenBorrowMode(context))
        for (unknown in listOf("", "CONTINUE", "invalid")) {
            settings().edit().putString(BORROW_KEY, unknown).commit()
            assertEquals(ScreenBorrowMode.PAUSE, CompatibilityPrefs.screenBorrowMode(context))
        }
    }

    /** 旧版仅保存释放模式时，升级后不会自动扩展到 CarWith 原生源，无返回值。 */
    @Test
    fun legacyReleaseWithoutNewCarWithOptInRemainsDisabledForNativeSource() {
        settings().edit().putBoolean(BORROW_LEGACY_KEY, true).commit()

        assertEquals(ScreenBorrowMode.RELEASE, CompatibilityPrefs.screenBorrowMode(context))
        assertFalse(CompatibilityPrefs.screenBorrowReleaseCarWithEnabled(context))
    }

    @Test
    fun legacyKeyRoundTripsThroughTheNeutralApi() {
        // 旧版本（或用户回滚）只写这个键；升级后必须原样读回。
        ScreenReturnStrategy.entries.forEach { strategy ->
            settings().edit().putString(LEGACY_KEY, strategy.key).commit()
            assertEquals(strategy, CompatibilityPrefs.screenReturnStrategy(context))
        }
    }

    @Test
    fun neutralSetterWritesTheUnchangedLegacyKeyAndNothingElse() {
        // apply() 的语义与旧 setter 相同：写完同上下文立刻可读，且不新增第二个键。
        ScreenReturnStrategy.entries.forEach { strategy ->
            CompatibilityPrefs.setScreenReturnStrategy(context, strategy)
            assertEquals(strategy.key, settings().getString(LEGACY_KEY, null))
            assertEquals("不得迁移到新键", setOf(LEGACY_KEY), settings().all.keys)
            assertEquals(strategy, CompatibilityPrefs.screenReturnStrategy(context))
        }
    }

    @Test
    fun missingUnknownWrongCaseOrBlankValuesFallBackToOff() {
        assertFalse(settings().contains(LEGACY_KEY))
        assertEquals(ScreenReturnStrategy.OFF, CompatibilityPrefs.screenReturnStrategy(context))
        listOf("", " ", "unknown", "OFF", "Rebuild_Retry", " rebuild_retry", "disconnect ").forEach { raw ->
            settings().edit().putString(LEGACY_KEY, raw).commit()
            assertEquals("$raw 必须回退 OFF", ScreenReturnStrategy.OFF, CompatibilityPrefs.screenReturnStrategy(context))
        }
    }

    @Test
    fun writeIsVisibleToTheSameContextWithoutTouchingOtherSettings() {
        settings().edit().putString(UNRELATED_KEY, UNRELATED_VALUE).commit()

        CompatibilityPrefs.setScreenReturnStrategy(context, ScreenReturnStrategy.NO_REBUILD)

        assertEquals(ScreenReturnStrategy.NO_REBUILD, CompatibilityPrefs.screenReturnStrategy(context))
        assertEquals(UNRELATED_VALUE, settings().getString(UNRELATED_KEY, null))
        assertTrue(settings().contains(LEGACY_KEY))
    }

    private fun settings(): SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private companion object {
        const val PREFS_NAME = "settings"
        const val LEGACY_KEY = "compat_passat_return_strategy"

        /** 旧版本释放视频流偏好键。 */
        const val BORROW_LEGACY_KEY = "compat_screen_borrow_release"

        /** 新版本互斥借屏策略键。 */
        const val BORROW_KEY = "compat_screen_borrow_mode"
        const val BORROW_CARWITH_OPT_IN_KEY = "compat_screen_borrow_release_carwith"
        const val UNRELATED_KEY = "unrelated_key"
        const val UNRELATED_VALUE = "kept"
    }
}
