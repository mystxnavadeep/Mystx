package com.mystx.app.ui.billing

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.mystx.app.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

private data class ConfettiPiece(
    val xOffsetFrac: Float,
    val angleRad: Float,
    val speed: Float,
    val sizeDp: Float,
    val color: Color,
    val spin: Float
)

private val ReceiptConfettiSeeds: List<ConfettiPiece> = List(38) { i ->
    val palette = listOf(
        Color(0xFF22D3EE),
        Color(0xFF10E596),
        Color(0xFF80C6D0),
        Color(0xFFF59E0B),
        Color(0xFFA78BFA),
        Color(0xFFF472B6)
    )
    ConfettiPiece(
        xOffsetFrac = ((i * 29 + 11) % 80 - 40) / 100f,
        angleRad = (-0.25f - ((i * 37) % 100) / 100f * 2.65f),
        speed = 260f + (i % 7) * 55f,
        sizeDp = 5f + (i % 4) * 2f,
        color = palette[i % palette.size],
        spin = if (i % 2 == 0) 240f else -240f
    )
}

/**
 * Thermal Receipt Printer payment confirmation modal for Mystx Pro.
 * Features a brushed obsidian-chrome printer slot, live cyan -> green status LED,
 * 5-step rhythmic mechanical paper feed, confetti burst, and interactive spring drag/tilt.
 */
