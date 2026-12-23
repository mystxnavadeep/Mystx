package com.mystx.app.ui.billing

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import com.mystx.app.BuildConfig
import com.mystx.app.MainActivity
import com.mystx.app.api.MystxCloudClient
import com.mystx.app.manager.AccessGateManager
import com.mystx.app.ui.RequireMystxAccess
import com.mystx.app.ui.components.*
import com.mystx.app.ui.components.MystGradientButton
import com.mystx.app.ui.theme.MystxTheme
import com.unity3d.ads.IUnityAdsInitializationListener
import com.unity3d.ads.IUnityAdsLoadListener
import com.unity3d.ads.IUnityAdsShowListener
import com.unity3d.ads.UnityAds
import com.unity3d.ads.UnityAdsShowOptions
import kotlinx.coroutines.flow.asStateFlow

/** Local UI state survives configuration changes; no reward is invented after process death. */
internal data class AdUnlockState(
    val busy: Boolean = false,
    val message: String? = null,
    val error: Boolean = false,
    val rewardGranted: Boolean = false,
)

internal class RewardedAdViewModel : androidx.lifecycle.ViewModel() {
    val attempts = RewardAttemptGuard()
    private val mutableState = kotlinx.coroutines.flow.MutableStateFlow(AdUnlockState())
    val state = mutableState.asStateFlow()

    fun update(value: AdUnlockState) {
        mutableState.value = value
    }

    fun fail(attempt: Long, message: String) {
        if (attempts.fail(attempt)) update(AdUnlockState(message = message, error = true))
    }

    fun cancel() {
        attempts.cancel()
        update(AdUnlockState())
    }

    override fun onCleared() {
        attempts.cancel()
    }
}

/**
 * Explicit rewarded-ad prompt for free users. A matching completed attempt grants one six-hour
 * feature pass, not hosted AI credits. Server-side reward verification is not part of this client.
 */
class AdUnlockActivity : ComponentActivity() {
    private lateinit var rewarded: RewardedAdViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        rewarded = androidx.lifecycle.ViewModelProvider(this)[RewardedAdViewModel::class.java]
        if (closeForPro()) return

