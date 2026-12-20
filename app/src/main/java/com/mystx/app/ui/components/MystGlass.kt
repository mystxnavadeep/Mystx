package com.mystx.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.mystx.app.ui.theme.LocalMystUiStyle
import com.mystx.app.ui.theme.MystUiStyle

/**
 * Refined Obsidian-Cyan deep horizon backdrop in Liquid Glass mode,
 * and clean solid canvas in alternate themes.
 */
@Composable
fun MystAuroraBackdrop(modifier: Modifier = Modifier) {
    val style = LocalMystUiStyle.current
    if (style == MystUiStyle.LIQUID_GLASS) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colorStops = arrayOf(
                            0.00f to Color(0xFF000B0F),
                            0.45f to Color(0xFF02161D),
                            0.85f to Color(0xFF062530),
                            1.00f to Color(0xFF0A3240)
                        )
                    )
                )
        )
    } else {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
        )
    }
}
