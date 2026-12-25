package com.mystx.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.mystx.app.MystxApp
import com.mystx.app.R
import com.mystx.app.model.AccessState
import com.mystx.app.model.AccessStep
import com.mystx.app.model.AccessibilityPrivacy
import com.mystx.app.model.PrefKeys
import com.mystx.app.ui.components.Blue
import com.mystx.app.ui.components.Mint
import com.mystx.app.ui.components.MystCard
import com.mystx.app.ui.components.Orange
import com.mystx.app.ui.components.Tile

/** The gate is outside onboarding and navigation, including for share and PDF intents. */
@Composable
internal fun ComponentActivity.RequireMystxAccess(content: @Composable () -> Unit) {
    val access = remember(this) { (application as MystxApp).requiredAccess.also { it.refresh() } }
    val state by access.state.collectAsState()
    LifecycleResumeEffect(access) {
        access.refresh()
        onPauseOrDispose {}
    }
    val holder = rememberSaveableStateHolder()
    val missing = state.missing
    if (missing == null) {
        holder.SaveableStateProvider("content", content)
    } else {
        BackHandler { finish() }
        key(missing, state.agreed) {
            RequiredAccessScreen(
                state,
                missing,
                onCheck = { access.refresh() },
                onClose = { finish() },
            )
        }
    }
}

@Composable
private fun RequiredAccessScreen(
    state: AccessState,
    step: AccessStep,
    onCheck: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    val title =
        when (step) {
            AccessStep.ACCESSIBILITY ->
                if (state.agreed) R.string.setup_restore_accessibility
                else R.string.accessibility_disclosure_title
            AccessStep.NOTIFICATIONS -> R.string.setup_notifications
            AccessStep.BATTERY -> R.string.setup_battery
        }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 520.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.setup_title),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    TextButton(onClick = onClose) { Text(stringResource(R.string.setup_close)) }
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.setup_progress, 3 - state.remaining),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelLarge,
                    )
                    val progress =
                        androidx.compose.animation.core.animateFloatAsState(
                            (3 - state.remaining) / 3f,
                            label = "Access progress",
                        )
                    LinearProgressIndicator(
                        progress = { progress.value },
                        color = Blue,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                        drawStopIndicator = {},
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                MystCard {
                    AccessStep.entries.forEachIndexed { index, item ->
                        val ready =
                            when (item) {
                                AccessStep.ACCESSIBILITY -> state.agreed && state.serviceEnabled
                                AccessStep.NOTIFICATIONS -> state.notifications
                                AccessStep.BATTERY -> state.batteryExempt
                            }
                        val (symbol, tint, name) =
                            when (item) {
                                AccessStep.ACCESSIBILITY ->
                                    Triple(
                                        Icons.Outlined.AccessibilityNew,
                                        Blue,
                                        R.string.setup_access_label,
                                    )
                                AccessStep.NOTIFICATIONS ->
                                    Triple(
                                        Icons.Outlined.Notifications,
                                        Orange,
                                        R.string.setup_notifications_label,
                                    )
                                AccessStep.BATTERY ->
                                    Triple(
                                        Icons.Outlined.BatterySaver,
                                        Mint,
                                        R.string.setup_battery_label,
                                    )
                            }
                        if (index > 0)
                            HorizontalDivider(
                                Modifier.padding(start = 48.dp),
                                color = MaterialTheme.colorScheme.outlineVariant,
                            )
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Tile(symbol, tint)
                            Text(
                                stringResource(name),
                                Modifier.weight(1f),
                                fontWeight =
                                    if (item == step) FontWeight.Bold else FontWeight.Medium,
                            )
                            Icon(
                                if (ready) Icons.Default.CheckCircle
                                else Icons.Outlined.RadioButtonUnchecked,
                                stringResource(
                                    if (ready) R.string.setup_ready else R.string.setup_needed
                                ),
                                tint =
                                    when {
                                        ready -> Mint
                                        item == step -> MaterialTheme.colorScheme.primary
                                        else -> MaterialTheme.colorScheme.outline
                                    },
                            )
                        }
                    }
                }
                MystCard {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            stringResource(title),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() },
                        )
                        when (step) {
                            AccessStep.ACCESSIBILITY -> {
                                val route = rememberTextRoute()
                                AccessibilityDetails(route)
                                if (!state.serviceEnabled) {
                                    Text(
                                        stringResource(
                                            R.string.setup_service_steps,
                                            stringResource(R.string.accessibility_service_label),
                                        )
                                    )
                                }
                                if (
                                    !state.serviceEnabled && android.os.Build.VERSION.SDK_INT >= 31
                                ) {
                                    RestrictedSettingsHelp { openAccessSettings(context) }
                                }
                                SetupButton(
                                    enabled = route != null,
                                    onClick = {
                                        if (!state.agreed)
                                            AccessibilityPrivacy.setConsent(prefs, true)
                                        if (!state.serviceEnabled) openAccessSettings(context)
                                        onCheck()
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        stringResource(
                                            when {
                                                state.agreed -> R.string.setup_open_accessibility
                                                state.serviceEnabled ->
                                                    R.string.accessibility_disclosure_agree
                                                else -> R.string.setup_agree_and_open
                                            }
                                        )
                                    )
                                }
                            }
                            AccessStep.NOTIFICATIONS -> NotificationStep(prefs, onCheck)
                            AccessStep.BATTERY -> {
                                Text(stringResource(R.string.setup_battery_why))
                                Text(
                                    stringResource(
                                        R.string.setup_battery_steps,
                                        stringResource(R.string.app_name),
                                    )
                                )
                                SetupButton(
                                    onClick = { openBatteryUnrestrictedSettings(context) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(stringResource(R.string.setup_open_battery))
                                }
                            }
                        }
                    }
                }
                Text(
                    stringResource(
                        if (state.remaining == 1) R.string.setup_resume else R.string.setup_all
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state.agreed) {
                    TextButton(onClick = { AccessibilityPrivacy.setConsent(prefs, false) }) {
                        Text(stringResource(R.string.setup_withdraw))
                    }
                }
            }
        }
    }
}

