package com.mystx.app.ui

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import com.mystx.app.model.AccessibilityPrivacy
import com.mystx.app.model.HistoryManager
import com.mystx.app.model.InstalledAppEntry
import com.mystx.app.model.MystxVaultStore
import com.mystx.app.model.PrefKeys
import com.mystx.app.model.WritingPreferences
import com.mystx.app.service.MystxMessagingService
import com.mystx.app.ui.components.MystCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun WritingSettings(prefs: SharedPreferences) {
    var style by remember {
        mutableStateOf(WritingPreferences.style(prefs) ?: WritingPreferences.styles.first())
    }
    MystCard {
        Text(
            "Writing & privacy",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
        Text(
            "Set the tone for Improve, Humanize and Reply. Your custom prompts take priority.",
            style = MaterialTheme.typography.bodySmall,
        )
        ModePicker("Default tone", style, WritingPreferences.styles) {
            style = it
            prefs.edit { putString(PrefKeys.WRITING_STYLE, it) }
        }
    }
    PrivacyControls(prefs, accessOnly = true)
}

@Composable
internal fun PrivacyControls(
    prefs: SharedPreferences,
    accessOnly: Boolean = false,
    sharingOnly: Boolean = false,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var appsOpen by remember { mutableStateOf(false) }
    var withdrawing by remember { mutableStateOf(false) }
    if (withdrawing)
        AlertDialog(
            onDismissRequest = { withdrawing = false },
            title = { Text("Withdraw Accessibility consent?") },
            text = { Text("Shortcuts will stop and Mystx will return to setup.") },
            confirmButton = {
                TextButton(onClick = { AccessibilityPrivacy.setConsent(prefs, false) }) {
                    Text("Withdraw", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { withdrawing = false }) { Text("Cancel") } },
        )
    var confirmClear by remember { mutableStateOf(false) }
    var clearMessage by remember { mutableStateOf("") }
    val revision = rememberPrivacyRevision(prefs)
    val blocked =
        remember(revision) { prefs.getStringSet(PrefKeys.EXCLUDED_APPS, emptySet()).orEmpty().size }
    val limited =
        remember(revision) {
            prefs.getStringSet(PrefKeys.SHORTCUTS_ONLY_APPS, emptySet()).orEmpty().size
        }
    var count by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(clearMessage) {
        count = withContext(Dispatchers.IO) { HistoryManager.getHistory(context).size }
    }
    if (!sharingOnly)
        MystCard {
            Text(
                "Access by app",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                "$blocked blocked by you · $limited shortcuts only",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                "Apps without a rule allow shortcuts and Lens unless automatically protected. Your tone choice never changes access.",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(onClick = { appsOpen = true }, modifier = Modifier.fillMaxWidth()) {
                Text("Manage apps and tone")
            }
            Spacer(Modifier.height(8.dp))
            PrivacySwitch(
                prefs,
                PrefKeys.OMNI_DOUBLE_SLASH_ENABLED,
                true,
                "Omni shortcut",
                "Type // or /omni in a supported text field to open the command palette.",
            )
            PrivacySwitch(
                prefs,
                PrefKeys.ALLOW_SCREEN_CONTEXT,
                false,
                "Include screen context",
                "Typed Reply and {screen_text} commands can send up to 4,000 characters of visible text from the same app. " +
                    "Keep off to use only the draft. Lens is a separate action you start.",
            )
        }
    if (!accessOnly)
        MystCard {
            Text("Where AI text can go", fontWeight = FontWeight.Bold)
            Text(rememberTextRoute() ?: "Checking settings…")
            TextButton(onClick = { withdrawing = true }) {
                Text("Withdraw Accessibility consent and return to setup")
            }
            Text(
                "Sharing and history",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            if (MystxMessagingService.available(context)) {
                PrivacySwitch(
                    prefs,
                    PrefKeys.PUSH_UPDATES,
                    false,
                    "Firebase announcements",
                    "Allow Google Firebase to register this installation and subscribe to Mystx news and update alerts. Android notification permission is separate.",
                ) {
                    MystxMessagingService.syncPreference(context.applicationContext)
                }
            }
            TextButton(onClick = { openNotificationSettings(context) }) {
                Text("Manage Android notifications")
            }
            PrivacySwitch(
                prefs,
                PrefKeys.ACCOUNT_SUGGESTIONS,
                false,
                "Account email suggestions",
                "Read email addresses Android makes visible to Mystx for local @mail suggestions. Contacts use a separate Android permission. Inserting one into a prompt sends it with the input.",
            )
            PrivacySwitch(
                prefs,
                PrefKeys.USAGE_REPORTS,
                false,
                "Share provider usage",
                "Send the provider name and key mode to Mystx after supported requests. Linked to your account when signed in. No message text.",
            )
            PrivacySwitch(
                prefs,
                PrefKeys.SAVE_HISTORY,
                true,
                "Save history on this device",
                "Keep up to 100 inputs and answers. Turning this off also stops reusing previous answers.",
            )
            count?.let {
                Text("$it saved on this device", style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { confirmClear = true }) {
                Text("Clear saved history", color = MaterialTheme.colorScheme.error)
            }
            if (clearMessage.isNotEmpty())
                Text(clearMessage, style = MaterialTheme.typography.bodySmall)
        }
    if (appsOpen) AppWritingDialog(prefs) { appsOpen = false }
    if (confirmClear)
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear saved history?") },
            text = { Text("This permanently removes saved inputs and answers from this device.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClear = false
                        scope.launch {
                            val cleared =
                                withContext(Dispatchers.IO) { HistoryManager.clear(context) }
                            if (cleared) count = 0
                            clearMessage =
                                if (cleared) "History cleared."
                                else "Could not clear history. Try again."
                        }
                    }
                ) {
                    Text("Clear")
                }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
}

@Composable
internal fun PrivacySwitch(
    prefs: SharedPreferences,
    key: String,
    default: Boolean,
    title: String,
    detail: String,
    onChanged: () -> Unit = {},
) {
    val revision = rememberPrivacyRevision(prefs)
    val enabled = remember(revision, key) { prefs.getBoolean(key, default) }
    Row(
        Modifier.fillMaxWidth().padding(top = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = androidx.compose.ui.graphics.Color(0xFF30D158), checkedThumbColor = androidx.compose.ui.graphics.Color.White),
            checked = enabled,
            onCheckedChange = {
                prefs.edit { putBoolean(key, it) }
                onChanged()
            },
        )
    }
}

@Composable
private fun ModePicker(
    label: String,
    value: String,
    choices: List<String>,
    onPick: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Box {
            TextButton(onClick = { open = true }) { Text("$value ▾") }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                choices.forEach { choice ->
                    DropdownMenuItem(
                        text = { Text(choice) },
                        onClick = {
                            open = false
                            onPick(choice)
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun AppWritingDialog(prefs: SharedPreferences, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<InstalledAppEntry>?>(null) }
    LaunchedEffect(context) {
        apps = withContext(Dispatchers.IO) { MystxVaultStore(context).getInstalledLaunchableApps() }
    }
    val choices = listOf(WritingPreferences.DEFAULT) + WritingPreferences.styles
    val accessChoices = AccessibilityPrivacy.AppAccess.entries
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Access by app") },
        text = {
            Column {
                Text(
                    "Shortcuts only excludes Lens and extra screen context. Block access stops all Mystx Accessibility features in the app. You can still share or select text yourself.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    label = { Text("Find an app") },
                    modifier = Modifier.fillMaxWidth(),
                )
                val matches =
                    apps
                        .orEmpty()
                        .distinctBy { it.packageName }
                        .filter {
                            it.appLabel.contains(query, ignoreCase = true) ||
                                it.packageName.contains(query, ignoreCase = true)
                        }
                if (apps == null) LinearProgressIndicator()
                else if (matches.isEmpty()) Text("No matching apps")
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(matches, key = { it.packageName }) { app ->
                        val pkg = app.packageName
                        val locked = AccessibilityPrivacy.protected(pkg, context.packageName)
                        var mode by
                            remember(pkg) {
                                mutableStateOf(AccessibilityPrivacy.appAccess(prefs, pkg))
                            }
                        var tone by
                            remember(pkg) {
                                mutableStateOf(
                                    prefs.getString(WritingPreferences.styleKey(pkg), null)
                                        ?: WritingPreferences.DEFAULT
                                )
                            }
                        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                            Text(app.appLabel, fontWeight = FontWeight.SemiBold)
                            Text(pkg, style = MaterialTheme.typography.labelSmall)
                            if (locked) {
                                Text(
                                    "Always blocked for protection",
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            } else {
                                ModePicker("Access", mode.label, accessChoices.map { it.label }) {
                                    label ->
                                    mode = accessChoices.first { it.label == label }
                                    AccessibilityPrivacy.setAppAccess(prefs, pkg, mode)
                                }
                            }
                            ModePicker("Tone", tone, choices) {
                                WritingPreferences.setTone(prefs, pkg, it)
                                tone = it
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}
