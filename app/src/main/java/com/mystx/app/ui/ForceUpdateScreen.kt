package com.mystx.app.ui

import android.widget.ImageView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mystx.app.BuildConfig
import com.mystx.app.R
import com.mystx.app.manager.ForceUpdateManager
import com.mystx.app.manager.UpdatePolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Clean, minimalist Apple-style Mandatory In-App Update Screen for Mystx.
 * - Left-aligned Mystx app icon, bold editorial headline, clean description & changelog.
 * - Bottom pill "Update now" button that smoothly morphs into a live 0%-100% download bar
 *   and immediately launches Android's in-place installer upon completion.
 */
@Composable
fun ForceUpdateScreen(
    policy: UpdatePolicy,
    onDismissOptional: (() -> Unit)? = null
) {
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

    val bgColor = MaterialTheme.colorScheme.background
    val blobColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.06f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgColor)
    ) {
        // Subtle soft organic accent curve in the top-right (matching reference aesthetic)
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                color = blobColor,
                radius = size.width * 0.58f,
                center = Offset(size.width * 0.92f, size.height * 0.14f)
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 28.dp, vertical = 20.dp)
        ) {
            // Top bar: Close icon ONLY if update is optional (hidden when mandatory!)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (!policy.forceUpdate && onDismissOptional != null) {
                    IconButton(onClick = onDismissOptional) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.weight(0.55f))

            // Rounded App Icon
            Surface(
                shape = RoundedCornerShape(18.dp),
                shadowElevation = 6.dp,
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.size(64.dp)
            ) {
                AndroidView(
                    factory = { ctx ->
                        ImageView(ctx).apply {
                            setImageResource(R.mipmap.ic_launcher)
                            scaleType = ImageView.ScaleType.CENTER_CROP
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }

            Spacer(modifier = Modifier.height(24.dp))

            // Bold Left-Aligned Headline (matches reference layout)
            Text(
                text = "Update your\nMystx app to the\nlatest version",
                fontSize = 28.sp,
                lineHeight = 35.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.6).sp,
                color = MaterialTheme.colorScheme.onBackground
            )

            Spacer(modifier = Modifier.height(14.dp))

            // Clean Body Subtitle
            Text(
                text = "A brand new version of Mystx (v${policy.latestVersionName}) is available. Please update your app from v${BuildConfig.VERSION_NAME} to continue using all features.",
                fontSize = 14.5.sp,
                lineHeight = 22.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (policy.changelog.isNotBlank()) {
                Spacer(modifier = Modifier.height(16.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = "What's new",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = policy.changelog,
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (!errorMessage.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = errorMessage.orEmpty(),
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Spacer(modifier = Modifier.weight(1f))

            // Bottom Action Area: Pill "Update now" -> Morphs into Live Update Bar -> Finishes Update
            AnimatedContent(
                targetState = isDownloading || isFinishing,
                label = "update_action_state"
            ) { activeProgress ->
                if (activeProgress) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (isFinishing || progressPct >= 100) {
                                    "Finishing update…"
                                } else {
                                    "Downloading update…"
                                },
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Text(
                                text = "$progressPct%",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        LinearProgressIndicator(
                            progress = { (progressPct / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(10.dp)
                                .clip(RoundedCornerShape(10.dp)),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                        if (totalBytes > 0L) {
                            Spacer(modifier = Modifier.height(8.dp))
                            val dlMb = String.format(Locale.US, "%.1f", downloadedBytes / 1048576.0)
                            val totMb = String.format(Locale.US, "%.1f", totalBytes / 1048576.0)
                            Text(
                                text = "$dlMb MB of $totMb MB",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    val label = when {
                        !canInstall -> "Allow install & update"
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
                                if (!ForceUpdateManager.launchApkInstaller(context, ready)) {
                                    errorMessage = "Could not open package installer. Allow install permission or retry."
                                }
                                return@Button
                            }
                            isDownloading = true
                            isFinishing = false
                            progressPct = 0
                            scope.launch {
                                val res = ForceUpdateManager.downloadApk(context, policy.apkUrl) { pct, dl, tot ->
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
                                        if (!ForceUpdateManager.launchApkInstaller(context, file)) {
                                            errorMessage = "Could not open package installer. Tap Finish update now to retry."
                                        }
                                        // If user returns without tapping Install, reveal "Finish update now" button
                                        isFinishing = false
                                    }.onFailure { err ->
                                        errorMessage = err.message ?: "Download failed. Please tap Update now to retry."
                                    }
                                }
                            }
                        },
                        shape = RoundedCornerShape(28.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = Color.White
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp)
                            .padding(bottom = 2.dp)
                    ) {
                        Text(
                            text = label,
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
        }
    }
}