@Composable
private fun SetupButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(containerColor = Blue, contentColor = Color.White),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
        content = content,
    )
}

internal enum class NotificationAction { AUTO_PROMPT, ASK_AGAIN, SETTINGS }

internal fun notificationAction(
    sdk: Int, granted: Boolean, requested: Boolean, showRationale: Boolean
): NotificationAction = when {
    sdk < 33 || granted -> NotificationAction.SETTINGS
    !requested -> NotificationAction.AUTO_PROMPT
    showRationale -> NotificationAction.ASK_AGAIN
    else -> NotificationAction.SETTINGS
}

@Composable
private fun NotificationStep(prefs: SharedPreferences, onCheck: () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    fun currentAction(): NotificationAction {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return NotificationAction.SETTINGS
        val permission = Manifest.permission.POST_NOTIFICATIONS
        return notificationAction(
            Build.VERSION.SDK_INT,
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED,
            prefs.getBoolean(PrefKeys.NOTIFICATIONS_REQUESTED, false),
            activity?.shouldShowRequestPermissionRationale(permission) == true,
        )
    }

    var action by remember { mutableStateOf(currentAction()) }
    var pending by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        pending = false
        action = currentAction()
        onCheck()
    }
    fun request() {
        if (pending || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        pending = true
        prefs.edit { putBoolean(PrefKeys.NOTIFICATIONS_REQUESTED, true) }
        runCatching { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }
            .onFailure {
                pending = false
                action = NotificationAction.SETTINGS
            }
    }

    // Only the first visit may open Android's prompt automatically. A denial requires a tap.
    LifecycleResumeEffect(Unit) {
        action = currentAction()
        if (action == NotificationAction.AUTO_PROMPT) request()
        onPauseOrDispose {}
    }
    val settings = action == NotificationAction.SETTINGS
    Text(stringResource(R.string.setup_notifications_why))
    if (settings) {
        Text(stringResource(R.string.setup_notifications_steps, stringResource(R.string.app_name)))
    }
    SetupButton(
        onClick = { if (settings) openNotificationSettings(context) else request() },
        enabled = !pending,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(stringResource(if (settings) R.string.setup_open_notifications else R.string.setup_allow_notifications))
    }
}

internal fun openNotificationSettings(context: Context) {
    val intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        } else null
    openAndroidSettings(context, intent)
}

internal fun openBatteryUnrestrictedSettings(context: Context) {
    openAndroidSettings(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
}

private fun openAndroidSettings(context: Context, intent: Intent?) {
    if (intent != null && runCatching { context.startActivity(intent) }.isSuccess) return
    runCatching {
            context.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null),
                )
            )
        }
        .onFailure { Toast.makeText(context, R.string.setup_no_settings, Toast.LENGTH_LONG).show() }
}