        // Initialize/load the SDK only after an eligible user explicitly chooses Watch Video.
        setContent {
            val state by rewarded.state.collectAsState()
            LaunchedEffect(state.rewardGranted) { if (state.rewardGranted) finish() }
            MystxTheme {
                RequireMystxAccess {
                    AdUnlockContent(
                        state = state,
                        onWatchAd = { initLoadAndShowUnityRewarded() },
                        onGoPro = {
                            rewarded.cancel()
                            try {
                                val intent =
                                    Intent(this, MainActivity::class.java).apply {
                                        putExtra(EXTRA_OPEN_PRO, true)
                                        addFlags(
                                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                                Intent.FLAG_ACTIVITY_CLEAR_TOP
                                        )
                                    }
                                startActivity(intent)
                                finish()
                            } catch (_: Exception) {
                                rewarded.update(
                                    AdUnlockState(
                                        message =
                                            "Could not open Mystx Pro. Please open Mystx from your launcher.",
                                        error = true,
                                    )
                                )
                            }
                        },
                        onDismiss = {
                            rewarded.cancel()
                            finish()
                        },
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::rewarded.isInitialized && !isFinishing) closeForPro()
    }

    override fun onDestroy() {
        if (::rewarded.isInitialized && isFinishing) rewarded.cancel()
        super.onDestroy()
    }

    private fun closeForPro(): Boolean {
        val access = AccessGateManager.snapshot(applicationContext).statusNow()
        if (!access.isPro && !access.requiresProVerification) return false
        rewarded.cancel()
        if (access.requiresProVerification) AccessGateManager.launchUnlockPrompt(applicationContext)
        if (!isFinishing && !isDestroyed) finish()
        return true
    }

    private fun canPresent(attempt: Long, placement: String): Boolean {
        if (!rewarded.attempts.isCurrent(attempt, placement)) return false
        if (closeForPro()) return false
        if (isFinishing || isDestroyed) {
            rewarded.fail(attempt, "Ad loading was interrupted. Please try again.")
            return false
        }
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            rewarded.fail(
                attempt,
                "Ad loading was interrupted. Please try again when Mystx is open.",
            )
            return false
        }
        return true
    }

    private fun initLoadAndShowUnityRewarded() {
        if (isFinishing || isDestroyed) return
        if (closeForPro()) return
        val placement = BuildConfig.UNITY_REWARDED_PLACEMENT
        if (placement.isBlank() || BuildConfig.UNITY_GAME_ID.isBlank()) {
            rewarded.update(
                AdUnlockState(
                    message = "Video ads are not configured. Please try again later.",
                    error = true,
                )
            )
            return
        }
        val attempt = rewarded.attempts.begin(placement) ?: return
        rewarded.update(AdUnlockState(busy = true, message = "Loading short video ad..."))

        val loadAndShow = {
            if (
                canPresent(attempt, placement) && rewarded.attempts.markLoading(attempt, placement)
            ) {
                try {
                    UnityAds.load(
                        placement,
                        object : IUnityAdsLoadListener {
                            override fun onUnityAdsAdLoaded(id: String?) {
                                runOnUiThread {
                                    if (id != placement) {
                                        rewarded.fail(
                                            attempt,
                                            "Unexpected ad response. Please try again.",
                                        )
                                    } else if (canPresent(attempt, placement)) {
                                        showUnityRewarded(attempt, placement)
                                    }
                                }
                            }

                            override fun onUnityAdsFailedToLoad(
                                id: String?,
                                error: UnityAds.UnityAdsLoadError?,
                                message: String?,
                            ) {
                                runOnUiThread {
                                    rewarded.fail(
                                        attempt,
                                        "No video is available right now. Please try again later or Go Pro.",
                                    )
                                }
                            }
                        },
                    )
                } catch (_: Exception) {
                    rewarded.fail(
                        attempt,
                        "Ad service is unavailable. Please try again later or Go Pro.",
                    )
                }
            }
        }

        try {
            if (UnityAds.isInitialized) {
                loadAndShow()
            } else {
                UnityAds.initialize(
                    applicationContext,
                    BuildConfig.UNITY_GAME_ID,
                    BuildConfig.UNITY_TEST_MODE,
                    object : IUnityAdsInitializationListener {
                        override fun onInitializationComplete() {
                            runOnUiThread { loadAndShow() }
                        }

                        override fun onInitializationFailed(
                            error: UnityAds.UnityAdsInitializationError?,
                            message: String?,
                        ) {
                            runOnUiThread {
                                rewarded.fail(
                                    attempt,
                                    "Could not start video ads. Check your connection and try again.",
                                )
                            }
                        }
                    },
                )
            }
        } catch (_: Exception) {
            rewarded.fail(attempt, "Ad service is unavailable. Please try again later or Go Pro.")
        }
    }

    private fun showUnityRewarded(attempt: Long, placement: String) {
        if (!canPresent(attempt, placement) || !rewarded.attempts.markShowing(attempt, placement))
            return
        rewarded.update(
            AdUnlockState(busy = true, message = "Complete the video to unlock six hours.")
        )
        try {
            UnityAds.show(
                this,
                placement,
                UnityAdsShowOptions(),
                object : IUnityAdsShowListener {
                    override fun onUnityAdsShowFailure(
                        id: String?,
                        error: UnityAds.UnityAdsShowError?,
                        message: String?,
                    ) {
                        runOnUiThread {
                            rewarded.fail(attempt, "The video could not play. Please try again.")
                        }
                    }

                    override fun onUnityAdsShowStart(id: String?) {}

                    override fun onUnityAdsShowClick(id: String?) {}

                    override fun onUnityAdsShowComplete(
                        id: String?,
                        state: UnityAds.UnityAdsShowCompletionState?,
                    ) {
                        runOnUiThread {
                            if ((isFinishing || isDestroyed) && !isChangingConfigurations) {
                                rewarded.attempts.fail(attempt)
                                return@runOnUiThread
                            }
                            when (
                                rewarded.attempts.complete(
                                    attempt,
                                    id,
                                    state == UnityAds.UnityAdsShowCompletionState.COMPLETED,
                                )
                            ) {
                                RewardAttemptGuard.Completion.REWARDED -> {
                                    val access =
                                        AccessGateManager.snapshot(applicationContext).statusNow()
                                    if (access.requiresProVerification) {
                                        AccessGateManager.launchUnlockPrompt(applicationContext)
                                    } else if (!access.isPro) {
                                        AccessGateManager.grantAdPass(applicationContext)
                                    }
                                    rewarded.update(AdUnlockState(rewardGranted = true))
                                }
                                RewardAttemptGuard.Completion.SKIPPED ->
                                    rewarded.update(
                                        AdUnlockState(
                                            message =
                                                "Watch the full video to unlock six hours. No pass was granted.",
                                            error = true,
                                        )
                                    )
                                RewardAttemptGuard.Completion.IGNORED -> {
                                    // A stale callback must not cancel a newer attempt. An
                                    // unexpected response for this attempt leaves no reward.
                                    if (rewarded.attempts.isCurrent(attempt, placement)) {
                                        rewarded.fail(
                                            attempt,
                                            "Unexpected ad response. No pass was granted. Please try again.",
                                        )
                                    }
                                }
                            }
                        }
                    }
                },
            )
        } catch (_: Exception) {
            rewarded.fail(attempt, "Unable to open the video. Please try again or Go Pro.")
        }
    }

    companion object {
        const val EXTRA_OPEN_PRO = "extra_open_pro"
    }
}

@Composable
internal fun AdUnlockContent(
    state: AdUnlockState,
    onWatchAd: () -> Unit,
    onGoPro: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val appConfig = remember(context) { MystxCloudClient.getCachedAppConfig(context) }
    val isLoading = state.busy
    val statusMessage = state.message
    val isError = state.error

    DetailSheet(title = "", close = onDismiss, canDismiss = !isLoading) {
        Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(13.dp),
        ) {
            AuroraIcon(gift = true)
            Text(
                "Unlock 6 Hours\nof AI",
                fontSize = 32.sp,
                lineHeight = 37.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
            Text(
                "Watch one short video ad to use AI commands for 6 hours with your own key.",
                Modifier.widthIn(max = 300.dp),
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            statusMessage?.let {
                Text(
                    it,
                    textAlign = TextAlign.Center,
                    color =
                        if (isError) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.primary,
                )
            }
            if (isLoading) CircularProgressIndicator(Modifier.size(30.dp))
            else {
                MystGradientButton("Watch Video", onWatchAd, Modifier.fillMaxWidth())
                OutlinedButton(
                    onGoPro,
                    Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Text(
                        "Go Pro ₹${appConfig.proMonthlyInr}/mo",
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            TextButton(onClick = onDismiss) {
                Text(
                    if (isLoading) "Cancel" else "Not now",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
