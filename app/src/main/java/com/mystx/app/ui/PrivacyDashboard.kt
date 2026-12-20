package com.mystx.app.ui

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.edit
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.mystx.app.R
import com.mystx.app.api.MystxCloudClient
import com.mystx.app.model.AccessibilityPrivacy
import com.mystx.app.model.PrefKeys
import com.mystx.app.model.checkServiceEnabled
import com.mystx.app.service.AssistantService
import com.mystx.app.service.MystxMessagingService
import com.mystx.app.service.textDestinations
import com.mystx.app.ui.components.MystCard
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

/** Display configured destinations only. This does not make a network request or log any activity. */
@Composable
internal fun rememberTextRoute(): String? {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    val revision = rememberPrivacyRevision(prefs)
    var resume by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        resume++
        onPauseOrDispose { }
    }
    var route by remember(revision, resume) { mutableStateOf<String?>(null) }
    LaunchedEffect(revision, resume) {
        route = withContext(Dispatchers.IO) {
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
        .onFailure { Toast.makeText(context, "Open Accessibility in Android Settings.", Toast.LENGTH_LONG).show() }
}

@Composable
internal fun AccessibilityDetails(route: String?) {
    Text(stringResource(R.string.accessibility_disclosure_text))
    Text("Where AI text can go", fontWeight = FontWeight.Bold)
    Text(route ?: "Checking settings…")
    Text("Smart routing may choose any enabled provider. Backups can receive the same request. A local copy of inputs and results is saved when history is on.")
    Text("Pause or block apps on Home → Privacy dashboard. Turning off Accessibility or withdrawing consent returns Mystx to setup.")
}

@Composable
internal fun AccessibilityDisclosure(
    prefs: SharedPreferences,
    onDismiss: () -> Unit,
    onAgree: () -> Unit
) {
    val route = rememberTextRoute()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.accessibility_disclosure_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                AccessibilityDetails(route)
            }
        },
        confirmButton = {
            TextButton(enabled = route != null, onClick = {
                AccessibilityPrivacy.setConsent(prefs, true)
                onAgree()
            }) { Text(stringResource(R.string.accessibility_disclosure_agree)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("No thanks") } }
    )
}

/** ACTION_SEND and PROCESS_TEXT can also be launched by another app. Require a deliberate
 * tap before uploading an image or a passage, including for PDF selections. */
@Composable
internal fun ExplainPermission(image: Boolean, onClose: () -> Unit, content: @Composable () -> Unit) {
    val route = rememberTextRoute()
    var accepted by rememberSaveable(image) { mutableStateOf(false) }
    if (accepted) {
        content()
        return
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (image) "Send this image?" else "Explain this selection?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (image) Text("Mystx sends the entire shared image to Google Gemini with your key. Check it for private details first.")
                else Text("Mystx can send your selected text to the providers below. A saved answer may be used instead.")
                Text(if (image) "Text follow-ups can go to" else "Possible text recipients", fontWeight = FontWeight.Bold)
                Text(route ?: "Checking settings…")
                Text("Follow-ups include recent conversation text. Enabled backups can receive the same request. Text explanations can be saved in local history.")
            }
        },
        confirmButton = { TextButton(enabled = route != null, onClick = { accepted = true }) { Text("Explain") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } }
    )
}

