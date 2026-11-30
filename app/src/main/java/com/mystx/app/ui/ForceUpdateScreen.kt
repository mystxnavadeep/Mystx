package com.mystx.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mystx.app.BuildConfig
import com.mystx.app.manager.ForceUpdateManager
import com.mystx.app.manager.UpdatePolicy
import com.mystx.app.ui.components.MystCard
import com.mystx.app.ui.components.MystGradientButton
import com.mystx.app.ui.components.MystPill
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

@Composable
fun ForceUpdateScreen(policy: UpdatePolicy) {
    // Strictly block back press — older version cannot be used until updated!
    BackHandler(enabled = true) {}

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    var canInstall by remember { mutableStateOf(ForceUpdateManager.canInstallPackages(context)) }
    var isDownloading by remember { mutableStateOf(false) }
    var progressPct by remember { mutableIntStateOf(0) }
    var downloadedBytes by remember { mutableLongStateOf(0L) }
    var totalBytes by remember { mutableLongStateOf(0L) }
    var downloadedFile by remember { mutableStateOf<File?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canInstall = ForceUpdateManager.canInstallPackages(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.Center
    ) {
        MystPill(text = "MANDATORY UPDATE")
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "Update Mystx to Continue",
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "Your version (v${BuildConfig.VERSION_NAME}) is outdated. Update right inside the app to v${policy.latestVersionName} to keep using Mystx.",
            fontSize = 13.5.sp,
            lineHeight = 20.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(18.dp))

        MystCard {
            Text(
                text = "What's New in v${policy.latestVersionName}",
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = policy.changelog,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (isDownloading || progressPct > 0) {
            Spacer(modifier = Modifier.height(16.dp))
            MystCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (progressPct >= 100) "Ready to Install" else "Updating Mystx…",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "$progressPct%",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { (progressPct / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(6.dp))
                )
                if (totalBytes > 0L) {
                    Spacer(modifier = Modifier.height(6.dp))
                    val dlMb = String.format(Locale.US, "%.1f", downloadedBytes / 1048576.0)
                    val totMb = String.format(Locale.US, "%.1f", totalBytes / 1048576.0)
                    Text(
                        text = "$dlMb MB / $totMb MB",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (!errorMessage.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = errorMessage.orEmpty(),
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.error
            )
        }

        Spacer(modifier = Modifier.height(20.dp))

        val buttonLabel = when {
            !canInstall -> "1. Allow In-App Install Permission"
            isDownloading -> "Downloading Update ($progressPct%)…"
            downloadedFile != null -> "Install Update Now"
            else -> "Update Now"
        }

        MystGradientButton(
            text = buttonLabel,
            enabled = !isDownloading,
            onClick = {
                errorMessage = null
                if (!canInstall) {
                    ForceUpdateManager.openInstallUnknownAppsSettings(context)
                    return@MystGradientButton
                }
                val readyFile = downloadedFile
                if (readyFile != null && readyFile.exists()) {
                    ForceUpdateManager.launchApkInstaller(context, readyFile)
                    return@MystGradientButton
                }
                isDownloading = true
                progressPct = 0
                scope.launch {
                    val result = ForceUpdateManager.downloadApk(context, policy.apkUrl) { pct, dl, tot ->
                        scope.launch(Dispatchers.Main) {
                            progressPct = pct
                            downloadedBytes = dl
                            totalBytes = tot
                        }
                    }
                    withContext(Dispatchers.Main) {
                        isDownloading = false
                        result.onSuccess { file ->
                            downloadedFile = file
                            ForceUpdateManager.launchApkInstaller(context, file)
                        }.onFailure { err ->
                            errorMessage = err.message ?: "Update download failed. Please retry."
                        }
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
    }
}
