package com.mystx.app.ui.billing

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mystx.app.manager.AccessGateManager
import com.mystx.app.ui.components.MystGradientButton
import com.mystx.app.ui.components.MystTonalButton

@Composable
fun PremiumAccessCard(
    isPro: Boolean, remaining: String?, remainingMs: Long,
    monthlyPrice: Int, dailyLimit: Int,
    onUpgrade: () -> Unit, onWatchAd: () -> Unit
) {
    val active = isPro || remainingMs > 0
    val ink = Color(0xFFF4F0FF)
    val muted = Color(0xFFD7CBEA)
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF211734), Color(0xFF141C36))))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Text("MYSTX / ACCESS", color = muted, fontSize = 11.sp, letterSpacing = 1.5.sp,
                fontWeight = FontWeight.Bold)
            Surface(color = if (active) Color(0xFF294D43) else Color(0xFF4D354B),
                shape = RoundedCornerShape(50)) {
                Text(if (isPro) "PRO" else if (active) "PASS ACTIVE" else "LOCKED",
                    Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
            }
        }
        Text(when {
            isPro -> "Your phone, supercharged."
            active -> "Your pass is active."
            else -> "Unlock your phone's potential."
        }, color = ink, fontSize = 26.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold)
        Text(when {
            isPro -> "Ad-free access · $dailyLimit built-in AI requests/day."
            active -> "Access expires in: ${remaining ?: "less than a minute"}."
            else -> "Get access to AI commands, Super Lens and power tools."
        }, color = muted, fontSize = 14.sp, lineHeight = 20.sp)
        if (active && !isPro) {
            LinearProgressIndicator(progress = {
                (remainingMs.toFloat() / AccessGateManager.PASS_DURATION_MS).coerceIn(0f, 1f)
            }, modifier = Modifier.fillMaxWidth(), color = Color(0xFFC4B5FD),
                trackColor = Color(0xFF4B4360))
        }
        if (!isPro) {
            MystGradientButton(text = "Get Pro · ₹$monthlyPrice / month", onClick = onUpgrade,
                modifier = Modifier.fillMaxWidth())
            MystTonalButton(text = if (active) "Watch ad · Renew 6-hour pass" else "Watch ad · Unlock 6 hours",
                onClick = onWatchAd, modifier = Modifier.fillMaxWidth())
            Text("Rewarded pass requires a completed video and your configured AI key for AI requests.",
                color = muted, fontSize = 12.sp, lineHeight = 17.sp)
        } else {
            TextButton(onClick = onUpgrade) { Text("Manage plan", color = ink) }
        }
    }
}