@Composable
fun MystxThermalReceiptDialog(
    receiptTitle: String,
    subtitle: String,
    receiptNo: String,
    amountInr: Int,
    upiId: String,
    statusLabel: String,
    userEmail: String,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()

    // Mechanical feed progress: -1.04f (hidden inside slot) -> 0f (fully printed)
    val feedFraction = remember { Animatable(-1.04f) }
    val wobbleRot = remember { Animatable(0f) }
    val confettiProgress = remember { Animatable(0f) }
    var isPrinted by remember { mutableStateOf(false) }

    // Interactive playful tilt/pull offsets
    val dragX = remember { Animatable(0f) }
    val dragY = remember { Animatable(0f) }

    val formattedDate = remember {
        SimpleDateFormat("dd MMM yyyy · HH:mm", Locale.getDefault()).format(Date())
    }

    val infinite = rememberInfiniteTransition(label = "printerLedPulse")
    val ledPulse by infinite.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(320, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "ledAlpha"
    )

    LaunchedEffect(Unit) {
        // 5 rhythmic mechanical thermal printer pulses
        val steps = listOf(-0.78f, -0.54f, -0.30f, -0.09f, 0f)
        for ((idx, target) in steps.withIndex()) {
            feedFraction.animateTo(
                targetValue = target,
                animationSpec = tween(
                    durationMillis = if (idx == steps.lastIndex) 320 else 210,
                    easing = FastOutSlowInEasing
                )
            )
            if (idx < steps.lastIndex) delay(40L)
        }
        isPrinted = true
        launch {
            confettiProgress.snapTo(0.01f)
            confettiProgress.animateTo(1f, animationSpec = tween(1450, easing = FastOutSlowInEasing))
        }
        wobbleRot.animateTo(-1.8f, animationSpec = tween(180))
        wobbleRot.animateTo(0f, animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow))
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF010B10).copy(alpha = 0.86f))
                .clickable(enabled = isPrinted) { onDismiss() },
            contentAlignment = Alignment.Center
        ) {
            // Confetti burst layer
            if (confettiProgress.value > 0f && confettiProgress.value < 1f) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val p = confettiProgress.value
                    val originX = size.width * 0.5f
                    val originY = size.height * 0.30f
                    val gravity = 620f
                    for (c in ReceiptConfettiSeeds) {
                        val px = originX + c.xOffsetFrac * size.width * 0.65f + cos(c.angleRad) * c.speed * p
                        val py = originY + sin(c.angleRad) * c.speed * p + 0.5f * gravity * p * p
                        val alpha = (1f - p).coerceIn(0f, 1f)
                        val sz = c.sizeDp.dp.toPx()
                        drawRect(
                            color = c.color.copy(alpha = alpha),
                            topLeft = Offset(px, py),
                            size = Size(sz, sz * 0.65f)
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    ),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // 3D Brushed Obsidian-Chrome Thermal Printer Slot
                Box(
                    modifier = Modifier
                        .width(326.dp)
                        .height(54.dp)
                        .shadow(18.dp, RoundedCornerShape(16.dp))
                        .clip(RoundedCornerShape(16.dp))
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color(0xFF3A5F6C),
                                    Color(0xFF6394A4),
                                    Color(0xFF1A3742),
                                    Color(0xFF07161C)
                                )
                            )
                        )
                        .border(1.dp, Color(0xFFB8F2FA).copy(alpha = 0.38f), RoundedCornerShape(16.dp)),
                    contentAlignment = Alignment.BottomCenter
                ) {
                    // Recessed dark feed slit
                    Box(
                        modifier = Modifier
                            .padding(bottom = 10.dp)
                            .width(280.dp)
                            .height(9.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF010608))
                    )
                    // Status LED (Cyan pulse while printing -> Bright Emerald when done)
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 18.dp)
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(
                                if (isPrinted) Color(0xFF10E596)
                                else Color(0xFF22D3EE).copy(alpha = ledPulse)
                            )
                    )
                }

                // Clipped Viewport so receipt emerges strictly from inside the printer slit
                Box(
                    modifier = Modifier
                        .width(304.dp)
                        .clipToBounds()
                        .padding(bottom = 26.dp),
                    contentAlignment = Alignment.TopCenter
                ) {
                    val receiptShape = RoundedCornerShape(bottomStart = 22.dp, bottomEnd = 22.dp)
                    Box(
                        modifier = Modifier
                            .width(276.dp)
                            .graphicsLayer {
                                translationY = feedFraction.value * size.height + dragY.value
                                translationX = dragX.value * 0.38f
                                rotationZ = wobbleRot.value + (dragX.value * -0.055f)
                            }
                            .pointerInput(isPrinted) {
                                if (!isPrinted) return@pointerInput
                                detectDragGestures(
                                    onDragEnd = {
                                        scope.launch {
                                            launch { dragX.animateTo(0f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow)) }
                                            launch { dragY.animateTo(0f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow)) }
                                        }
                                    },
                                    onDragCancel = {
                                        scope.launch {
                                            launch { dragX.animateTo(0f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow)) }
                                            launch { dragY.animateTo(0f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow)) }
                                        }
                                    },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        scope.launch {
                                            dragX.snapTo((dragX.value + dragAmount.x).coerceIn(-70f, 70f))
                                            dragY.snapTo((dragY.value + dragAmount.y).coerceIn(-12f, 52f))
                                        }
                                    }
                                )
                            }
                            .shadow(16.dp, receiptShape)
                            .clip(receiptShape)
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(Color(0xFFF7FDFE), Color(0xFFEAF4F7))
                                )
                            )
                    ) {
                        // Top printer lip cast shadow
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(14.dp)
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(Color(0xFF041820).copy(alpha = 0.16f), Color.Transparent)
                                    )
                                )
                        )

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 22.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            // Mystx 3D Crest badge
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(RoundedCornerShape(13.dp))
                                    .border(1.dp, Color(0xFF0E5E6C).copy(alpha = 0.28f), RoundedCornerShape(13.dp))
                            ) {
                                Image(
                                    painter = painterResource(id = R.drawable.mystx_identity_hero),
                                    contentDescription = "Mystx Pro",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }

                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = receiptTitle,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color(0xFF07222B),
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = subtitle,
                                fontSize = 11.5.sp,
                                color = Color(0xFF5A7682),
                                textAlign = TextAlign.Center
                            )

                            Spacer(modifier = Modifier.height(16.dp))

                            // Perforated dashed tear-line
                            Canvas(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(2.dp)
                            ) {
                                drawLine(
                                    color = Color(0xFFC8DAE1),
                                    start = Offset(0f, 1f),
                                    end = Offset(size.width, 1f),
                                    strokeWidth = 2.dp.toPx(),
                                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f), 0f)
                                )
                            }

                            Spacer(modifier = Modifier.height(14.dp))

                            // Receipt Meta Row 1: Receipt/UTR No + Amount
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column {
                                    Text(
                                        text = "UTR / RECEIPT NO",
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.8.sp,
                                        color = Color(0xFF7A95A0)
                                    )
                                    Text(
                                        text = receiptNo.take(16),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                        color = Color(0xFF0B232C)
                                    )
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(
                                        text = "AMOUNT",
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.8.sp,
                                        color = Color(0xFF7A95A0)
                                    )
                                    Text(
                                        text = "₹$amountInr.00",
                                        fontSize = 15.5.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = Color(0xFF06222B)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            // Receipt Meta Row 2: Date & Status Pill
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text(
                                        text = "DATE & TIME",
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.8.sp,
                                        color = Color(0xFF7A95A0)
                                    )
                                    Text(
                                        text = formattedDate,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        fontFamily = FontFamily.Monospace,
                                        color = Color(0xFF0B232C)
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(Color(0xFF10B981).copy(alpha = 0.14f))
                                        .padding(horizontal = 9.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(Color(0xFF10B981))
                                    )
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text(
                                        text = statusLabel,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF05855A)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(14.dp))

                            // Direct UPI Payment Box
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(13.dp))
                                    .background(Color(0xFFEAF3F6))
                                    .border(1.dp, Color(0xFFD6E6EC), RoundedCornerShape(13.dp))
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(34.dp)
                                        .height(24.dp)
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(
                                            Brush.linearGradient(
                                                colors = listOf(Color(0xFF072C36), Color(0xFF167A8C))
                                            )
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "UPI",
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = Color(0xFFE6FCFF)
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = userEmail.ifBlank { "Mystx Pro Member" },
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF0B232C),
                                        maxLines = 1
                                    )
                                    Text(
                                        text = upiId,
                                        fontSize = 10.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = Color(0xFF53727E),
                                        maxLines = 1
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(14.dp))

                            // Crisp Thermal Barcode
                            Canvas(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(30.dp)
                            ) {
                                val pattern = intArrayOf(3, 2, 1, 2, 4, 1, 2, 3, 1, 2, 2, 1, 4, 2, 1, 3, 2, 1, 3, 2, 1, 4, 1, 2, 3, 1, 2, 2, 3, 1, 2, 4, 1, 2)
                                val totalUnits = pattern.sum().toFloat()
                                val unitW = size.width / totalUnits
                                var cursorX = 0f
                                for ((idx, units) in pattern.withIndex()) {
                                    val barW = units * unitW
                                    if (idx % 2 == 0) {
                                        drawRect(
                                            color = Color(0xFF0A1F26).copy(alpha = 0.88f),
                                            topLeft = Offset(cursorX, 0f),
                                            size = Size(barW, size.height)
                                        )
                                    }
                                    cursorX += barW
                                }
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "MYSTX · PRO · VERIFIED",
                                fontSize = 9.sp,
                                fontFamily = FontFamily.Monospace,
                                letterSpacing = 2.sp,
                                color = Color(0xFF7A949E)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                // Done Pill Button
                Box(
                    modifier = Modifier
                        .height(46.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.linearGradient(
                                colors = listOf(Color(0xFFD6FAFE), Color(0xFF7CE0EE))
                            )
                        )
                        .clickable { onDismiss() }
                        .padding(horizontal = 36.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Done",
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF031B22)
                    )
                }
            }
        }
    }
}
