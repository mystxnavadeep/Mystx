package com.mystx.app.service.ocr

import androidx.core.content.edit
import android.content.SharedPreferences

enum class OcrEdgeSide {
    LEFT, RIGHT;

    companion object {
        fun fromStored(value: String?): OcrEdgeSide =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: RIGHT
    }
}

data class OcrEdgeSettings(
    val enabled: Boolean = false,
    val side: OcrEdgeSide = OcrEdgeSide.RIGHT,
    val heightDp: Int = 64,
    val opacity: Float = 0.8f,
    val verticalPosition: Float = 0.5f
) {
    fun normalized(): OcrEdgeSettings = copy(
        heightDp = heightDp.coerceIn(MIN_HEIGHT_DP, MAX_HEIGHT_DP),
        opacity = if (opacity.isFinite()) opacity.coerceIn(MIN_OPACITY, 1f) else 0.8f,
        verticalPosition = if (verticalPosition.isFinite()) {
            verticalPosition.coerceIn(0f, 1f)
        } else {
            0.5f
        }
    )

    companion object {
        const val MIN_HEIGHT_DP = 48
        const val MAX_HEIGHT_DP = 96
        const val MIN_OPACITY = 0.35f
    }
}

/** Additive settings in the existing settings store; no migrations or unrelated writes. */
object OcrEdgePreferences {
    const val KEY_ENABLED = "ocr_edge_enabled"
    const val KEY_SIDE = "ocr_edge_side"
    const val KEY_HEIGHT_DP = "ocr_edge_height_dp"
    const val KEY_OPACITY = "ocr_edge_opacity"
    const val KEY_VERTICAL_POSITION = "ocr_edge_vertical_position"

    private val keys = setOf(
        KEY_ENABLED, KEY_SIDE, KEY_HEIGHT_DP, KEY_OPACITY, KEY_VERTICAL_POSITION
    )

    // Android 11+ may report a null key when the whole preferences store is cleared.
    fun isPreference(key: String?): Boolean = key == null || key in keys

    fun read(prefs: SharedPreferences): OcrEdgeSettings = OcrEdgeSettings(
        enabled = safely(false) { prefs.getBoolean(KEY_ENABLED, false) },
        side = OcrEdgeSide.fromStored(safely<String?>(null) { prefs.getString(KEY_SIDE, null) }),
        heightDp = safely(64) { prefs.getInt(KEY_HEIGHT_DP, 64) },
        opacity = safely(0.8f) { prefs.getFloat(KEY_OPACITY, 0.8f) },
        verticalPosition = safely(0.5f) { prefs.getFloat(KEY_VERTICAL_POSITION, 0.5f) }
    ).normalized()

    fun save(prefs: SharedPreferences, settings: OcrEdgeSettings) {
        val clean = settings.normalized()
        prefs.edit {
                putBoolean(KEY_ENABLED, clean.enabled)
                .putString(KEY_SIDE, clean.side.name)
                .putInt(KEY_HEIGHT_DP, clean.heightDp)
                .putFloat(KEY_OPACITY, clean.opacity)
                .putFloat(KEY_VERTICAL_POSITION, clean.verticalPosition)
            }
    }

    fun saveVerticalPosition(prefs: SharedPreferences, position: Float) {
        val bounded = OcrEdgeSettings(verticalPosition = position).normalized().verticalPosition
        prefs.edit { putFloat(KEY_VERTICAL_POSITION, bounded) }
    }

    private inline fun <T> safely(fallback: T, read: () -> T): T = try {
        read()
    } catch (_: ClassCastException) {
        fallback
    }
}