@Composable
internal fun PrivacyDashboard(prefs: SharedPreferences, onClose: () -> Unit) {
    val context = LocalContext.current
    val (agreed, paused) = rememberAccessFlags(prefs)
    var systemOn by remember { mutableStateOf(checkServiceEnabled(context)) }
    var disclosure by rememberSaveable { mutableStateOf(false) }
    val route = rememberTextRoute()
    LifecycleResumeEffect(Unit) {
        systemOn = checkServiceEnabled(context)
        onPauseOrDispose { }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Privacy dashboard", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onClose) { Text("Done") }
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    MystCard {
                        Text(when {
                            !systemOn -> "Accessibility is off"
                            !agreed -> "Waiting for your agreement"
                            paused -> "Access paused"
                            !AssistantService.isConnectedLive -> "Service disconnected"
                            else -> "Shortcuts and Lens active"
                        }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("Android permission is " + (if (systemOn) "on" else "off") +
                            ". While paused you can still select and share text.")
                        if (agreed) {
                            Button(onClick = { prefs.edit { putBoolean(PrefKeys.PAUSE_TYPING, !paused) } },
                                modifier = Modifier.fillMaxWidth()) {
                                Text(if (paused) "Resume shortcuts and Lens" else "Pause shortcuts and Lens")
                            }
                            Text("Pausing stops new Accessibility reads and cancels pending work. It cannot recall sent requests.",
                                style = MaterialTheme.typography.bodySmall)
                            Text("Withdrawing consent returns you to required setup. Android permission stays on until you disable it in Settings.",
                                style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { AccessibilityPrivacy.setConsent(prefs, false) }) {
                                Text("Withdraw in-app consent")
                            }
                        }
                        if (!agreed || !systemOn) {
                            Button(onClick = { disclosure = true }) { Text("Review Accessibility") }
                        }
                        if (systemOn) {
                            TextButton(onClick = { openAccessSettings(context) }) { Text("Turn off in Android settings") }
                        }
                    }
                    MystCard {
                        Text("What Mystx reads", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(stringResource(R.string.accessibility_disclosure_text))
                        Spacer(Modifier.height(8.dp))
                        Text("Always protected", fontWeight = FontWeight.Bold)
                        Text("Mystx skips fields Android marks as passwords and known banking, wallet, password manager and authenticator apps. Detection is limited. Block any other sensitive apps below.")
                        Text("On Android 7 and newer some payment apps also turn the service off. Reopen Mystx after payment to review access.")
                    }
                    PrivacyControls(prefs)
                    MystCard {
                        Text("AI destinations", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("Possible recipients for text", fontWeight = FontWeight.SemiBold)
                        Text(route ?: "Checking settings…", color = MaterialTheme.colorScheme.primary)
                        Text("These are settings, not a log. Available keys and model routing determine the recipient. Mystx AI processes signed-in requests through its server and model provider.")
                        Text(if (prefs.getBoolean(PrefKeys.FAILOVER_ENABLED, false))
                            "Backup providers are on. The same input can reach more than one provider. Change this in Settings."
                            else "Backup providers are off.")
                        Text("Shared images go to Google Gemini using your key. Follow-ups send recent conversation text to the text service.")
                        Text("AI requests include instructions and input. Custom commands can include the app name. Each AI step in a flow can send the previous result.")
                    }
                    MystCard {
                        Text("Other data and services", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("Guest mode skips sign-in. Mystx may still check its server and GitHub for updates, announcements and plan information.")
                        Text("Supabase handles accounts and community posts. Shared prompts and chat can be public with your name. UPI payment verification sends the plan, amount and transaction reference to Mystx or Supabase.")
                        Text("Unity Ads may use device and advertising identifiers, IP address and ad interactions for rewarded videos. Android notifications are required for local service and payment alerts.")
                        if (MystxMessagingService.available(context)) {
                            PrivacySwitch(prefs, PrefKeys.PUSH_UPDATES, false, "Firebase announcements",
                                "Allow Google Firebase to register this installation and subscribe to Mystx news and update alerts. Android notification permission is separate.") {
                                MystxMessagingService.syncPreference(context.applicationContext)
                            }
                        }
                        TextButton(onClick = { openNotificationSettings(context) }) {
                            Text("Manage Android notifications")
                        }
                        PrivacySwitch(prefs, PrefKeys.ACCOUNT_SUGGESTIONS, false, "Account email suggestions",
                            "Read email addresses Android makes visible to Mystx for local @mail suggestions. Contacts use a separate Android permission. Inserting one into a prompt sends it with the input.")
                        Text("Vault files are stored in private app storage. Use the Vault to delete them. If secure storage fails, new Vault saves stop and a new sign-in lasts only until the app process ends.")
                        Text("Clearing history removes local inputs and answers only. It does not delete provider records, your cloud account, posts, snippets or Vault items.")
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }
    if (disclosure) AccessibilityDisclosure(prefs, onDismiss = { disclosure = false }) {
        disclosure = false
        if (!systemOn) openAccessSettings(context)
    }
}
