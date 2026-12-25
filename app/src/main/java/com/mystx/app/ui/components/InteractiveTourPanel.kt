package com.mystx.app.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mystx.app.Tab

internal fun tourTip(tab: Tab, prefix: String): String = when (tab) {
    Tab.Dashboard -> "Check that Mystx is active. Tap Pause to stop shortcuts and Lens, then Resume to use them again."
    Tab.Keys -> "Choose Mystx AI if you have Pro. To use your own AI provider, select it here and add your API key."
    Tab.Commands -> "Find ${prefix}fix in Studio and turn it on. In a chat, type “i am late ${prefix}fix” to correct your draft before sending."
    Tab.History -> "Find past answers here when history is on. For a fresh answer, tap Regenerate in the chat right after the text changes."
    Tab.Settings -> "Open Sharing & history to control saved answers. To block an app, go to Home → App access."
}

// The panel shares the dock's layout. It never covers a control or intercepts a tab tap.
@Composable
internal fun InteractiveTourPanel(
    step: Int,
    prefix: String,
    onStep: (Int) -> Unit,
    onSkip: () -> Unit,
) {
    val tab = Tab.entries[step]
    val last = step == Tab.entries.lastIndex
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 4.dp,
    ) {
        key(step) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${step + 1} / ${Tab.entries.size}   ${stringResource(tab.titleRes)}",
                        modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    TextButton(onClick = onSkip) { Text("Skip tour") }
                }
                LinearProgressIndicator(
                    progress = { (step + 1f) / Tab.entries.size },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    tourTip(tab, prefix),
                    modifier = Modifier.padding(vertical = 12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (step > 0) TextButton(onClick = { onStep(step - 1) }) { Text("Back") }
                    Spacer(Modifier.weight(1f))
                    Button(onClick = { onStep(step + 1) }) {
                        Text(if (last) "Finish" else "Next")
                    }
                }
            }
        }
    }
}
