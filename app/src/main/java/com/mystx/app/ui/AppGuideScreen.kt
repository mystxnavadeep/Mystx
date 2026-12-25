package com.mystx.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CenterFocusWeak
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.WorkspacePremium
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mystx.app.api.MystxCloudClient
import com.mystx.app.ui.components.MystCard
import com.mystx.app.ui.components.MystDivider
import com.mystx.app.ui.components.MystGradientButton

@Composable
fun AppGuideScreen(
    onBack: () -> Unit,
    onStartTour: () -> Unit = {}
) {
    val context = LocalContext.current
    val prefix = com.mystx.app.manager.CommandManager(context).getTriggerPrefix()

    fun copySample(sample: String) {
        try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("Mystx Trigger", sample))
            Toast.makeText(context, "Copied \"$sample\" — try pasting in any chat!", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp)
            .padding(top = 8.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = "How to use Mystx",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )
        }

        MystCard {
            Text("Try your first command", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text("1. Open a chat or notes app where Mystx is allowed.")
            Spacer(Modifier.height(6.dp))
            Text("2. Type or paste this example. Keep the shortcut at the end.")
            Spacer(Modifier.height(10.dp))
            val sample = "i am late ${prefix}fix"
            Text(
                sample,
                color = MaterialTheme.colorScheme.primary,
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.titleMedium,
            )
            Text("Example result  →  I am late.", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(10.dp))
            MystGradientButton("Copy example", { copySample(sample) }, Modifier.fillMaxWidth())
            Spacer(Modifier.height(10.dp))
            Text("3. Check the new text before sending. Tap Regenerate within 8 seconds for another answer. Each retry uses a new AI request.")
        }

        MystCard {
            Text("Explore the five tabs", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text("Tap any tab during the tour or use Next and Back. You can skip it at any time.")
            Spacer(Modifier.height(12.dp))
            MystGradientButton("Start interactive tour", onStartTour, Modifier.fillMaxWidth())
        }

        GuideSectionLabel("IF NOTHING HAPPENS")
        GuideStepCard(
            icon = Icons.Outlined.AccessibilityNew,
            step = "Home",
            title = "Check that shortcuts are active",
            body = "Tap Resume if paused. Check App access for the app you are using. In Studio, make sure ${prefix}fix is on."
        )
        GuideStepCard(
            icon = Icons.Outlined.Key,
            step = "Keys",
            title = "Check your AI access",
            body = "Pro includes Mystx AI. For your own provider, add its API key in Keys. Free users can watch an ad for six hours of access."
        )

        GuideSectionLabel("SYMBOLS · TAP TO COPY AN EXAMPLE")

        MystCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val symbols = listOf(
                    Triple(prefix, "AI Commands & Translations", "Good morning ${prefix}te"),
                    Triple("@", "Vault (Emails, UPI, Links)", "@email"),
                    Triple("!", "Instant App Launcher & Actions", "!whatsapp"),
                    Triple("=", "Calculate or convert amounts", "=2500*12"),
                    Triple("~", "Super Lens (Translate · Solve · Reply)", "~")
                )
                symbols.forEachIndexed { idx, (sym, desc, sample) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { copySample(sample) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = sym,
                                style = MaterialTheme.typography.titleMedium,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = desc,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Try: $sample",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    if (idx < symbols.lastIndex) {
                        MystDivider()
                    }
                }
            }
        }

        GuideSectionLabel("SHORTCUTS · TAP TO COPY")

        MystCard {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val shortcuts = listOf(
                    "${prefix}en" to "Translate any text to clean English",
                    "${prefix}te" to "Translate to natural Telugu",
                    "${prefix}hi" to "Translate to natural Hindi",
                    "${prefix}teng" to "Translate to Tenglish (Telugu in English letters)",
                    "${prefix}heng" to "Translate to Hinglish (Hindi in English letters)",
                    "${prefix}ask" to "Answer a question with a short explanation",
                    "${prefix}fix" to "Fix grammar and spelling",
                    "${prefix}reply" to "Reply to a message. Screen context is optional in Settings.",
                    "${prefix}formal" to "Rewrite in polished professional tone"
                )
                shortcuts.forEachIndexed { idx, (trigger, desc) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { copySample(trigger) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = trigger,
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Text(
                            text = desc,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (idx < shortcuts.lastIndex) {
                        MystDivider()
                    }
                }
            }
        }

        GuideSectionLabel("MORE TOOLS")

        MystCard {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                FeatureGuideRow(
                    icon = Icons.Outlined.CenterFocusWeak,
                    title = "Super Lens (~)",
                    description = "Type ~ to work with accessible text in a selected region. For diagrams or handwriting, share an image directly with Mystx Explain."
                )
                MystDivider()
                FeatureGuideRow(
                    icon = Icons.Outlined.AutoAwesome,
                    title = "Community Command Packs",
                    description = "Browse and import one-tap .json command packs shared by other Mystx users right from the Community Hub."
                )
                MystDivider()
                FeatureGuideRow(
                    icon = Icons.Outlined.PictureAsPdf,
                    title = "Built-in PDF Study Reader",
                    description = "Tap PDF reader on Home, highlight any paragraph, and get instant AI explanations and follow-up Q&A."
                )
                MystDivider()
                FeatureGuideRow(
                    icon = Icons.Outlined.Shield,
                    title = "Vault (@)",
                    description = "Vault encrypts saved text on this device. Imported files use private app storage. Check the destination before pasting with @alias."
                )
            }
        }

        GuideSectionLabel("FREE ACCESS & MYSTX PRO")

        GuideStepCard(
            icon = Icons.Outlined.WorkspacePremium,
            step = "Mystx Pro",
            title = "${MystxCloudClient.getCachedAppConfig(context).dailyAiLimit} built-in text AI requests/day",
            body = "Upgrade to Mystx Pro for ₹${MystxCloudClient.getCachedAppConfig(context).proMonthlyInr}/month or ₹${MystxCloudClient.getCachedAppConfig(context).proSixMonthInr}/6 months via UPI to unlock ${MystxCloudClient.getCachedAppConfig(context).dailyAiLimit} Built-in AI requests/day without ads. Free users can watch 1 short ad to unlock 6 hours of access."
        )
    }
}

@Composable
private fun GuideSectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp, start = 4.dp)
    )
}

@Composable
private fun GuideStepCard(
    icon: ImageVector,
    step: String,
    title: String,
    body: String
) {
    MystCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = step.uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun FeatureGuideRow(
    icon: ImageVector,
    title: String,
    description: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
