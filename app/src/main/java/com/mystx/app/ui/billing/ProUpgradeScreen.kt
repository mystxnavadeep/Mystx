package com.mystx.app.ui.billing

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mystx.app.api.MystxCloudClient
import com.mystx.app.manager.AuthManager
import com.mystx.app.ui.components.*
import com.mystx.app.ui.components.MystCard
import com.mystx.app.ui.components.MystDivider
import com.mystx.app.ui.components.MystGradientButton
import com.mystx.app.ui.components.MystPill
import com.mystx.app.ui.components.MystTextField
import com.mystx.app.ui.components.MystTonalButton
import kotlinx.coroutines.launch

private const val MYSTX_UPI_ID = "peedavan630-1@okaxis"
private const val MYSTX_UPI_NAME = "Mystx"
private const val PLAN_MONTHLY = "monthly"
private const val PLAN_YEARLY = "6months"

private data class ThermalReceiptState(
    val title: String,
    val subtitle: String,
    val receiptNo: String,
    val amountInr: Int,
    val statusLabel: String,
    val userEmail: String,
)

@Composable
fun ProUpgradeScreen(onBack: () -> Unit, onRequireSignIn: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var account by remember { mutableStateOf(AuthManager.currentUser(context)) }
    var liveCfg by remember { mutableStateOf(MystxCloudClient.getCachedAppConfig(context)) }
    val liveUpiId = liveCfg.donateUpi
    var selectedPlan by
        androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(PLAN_YEARLY) }
    var utrInput by remember { mutableStateOf("") }
    var isSubmitting by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    var receiptState by remember { mutableStateOf<ThermalReceiptState?>(null) }

    LaunchedEffect(Unit) {
        liveCfg = MystxCloudClient.fetchLiveAppConfig(context)
        if (account != null) {
            AuthManager.fetchUserProfile(context).onSuccess { refreshed -> account = refreshed }
        }
    }

    val isYearly = selectedPlan == PLAN_YEARLY
    val amountInt =
        if (selectedPlan == "6months" || selectedPlan == "yearly") liveCfg.proSixMonthInr
        else liveCfg.proMonthlyInr
    val amountText = String.format(java.util.Locale.US, "%.2f", amountInt.toDouble())

    Column(
        modifier =
            Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(top = 0.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        val isPro = account?.isProActive == true
        TextButton(onClick = onBack, contentPadding = PaddingValues(0.dp)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
            Text("  Mystx Pro")
        }
        Column {
            Text(
                if (isPro) "Pro is active" else "Go Pro",
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 36.sp,
                lineHeight = 42.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                "${liveCfg.dailyAiLimit} AI requests every day",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box(
            Modifier.fillMaxWidth()
                .heightIn(min = 118.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(
                    Brush.linearGradient(
                        listOf(
                            Color(0xFF00868E),
                            Color(0xFF0065A2),
                            Color(0xFF1525A2),
                            Color(0xFF111564),
                        )
                    )
                ),
            contentAlignment = Alignment.CenterStart,
        ) {
            Canvas(Modifier.matchParentSize()) {
                val glow = androidx.compose.ui.geometry.Offset(size.width * .86f, size.height * .3f)
                drawCircle(
                    Brush.radialGradient(
                        listOf(Color(0x8068AEFF), Color.Transparent),
                        glow,
                        size.width * .3f,
                    ),
                    size.width * .3f,
                    glow,
                )
                drawOval(
                    Brush.linearGradient(
                        listOf(Color(0x8881FDF3), Color.Transparent, Color(0x88C2D8FF))
                    ),
                    topLeft =
                        androidx.compose.ui.geometry.Offset(-size.width * .09f, size.height * .05f),
                    size =
                        androidx.compose.ui.geometry.Size(size.width * 1.18f, size.height * 1.02f),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.dp.toPx()),
                )
            }
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.AutoAwesome, null, tint = Color.White)
                    Text(
                        "  Mystx AI included",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Text("No ads. No API key needed for text.", color = Color.White.copy(alpha = .92f))
                if (isPro) Text("Plan · ${account?.plan.orEmpty()}", color = Color.White)
            }
        }
        if (!isPro) {
            TextButton(
                onClick = { com.mystx.app.manager.AccessGateManager.launchUnlockPrompt(context) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Default.CardGiftcard, null)
                Text("  Watch ad for 6 free hours")
            }
        }
        // Side-by-side plan selector
        Row(
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PlanOptionCard(
                title = "6 Months",
                price = "₹${liveCfg.proSixMonthInr}",
                cadence = "for 6 months",
                subtitle = "${liveCfg.dailyAiLimit} AI/day",
                badge =
                    if (6 * liveCfg.proMonthlyInr > liveCfg.proSixMonthInr)
                        "Save ₹${6 * liveCfg.proMonthlyInr - liveCfg.proSixMonthInr}"
                    else null,
                selected = isYearly,
                onClick = { selectedPlan = PLAN_YEARLY },
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            PlanOptionCard(
                title = "Monthly",
                price = "₹${liveCfg.proMonthlyInr}",
                cadence = "per month",
                subtitle = "${liveCfg.dailyAiLimit} AI/day",
                badge = null,
                selected = !isYearly,
                onClick = { selectedPlan = PLAN_MONTHLY },
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
        }

        Column {
            SectionLabel("Included in Pro")
            Group {
                listOf(
                        "${liveCfg.dailyAiLimit} built-in text requests daily",
                        "Zero ads",
                        "Super Lens and Community",
                        "Custom commands and flows",
                    )
                    .forEachIndexed { index, perk ->
                        if (index > 0)
                            HorizontalDivider(
                                Modifier.padding(start = 46.dp),
                                color = MaterialTheme.colorScheme.outlineVariant,
                            )
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                Icons.Default.CheckCircleOutline,
                                null,
                                tint = Mint,
                                modifier = Modifier.size(21.dp),
                            )
                            Text(perk, Modifier.weight(1f), fontSize = 15.sp)
                        }
                    }
            }
        }
        Text(
            "Image analysis requires your own Gemini key.",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val currentAccount = account
        if (currentAccount == null) {
            MystGradientButton(
                text = "Sign In to Upgrade",
                onClick = onRequireSignIn,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            val acc = currentAccount

            var checkout by
                androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
            if (!checkout) {
                MystGradientButton(
                    if (isPro) "Renew Pro" else "Upgrade to Pro",
                    { checkout = true },
                    Modifier.fillMaxWidth(),
                )
            } else {
                val bringIntoView = remember {
                    androidx.compose.foundation.relocation.BringIntoViewRequester()
                }
                LaunchedEffect(Unit) { bringIntoView.bringIntoView() }
                MystCard(Modifier.bringIntoViewRequester(bringIntoView)) {
                    Text(
                        text = "Step 1 · Pay via UPI",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = liveUpiId,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MystGradientButton(
                            text = "Pay ₹$amountInt UPI",
                            onClick = {
                                statusMessage = null
                                val note = "Mystx Pro ($selectedPlan) - ${acc.email}"
                                val upiUri =
                                    Uri.Builder()
                                        .scheme("upi")
                                        .authority("pay")
                                        .appendQueryParameter("pa", liveUpiId)
                                        .appendQueryParameter("pn", MYSTX_UPI_NAME)
                                        .appendQueryParameter("tn", note)
                                        .appendQueryParameter("am", amountText)
                                        .appendQueryParameter("cu", "INR")
                                        .build()
                                val intent = Intent(Intent.ACTION_VIEW, upiUri)
                                try {
                                    context.startActivity(
                                        Intent.createChooser(intent, "Pay ₹$amountInt with UPI")
                                    )
                                } catch (_: ActivityNotFoundException) {
                                    isError = true
                                    statusMessage =
                                        "No UPI app found. Copy UPI ID ($liveUpiId) and pay ₹$amountInt manually."
                                } catch (_: Exception) {
                                    isError = true
                                    statusMessage =
                                        "Could not open UPI app. Copy UPI ID ($liveUpiId) and pay ₹$amountInt manually."
                                }
                            },
                            modifier = Modifier.weight(1.2f),
                        )
                        MystTonalButton(
                            text = "Copy UPI",
                            onClick = {
                                val cm =
                                    context.getSystemService(Context.CLIPBOARD_SERVICE)
                                        as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("Mystx UPI ID", liveUpiId))
                                isError = false
                                statusMessage = "UPI ID copied: $liveUpiId"
                            },
                            modifier = Modifier.weight(0.8f),
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    MystDivider()
                    Spacer(modifier = Modifier.height(14.dp))

                    Text(
                        text = "Step 2 · Verify payment",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        "For verification, your account, plan, amount and payment reference go to Mystx or its Supabase service. Never enter a PIN or OTP.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    MystTextField(
                        value = utrInput,
                        onValueChange = {
                            if (!isSubmitting)
                                utrInput = it.filter { ch -> ch.isLetterOrDigit() }.take(24)
                        },
                        label = { Text("12-digit UTR / Transaction ID", fontSize = 13.sp) },
                        singleLine = true,
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    if (isSubmitting) {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                strokeWidth = 2.5.dp,
                            )
                        }
                    } else {
                        MystGradientButton(
                            text = "Submit UTR for Activation",
                            onClick = {
                                val cleanUtr = utrInput.trim()
                                if (
                                    !cleanUtr.matches(Regex("^[0-9]{12}$")) &&
                                        !cleanUtr.matches(Regex("^[A-Za-z0-9]{12,24}$"))
                                ) {
                                    isError = true
                                    statusMessage =
                                        "Please enter a valid 12-digit UPI UTR number (found in your UPI app receipt)."
                                    return@MystGradientButton
                                }
                                scope.launch {
                                    isSubmitting = true
                                    statusMessage = null
                                    try {
                                        val submitRes =
                                            MystxCloudClient.submitUpiPaymentRequest(
                                                context = context,
                                                plan = selectedPlan,
                                                amountInr = amountInt,
                                                utr = cleanUtr,
                                            )
                                        if (submitRes.isSuccess) {
                                            utrInput = ""
                                            isError = false
                                            statusMessage =
                                                "Payment reference submitted! Your Mystx Pro ($selectedPlan) will activate right after verification."
                                            receiptState =
                                                ThermalReceiptState(
                                                    title = "Payment Submitted",
                                                    subtitle =
                                                        if (isYearly)
                                                            "6-Month Pro Pass · Verifying UTR"
                                                        else "Monthly Pro Pass · Verifying UTR",
                                                    receiptNo = cleanUtr,
                                                    amountInr = amountInt,
                                                    statusLabel = "Submitted",
                                                    userEmail = acc.email,
                                                )
                                        } else {
                                            isError = true
                                            statusMessage =
                                                submitRes.exceptionOrNull()?.message
                                                    ?: "Could not submit UTR. Please check your internet connection."
                                        }
                                    } catch (e: Exception) {
                                        isError = true
                                        statusMessage =
                                            e.message
                                                ?: "Could not submit UTR. Please check your internet connection."
                                    } finally {
                                        isSubmitting = false
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
            statusMessage?.let { msg ->
                Text(
                    text = msg,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color =
                        if (isError) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            MystTonalButton(
                text = "Refresh Pro Status",
                onClick = {
                    scope.launch {
                        AuthManager.fetchUserProfile(context)
                            .fold(
                                onSuccess = { refreshed ->
                                    account = refreshed
                                    isError = false
                                    if (refreshed.isProActive) {
                                        statusMessage = "Mystx Pro is active on your account!"
                                        receiptState =
                                            ThermalReceiptState(
                                                title = "Mystx Pro Active",
                                                subtitle =
                                                    "${liveCfg.dailyAiLimit} Built-in AI req/day · Zero Ads",
                                                receiptNo = "MXP-${refreshed.plan.uppercase()}",
                                                amountInr = amountInt,
                                                statusLabel = "Confirmed",
                                                userEmail = refreshed.email,
                                            )
                                    } else {
                                        statusMessage =
                                            "Still on Free plan — check back shortly after UTR verification."
                                    }
                                },
                                onFailure = {
                                    isError = true
                                    statusMessage =
                                        "Could not refresh status. Check your internet connection."
                                },
                            )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    receiptState?.let { r ->
        MystxThermalReceiptDialog(
            receiptTitle = r.title,
            subtitle = r.subtitle,
            receiptNo = r.receiptNo,
            amountInr = r.amountInr,
            upiId = liveUpiId,
            statusLabel = r.statusLabel,
            userEmail = r.userEmail,
            onDismiss = { receiptState = null },
        )
    }
}

@Composable
private fun PlanOptionCard(
    title: String,
    price: String,
    cadence: String,
    subtitle: String,
    badge: String?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {

    val shape = RoundedCornerShape(18.dp)
    val accent = MaterialTheme.colorScheme.primary
    val stroke by
        androidx.compose.animation.animateColorAsState(
            if (selected) accent else Color.Transparent,
            label = "Plan selection",
        )
    Column(
        modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .border(2.dp, stroke, shape)
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                title,
                Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Medium,
            )
            if (selected)
                Icon(Icons.Default.CheckCircle, "Selected", Modifier.size(21.dp), tint = accent)
        }
        Text(
            price,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 32.sp,
            lineHeight = 38.sp,
            fontWeight = FontWeight.Bold,
        )
        if (badge != null) MystPill(badge)
        else Text(cadence, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(subtitle, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
