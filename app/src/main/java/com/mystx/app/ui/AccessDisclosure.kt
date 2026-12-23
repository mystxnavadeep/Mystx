package com.mystx.app.ui

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.mystx.app.R
import com.mystx.app.api.MystxCloudClient
import com.mystx.app.model.AccessibilityPrivacy
import com.mystx.app.model.PrefKeys
import com.mystx.app.service.textDestinations
import com.mystx.app.ui.components.DetailSheet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun rememberPrivacyRevision(prefs: SharedPreferences): Int {
    var revision by remember(prefs) { mutableIntStateOf(0) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> revision++ }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return revision
}

@Composable
internal fun rememberAccessFlags(prefs: SharedPreferences): Pair<Boolean, Boolean> {
    val revision = rememberPrivacyRevision(prefs)
    return remember(revision, prefs) {
        AccessibilityPrivacy.agreed(prefs) to prefs.getBoolean(PrefKeys.PAUSE_TYPING, false)
    }
}

/**
 * Display configured destinations only. This does not make a network request or log any activity.
 */
@Composable
internal fun rememberTextRoute(): String? {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    val revision = rememberPrivacyRevision(prefs)
    var resume by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        resume++
        onPauseOrDispose {}
    }
    var route by remember(revision, resume) { mutableStateOf<String?>(null) }
    LaunchedEffect(revision, resume) {
        route =
            withContext(Dispatchers.IO) {
                val cloud = MystxCloudClient.hasActivePaidCloudAi(context)
                val destinations = textDestinations(prefs, cloud)
                when {
                    destinations.isEmpty() -> "No text endpoint configured. Check Settings."
                    else -> destinations.joinToString(" · ")
                }
            }
    }
    return route
}

internal fun openAccessSettings(context: Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        .onFailure {
            Toast.makeText(context, "Open Accessibility in Android Settings.", Toast.LENGTH_LONG)
                .show()
        }
}

@Composable
internal fun AccessibilityDetails(route: String?) {
    Text(stringResource(R.string.accessibility_disclosure_text))
    Text("Where AI text can go", fontWeight = FontWeight.Bold)
    Text(route ?: "Checking settings…")
    Text(
        "Enabled backups can receive the same request. A local copy of inputs and results is saved when history is on."
    )
    Text(
        "Pause on Home or block individual apps in Settings. Turning off Accessibility or withdrawing consent returns Mystx to setup."
    )
}

@Composable
internal fun AccessibilityDisclosure(
    prefs: SharedPreferences,
    onDismiss: () -> Unit,
    onAgree: () -> Unit,
) {
    val route = rememberTextRoute()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.accessibility_disclosure_title)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AccessibilityDetails(route)
            }
        },
        confirmButton = {
            TextButton(
                enabled = route != null,
                onClick = {
                    AccessibilityPrivacy.setConsent(prefs, true)
                    onAgree()
                },
            ) {
                Text(stringResource(R.string.accessibility_disclosure_agree))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("No thanks") } },
    )
}

/**
 * ACTION_SEND and PROCESS_TEXT can also be launched by another app. Require a deliberate tap before
 * uploading an image or a passage, including for PDF selections.
 */
@Composable
internal fun ExplainPermission(
    image: Boolean,
    onClose: () -> Unit,
    content: @Composable () -> Unit,
) {
    val route = rememberTextRoute()
    var accepted by rememberSaveable(image) { mutableStateOf(false) }
    if (accepted) {
        content()
        return
    }

    DetailSheet(
        if (image) "Send this image?" else "Explain this selection?",
        onClose,
        actionLabel = "Cancel",
    ) {
        if (image)
            Text(
                "Mystx sends the entire shared image to Google Gemini with your key. Check it for private details first."
            )
        else
            Text(
                "Mystx can send your selected text to the providers below. A saved answer may be used instead."
            )
        Text(
            if (image) "Text follow-ups can go to" else "Possible text recipients",
            fontWeight = FontWeight.Bold,
        )
        Text(route ?: "Checking settings…")
        Text(
            "Follow-ups include recent conversation text. Enabled backups can receive the same request. Text explanations can be saved in local history."
        )

        com.mystx.app.ui.components.MystGradientButton(
            text = "Explain",
            onClick = { accepted = true },
            modifier = Modifier.fillMaxWidth(),
            enabled = route != null,
        )
    }
}
