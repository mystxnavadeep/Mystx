package com.mystx.app.ui

import com.mystx.app.model.checkServiceEnabled
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mystx.app.R
import com.mystx.app.ui.components.MystDialog
import com.mystx.app.ui.components.MystDivider
import com.mystx.app.ui.components.MystTonalButton

internal fun openAccessibilitySettings(context: Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        .onFailure { Toast.makeText(context, R.string.accessibility_manual, Toast.LENGTH_LONG).show() }
}

@Composable
internal fun RestrictedSettingsHelp(onRetry: () -> Unit) {
    val context = LocalContext.current
    var offerRetry by rememberSaveable { mutableStateOf(false) }
    val appInfo = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // Returning from App info does not tell us whether Android lifted the restriction.
        offerRetry = !checkServiceEnabled(context)
    }
    Spacer(Modifier.height(12.dp))
    MystDivider()
    Spacer(Modifier.height(10.dp))
    Text(stringResource(R.string.restricted_setting_title), style = MaterialTheme.typography.titleSmall)
    Spacer(Modifier.height(4.dp))
    Text(stringResource(R.string.restricted_setting_help), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(8.dp))
    MystTonalButton(
        text = stringResource(R.string.open_app_info),
        modifier = Modifier.fillMaxWidth(),
        onClick = {
            val uri = Uri.fromParts("package", context.packageName, null)
            runCatching { appInfo.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)) }
                .onFailure { Toast.makeText(context, R.string.app_info_manual, Toast.LENGTH_LONG).show() }
        }
    )
    if (offerRetry) {
        MystDialog(
            title = stringResource(R.string.retry_accessibility_title),
            message = stringResource(R.string.retry_accessibility_help, stringResource(R.string.accessibility_service_label)),
            confirmLabel = stringResource(R.string.open_accessibility_settings),
            dismissLabel = stringResource(R.string.commands_cancel),
            onConfirm = {
                offerRetry = false
                onRetry()
            },
            onDismissRequest = { offerRetry = false }
        )
    }
}
