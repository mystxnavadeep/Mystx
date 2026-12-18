package com.mystx.app.ui

import android.content.SharedPreferences
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mystx.app.R
import com.mystx.app.service.ocr.OcrEdgePreferences
import com.mystx.app.service.ocr.OcrEdgeSettings
import com.mystx.app.service.ocr.OcrEdgeSide
import com.mystx.app.service.ocr.OcrShortcutBroker
import com.mystx.app.ui.components.MystCard
import kotlin.math.roundToInt

/** OCR-only entry-point preferences. Existing command/provider settings remain untouched. */
@Composable
fun OcrShortcutSettings(prefs: SharedPreferences) {
    var settings by remember(prefs) { mutableStateOf(OcrEdgePreferences.read(prefs)) }
    val supported = OcrShortcutBroker.supportsScreenText(Build.VERSION.SDK_INT)

    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (OcrEdgePreferences.isPreference(key)) settings = OcrEdgePreferences.read(prefs)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun save(next: OcrEdgeSettings) {
        val normalized = next.normalized()
        if (normalized == settings) return
        settings = normalized
        OcrEdgePreferences.save(prefs, normalized)
    }

    MystCard {
        Text(
            text = stringResource(R.string.ocr_shortcuts_title),
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(
                if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) R.string.ocr_shortcuts_android_10
                else R.string.ocr_shortcuts_description
            ),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = stringResource(R.string.ocr_edge_title),
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = stringResource(R.string.ocr_edge_description),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = supported && settings.enabled,
                onCheckedChange = { save(settings.copy(enabled = it)) },
                enabled = supported
            )
        }

        if (!supported) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.ocr_tile_unsupported),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else if (settings.enabled) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.ocr_edge_side),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = settings.side == OcrEdgeSide.LEFT,
                    onClick = { save(settings.copy(side = OcrEdgeSide.LEFT)) },
                    label = { Text(stringResource(R.string.ocr_edge_left)) }
                )
                FilterChip(
                    selected = settings.side == OcrEdgeSide.RIGHT,
                    onClick = { save(settings.copy(side = OcrEdgeSide.RIGHT)) },
                    label = { Text(stringResource(R.string.ocr_edge_right)) }
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.ocr_edge_size, settings.heightDp),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Slider(
                value = settings.heightDp.toFloat(),
                onValueChange = { save(settings.copy(heightDp = it.roundToInt())) },
                valueRange = OcrEdgeSettings.MIN_HEIGHT_DP.toFloat()..OcrEdgeSettings.MAX_HEIGHT_DP.toFloat()
            )
            Text(
                text = stringResource(R.string.ocr_edge_opacity, (settings.opacity * 100).roundToInt()),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Slider(
                value = settings.opacity,
                onValueChange = { save(settings.copy(opacity = (it * 100).roundToInt() / 100f)) },
                valueRange = OcrEdgeSettings.MIN_OPACITY..1f
            )
            Text(
                text = stringResource(R.string.ocr_edge_hidden_note),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(14.dp))
        Text(
            text = stringResource(R.string.ocr_tile_title),
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.ocr_tile_instructions),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
