package com.mystx.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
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
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mystx.app.manager.ForceUpdateManager
import com.mystx.app.manager.UpdatePolicy
import com.mystx.app.ui.components.*
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun UpdateLayout(
    versionName: String,
    changelog: String,
    required: Boolean,
    actions: @Composable ColumnScope.() -> Unit,
) {
    val version = versionName.trim().let { if (it.firstOrNull()?.isDigit() == true) "v$it" else it }
    Box(
        Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = 500.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AuroraIcon(gift = false)
            Spacer(Modifier.height(18.dp))
            Text(
                "Update Mystx",
                color = MaterialTheme.colorScheme.onBackground,
                fontWeight = FontWeight.Bold,
                fontSize = 32.sp,
                lineHeight = 38.sp,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                if (required) "Update to $version to continue"
                else "A new version is available · $version",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))
            val notes =
                remember(changelog) {
                    changelog
                        .lines()
                        .map { it.trim().trimStart('-', '*', '•', ' ') }
                        .filter { it.isNotBlank() }
                }
            if (notes.isNotEmpty()) {
                Column(Modifier.fillMaxWidth()) {
                    SectionLabel("What’s new")
                    Group {
                        notes.forEachIndexed { index, note ->
                            if (index > 0)
                                HorizontalDivider(
                                    Modifier.padding(start = 62.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                )
                            Row(
                                Modifier.fillMaxWidth().padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Tile(
                                    if (index == 0) Icons.Default.Bolt
                                    else Icons.Default.FindInPage,
                                    if (index % 2 == 0) Blue else Mint,
                                )
                                Text(note, Modifier.weight(1f))
                            }
                        }
                    }
                }
            }

            actions()
        }
    }
}

@Composable
fun ForceUpdateScreen(policy: UpdatePolicy, onDismissOptional: (() -> Unit)? = null) {
    // Hard-block Back press when forceUpdate is enabled
    BackHandler(enabled = policy.forceUpdate) {}

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    var canInstall by remember { mutableStateOf(ForceUpdateManager.canInstallPackages(context)) }
    var isDownloading by remember { mutableStateOf(false) }
    var isFinishing by remember { mutableStateOf(false) }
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

    UpdateLayout(policy.latestVersionName, policy.changelog, policy.forceUpdate) {
        if (!errorMessage.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = errorMessage.orEmpty(),
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.error,
            )
        }

        Spacer(Modifier.height(28.dp))
        AnimatedContent(
            targetState = isDownloading || isFinishing,
            label = "update_action_state",
        ) { activeProgress ->
            if (activeProgress) {
                Column(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            modifier = Modifier.weight(1f),
                            text =
                                if (isFinishing || progressPct >= 100) {
                                    "Finishing update…"
                                } else {
                                    "Downloading update…"
                                },
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        Text(
                            text = "$progressPct%",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    LinearProgressIndicator(
                        progress = { (progressPct / 100f).coerceIn(0f, 1f) },
                        modifier =
                            Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(10.dp)),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    )
                    if (totalBytes > 0L) {
                        Spacer(modifier = Modifier.height(8.dp))
                        val dlMb = String.format(Locale.US, "%.1f", downloadedBytes / 1048576.0)
                        val totMb = String.format(Locale.US, "%.1f", totalBytes / 1048576.0)
                        Text(
                            text = "$dlMb MB of $totMb MB",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                val label =
                    when {
                        !canInstall -> "Allow Install & Update"
                        downloadedFile != null -> "Finish update now"
                        else -> "Update now"
                    }
                Button(
                    onClick = {
                        errorMessage = null
                        if (!canInstall) {
                            ForceUpdateManager.openInstallUnknownAppsSettings(context)
                            return@Button
                        }
                        val ready = downloadedFile
                        if (ready != null && ready.exists()) {
                            ForceUpdateManager.launchApkInstaller(context, ready)
                            return@Button
                        }
                        isDownloading = true
                        isFinishing = false
                        progressPct = 0
                        scope.launch {
                            val res =
                                ForceUpdateManager.downloadApk(context, policy.apkUrl) {
                                    pct,
                                    dl,
                                    tot ->
                                    scope.launch(Dispatchers.Main) {
                                        progressPct = pct
                                        downloadedBytes = dl
                                        totalBytes = tot
                                    }
                                }
                            withContext(Dispatchers.Main) {
                                isDownloading = false
                                res.onSuccess { file ->
                                        downloadedFile = file
                                        progressPct = 100
                                        isFinishing = true
                                        ForceUpdateManager.launchApkInstaller(context, file)
                                        // If user returns without tapping Install, reveal
                                        // "Finish update now" button
                                        isFinishing = false
                                    }
                                    .onFailure { err ->
                                        errorMessage =
                                            err.message
                                                ?: "Download failed. Please tap Update now to retry."
                                    }
                            }
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = Blue,
                            contentColor = Color.White,
                        ),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(bottom = 2.dp),
                ) {
                    Text(text = label, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        if (!policy.forceUpdate && onDismissOptional != null && !isDownloading && !isFinishing) {
            TextButton(onClick = onDismissOptional) {
                Text("Later", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
