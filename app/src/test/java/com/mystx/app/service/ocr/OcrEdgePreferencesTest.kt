package com.mystx.app.service.ocr

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class OcrEdgePreferencesTest {
    private lateinit var prefs: SharedPreferences

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        prefs = app.getSharedPreferences("ocr_edge_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
    }

    @Test
    fun newInstallIsDisabledAndReadingDoesNotWriteUserPreferences() {
        val settings = OcrEdgePreferences.read(prefs)
        assertFalse(settings.enabled)
        assertEquals(OcrEdgeSide.RIGHT, settings.side)
        assertEquals(64, settings.heightDp)
        assertEquals(0.8f, settings.opacity, 0f)
        assertEquals(0.5f, settings.verticalPosition, 0f)
        assertTrue(prefs.all.isEmpty())
    }

    @Test
    fun malformedStoredTypesUseSafeDefaultsWithoutClearingData() {
        prefs.edit()
            .putString(OcrEdgePreferences.KEY_ENABLED, "not a boolean")
            .putString(OcrEdgePreferences.KEY_HEIGHT_DP, "bad size")
            .putString(OcrEdgePreferences.KEY_OPACITY, "bad opacity")
            .putFloat(OcrEdgePreferences.KEY_VERTICAL_POSITION, Float.NaN)
            .putString("existing_command_data", "keep")
            .commit()

        assertEquals(OcrEdgeSettings(), OcrEdgePreferences.read(prefs))
        assertEquals("keep", prefs.getString("existing_command_data", null))
        assertEquals("bad size", prefs.getString(OcrEdgePreferences.KEY_HEIGHT_DP, null))
    }

    @Test
    fun importedOutOfRangeValuesCannotCreateOffscreenOrInvisibleHandle() {
        prefs.edit()
            .putInt(OcrEdgePreferences.KEY_HEIGHT_DP, -100)
            .putFloat(OcrEdgePreferences.KEY_OPACITY, -1f)
            .putFloat(OcrEdgePreferences.KEY_VERTICAL_POSITION, 100f)
            .commit()

        val settings = OcrEdgePreferences.read(prefs)
        assertEquals(OcrEdgeSettings.MIN_HEIGHT_DP, settings.heightDp)
        assertEquals(OcrEdgeSettings.MIN_OPACITY, settings.opacity, 0f)
        assertEquals(1f, settings.verticalPosition, 0f)
        assertEquals(
            OcrEdgeSettings.MAX_HEIGHT_DP,
            OcrEdgeSettings(heightDp = Int.MAX_VALUE).normalized().heightDp
        )
        assertEquals(0.8f, OcrEdgeSettings(opacity = Float.POSITIVE_INFINITY).normalized().opacity, 0f)
    }

    @Test
    fun savingEdgePreferencesPreservesAllUnrelatedValues() {
        prefs.edit().putString("trigger_prefix", "/").putBoolean("existing_setting", true).commit()
        val chosen = OcrEdgeSettings(true, OcrEdgeSide.LEFT, 80, 0.6f, 0.75f)
        OcrEdgePreferences.save(prefs, chosen)

        assertEquals(chosen, OcrEdgePreferences.read(prefs))
        assertEquals("/", prefs.getString("trigger_prefix", null))
        assertTrue(prefs.getBoolean("existing_setting", false))
    }

    @Test
    fun draggingUpdatesOnlyPositionAndClampsAtScreenEdges() {
        val chosen = OcrEdgeSettings(true, OcrEdgeSide.LEFT, 80, 0.6f, 0.75f)
        OcrEdgePreferences.save(prefs, chosen)
        OcrEdgePreferences.saveVerticalPosition(prefs, -3f)
        assertEquals(chosen.copy(verticalPosition = 0f), OcrEdgePreferences.read(prefs))
    }
}
