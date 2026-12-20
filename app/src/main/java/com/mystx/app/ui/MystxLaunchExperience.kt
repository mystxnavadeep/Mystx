package com.mystx.app.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mystx.app.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

// Extracted directly from Mystx Obsidian-Cyan 3D Identity
internal val MystxAbyssTop = Color(0xFF000B0F)
internal val MystxOceanMid = Color(0xFF062530)
internal val MystxCyanGlow = Color(0xFF297E92)
internal val MystxIceCyan = Color(0xFF80C6D0)
internal val MystxChromeMist = Color(0xFFB8E9EE)

private data class VortexOrbSeed(
    val label: String,
    val isSymbol: Boolean,
    val baseAngle: Float,
    val phaseZ: Float,
    val speed: Float,
    val rotSpeed: Float,
    val radiusFactor: Float
)

private data class BokehSeed(
    val xFrac: Float,
    val yPhase: Float,
    val radiusDp: Float,
    val speed: Float,
    val alpha: Float
)

private val MystxVortexSeeds: List<VortexOrbSeed> = listOf(
    VortexOrbSeed("?", true, 0.2f, 0.05f, 0.14f, 0.28f, 0.42f),
    VortexOrbSeed("@", true, 1.1f, 0.18f, 0.16f, 0.31f, 0.56f),
    VortexOrbSeed("!", true, 2.3f, 0.31f, 0.15f, 0.25f, 0.48f),
    VortexOrbSeed("=", true, 3.5f, 0.44f, 0.17f, 0.30f, 0.62f),
    VortexOrbSeed("~", true, 4.7f, 0.57f, 0.14f, 0.26f, 0.50f),
    VortexOrbSeed("?fix", false, 0.7f, 0.70f, 0.13f, 0.22f, 0.68f),
    VortexOrbSeed("?te", false, 1.8f, 0.83f, 0.15f, 0.29f, 0.45f),
    VortexOrbSeed("?reply", false, 2.9f, 0.94f, 0.14f, 0.24f, 0.60f),
    VortexOrbSeed("OCR", false, 4.1f, 0.12f, 0.16f, 0.27f, 0.72f),
    VortexOrbSeed("PDF", false, 5.2f, 0.26f, 0.13f, 0.31f, 0.52f),
    VortexOrbSeed("VAULT", false, 0.4f, 0.39f, 0.15f, 0.23f, 0.66f),
    VortexOrbSeed("BYOK", false, 1.5f, 0.52f, 0.14f, 0.28f, 0.44f),
    VortexOrbSeed("~pro", false, 2.6f, 0.64f, 0.16f, 0.25f, 0.58f),
    VortexOrbSeed("?ask", false, 3.8f, 0.77f, 0.13f, 0.30f, 0.49f),
    VortexOrbSeed("?", true, 4.9f, 0.89f, 0.15f, 0.26f, 0.64f),
    VortexOrbSeed("@", true, 5.8f, 0.22f, 0.14f, 0.29f, 0.38f),
    VortexOrbSeed("!", true, 1.3f, 0.48f, 0.16f, 0.24f, 0.54f),
    VortexOrbSeed("~", true, 3.1f, 0.73f, 0.15f, 0.27f, 0.46f)
)

private val MystxBokehSeeds: List<BokehSeed> = List(22) { idx ->
    BokehSeed(
        xFrac = ((idx * 37 + 13) % 94 + 3) / 100f,
        yPhase = ((idx * 53 + 7) % 100) / 100f,
        radiusDp = 3f + (idx % 6) * 2.4f,
        speed = 0.045f + (idx % 5) * 0.014f,
        alpha = 0.10f + (idx % 4) * 0.055f
    )
}

/**
 * Full-screen 60-120fps Obsidian-Cyan atmospheric backdrop with drifting bokeh particles
 * and a 3D perspective orbital vortex of Mystx's 5 symbols and command chips.
 */
@Composable
fun MystxObsidianVortexCanvas(
    vortexIntensity: Float,
    burstFlash: Float = 0f,
    dimmed: Boolean = false,
    modifier: Modifier = Modifier
) {
    val infinite = rememberInfiniteTransition(label = "mystxVortexClock")
    val clock by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1000f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 120_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "vortexTime"
    )

    val symbolPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.parseColor("#E8FDFF")
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
    }
    val chipPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.parseColor("#B8F6FF")
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val cx = w * 0.5f
        val cy = h * 0.50f

        // 1. Exact Mystx Obsidian-to-Ice-Cyan atmospheric vertical gradient
        drawRect(
            brush = Brush.verticalGradient(
                colorStops = arrayOf(
                    0.00f to MystxAbyssTop,
                    0.24f to Color(0xFF02161E),
                    0.50f to MystxOceanMid,
                    0.76f to MystxCyanGlow,
                    0.92f to MystxIceCyan,
                    1.00f to MystxChromeMist
                )
            )
        )

        // 2. Ambient rising bokeh motes
        for (b in MystxBokehSeeds) {
            val yNorm = 1f - ((b.yPhase + clock * b.speed) % 1f)
            val bx = b.xFrac * w
            val by = yNorm * h
            val rPx = b.radiusDp.dp.toPx()
            val a = b.alpha * (0.45f + vortexIntensity * 0.75f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFFB8F6FF).copy(alpha = a), Color.Transparent),
                    center = Offset(bx, by),
                    radius = rPx
                ),
                radius = rPx,
                center = Offset(bx, by)
            )
        }

        // 3. Swipe-up light burst flash
        if (burstFlash > 0.01f) {
            val flashR = w * 0.95f * (1.15f - burstFlash * 0.4f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0xFFE8FDFF).copy(alpha = (burstFlash * 0.9f).coerceIn(0f, 1f)),
                        Color(0xFF68E0EE).copy(alpha = (burstFlash * 0.5f).coerceIn(0f, 1f)),
                        Color.Transparent
                    ),
                    center = Offset(cx, cy),
                    radius = flashR
                ),
                radius = flashR,
                center = Offset(cx, cy)
            )
        }

        // 4. 3D Perspective Orbiting Mystx Symbol & Command Orbs
        if (vortexIntensity > 0.02f) {
            val maxDim = min(w, h)
            val activeOrbs = MystxVortexSeeds.map { seed ->
                val z = (seed.phaseZ + clock * seed.speed) % 1.05f
                val angle = seed.baseAngle + clock * seed.rotSpeed * (2f * PI.toFloat()) * 0.18f
                Triple(seed, z, angle)
            }.sortedBy { it.second }

            for ((seed, z, angle) in activeOrbs) {
                val depth = z.toDouble().pow(1.55).toFloat()
                val spread = depth * maxDim * 0.85f * seed.radiusFactor * vortexIntensity
                val px = cx + cos(angle) * spread
                val py = cy + sin(angle) * spread * 1.32f
                val orbRadius = (10.dp.toPx() + depth * 32.dp.toPx()) * (0.45f + 0.55f * vortexIntensity)

                val fadeInA = (z * 3.2f).coerceIn(0f, 1f)
                val fadeOutA = ((1.05f - z) * 4.5f).coerceIn(0f, 1f)
                val alpha = (fadeInA * fadeOutA * vortexIntensity * if (dimmed) 0.52f else 1f).coerceIn(0f, 1f)
                if (alpha <= 0.02f) continue

                // Outer cyan halo
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0xFF94F0FA).copy(alpha = 0.32f * alpha),
                            Color.Transparent
                        ),
                        center = Offset(px, py),
                        radius = orbRadius * 1.45f
                    ),
                    radius = orbRadius * 1.45f,
                    center = Offset(px, py)
                )

                // Frosted obsidian-cyan glass sphere
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0xFFBEF8FF).copy(alpha = 0.36f * alpha),
                            Color(0xFF0C3846).copy(alpha = 0.80f * alpha),
                            Color(0xFF021016).copy(alpha = 0.94f * alpha)
                        ),
                        center = Offset(px - orbRadius * 0.28f, py - orbRadius * 0.28f),
                        radius = orbRadius
                    ),
                    radius = orbRadius,
                    center = Offset(px, py)
                )

                // Specular rim border
                drawCircle(
                    color = Color(0xFFB0F5FC).copy(alpha = (0.36f + depth * 0.36f) * alpha),
                    radius = orbRadius,
                    center = Offset(px, py),
                    style = Stroke(width = (1.dp.toPx() + depth * 1.2.dp.toPx()))
                )

                // Crisp symbol / command text inside the glass orb
                drawIntoCanvas { canvas ->
                    val paint = if (seed.isSymbol) symbolPaint else chipPaint
                    paint.textSize = if (seed.isSymbol) orbRadius * 0.96f else orbRadius * 0.44f
                    paint.alpha = (alpha * 255).roundToInt().coerceIn(0, 255)
                    val baseline = py - (paint.descent() + paint.ascent()) * 0.5f
                    canvas.nativeCanvas.drawText(seed.label, px, baseline, paint)
                }
            }
        }

        // Optional dark obsidian veil when frosted auth card sits in front
        if (dimmed) {
            drawRect(color = Color(0xFF010D12).copy(alpha = 0.56f))
        }
    }
}

/**
 * Interactive 2-stage Mystx Obsidian-Cyan Launch Flow:
 * Stage 1: Exact 3D Metallic Mystx Crest + glowing cyan floor bloom + real Swipe-up gesture.
 * Stage 2: Light-orb burst -> live 3D Mystx symbol vortex + cycling AI action pill + Sign In / Sign Up.
 */
@Composable
fun MystxWelcomeLaunchFlow(
    onOpenSignIn: () -> Unit,
    onOpenSignUp: () -> Unit,
    onContinueAsGuest: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var inVortexStage by remember { mutableStateOf(false) }
    var dragOffsetPx by remember { mutableFloatStateOf(0f) }

    val vortexIntensity by animateFloatAsState(
        targetValue = if (inVortexStage) 1f else 0f,
        animationSpec = tween(durationMillis = 750, easing = FastOutSlowInEasing),
        label = "vortexIntensity"
    )
    val burstFlash = remember { Animatable(0f) }

    val infinite = rememberInfiniteTransition(label = "heroIdle")
    val heroScale by infinite.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.028f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "heroScale"
    )
    val orbBobDp by infinite.animateFloat(
        initialValue = 0f,
        targetValue = -9f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orbBob"
    )

    val actionWords = remember { listOf("TRANSLATE", "REWRITE", "ASK AI", "SUMMARIZE", "TYPE FAST") }
    var actionIndex by remember { mutableIntStateOf(0) }
    LaunchedEffect(inVortexStage) {
        if (inVortexStage) {
            while (true) {
                delay(1850L)
                actionIndex = (actionIndex + 1) % actionWords.size
            }
        }
    }

    fun triggerEnterVortex() {
        if (inVortexStage) return
        inVortexStage = true
        dragOffsetPx = 0f
        scope.launch {
            burstFlash.snapTo(1f)
            burstFlash.animateTo(0f, animationSpec = tween(720, easing = FastOutSlowInEasing))
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(inVortexStage) {
                if (!inVortexStage) {
                    detectVerticalDragGestures(
                        onDragEnd = {
                            if (dragOffsetPx < -90f) {
                                triggerEnterVortex()
                            } else {
                                dragOffsetPx = 0f
                            }
                        },
                        onDragCancel = { dragOffsetPx = 0f },
                        onVerticalDrag = { _, dragAmount ->
                            dragOffsetPx = (dragOffsetPx + dragAmount).coerceIn(-220f, 0f)
                            if (dragOffsetPx < -120f) {
                                triggerEnterVortex()
                            }
                        }
                    )
                }
            }
    ) {
        // Live Obsidian-Cyan Gradient + 3D Symbol Vortex Canvas
        MystxObsidianVortexCanvas(
            vortexIntensity = vortexIntensity,
            burstFlash = burstFlash.value,
            dimmed = false
        )

        // STAGE 1: Full 3D Metallic Mystx Identity Hero + Swipe-Up Prompt
        AnimatedVisibility(
            visible = !inVortexStage,
            enter = fadeIn(tween(420)),
            exit = fadeOut(tween(520))
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                Image(
                    painter = painterResource(id = R.drawable.mystx_identity_hero),
                    contentDescription = "Mystx 3D Metallic Crest",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .scale(heroScale)
                )

                // Seamless edge atmospheric vignette so top & bottom blend cleanly on tall screens
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colorStops = arrayOf(
                                    0.00f to MystxAbyssTop.copy(alpha = 0.65f),
                                    0.18f to Color.Transparent,
                                    0.72f to Color.Transparent,
                                    0.94f to MystxIceCyan.copy(alpha = 0.72f),
                                    1.00f to MystxChromeMist.copy(alpha = 0.92f)
                                )
                            )
                        )
                )

                // Bottom Swipe-Up Interactive Pill
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 34.dp)
                        .clickable { triggerEnterVortex() },
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .offset { IntOffset(0, (orbBobDp.dp.toPx() + dragOffsetPx * 0.65f).roundToInt()) }
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.radialGradient(
                                    colors = listOf(Color.White, Color(0xFFD6FAFF), Color(0xFF83E3F0))
                                )
                            )
                            .border(1.dp, Color.White.copy(alpha = 0.85f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowUp,
                            contentDescription = "Swipe up",
                            tint = Color(0xFF03222B),
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Swipe up to sign in or create an account",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF04212A),
                        letterSpacing = 0.2.sp
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = onContinueAsGuest, colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF04212A), contentColor = Color.White
                    )) { Text("Continue as guest") }
                }
            }
        }

        // STAGE 2: 3D Vortex Welcome Overlay (Editorial Headline + Cycling Pill + Sign in / Sign up)
        AnimatedVisibility(
            visible = inVortexStage,
            enter = fadeIn(tween(520)) + slideInVertically(
                initialOffsetY = { it / 14 },
                animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessLow)
            ),
            exit = fadeOut(tween(320))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 22.dp)
            ) {
                // Top Editorial Header
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "WELCOME TO",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 3.2.sp,
                        color = Color(0xFFB8F2F8).copy(alpha = 0.85f)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = buildAnnotatedString {
                            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = Color(0xFFF4FDFF))) {
                                append("Mystx, where typing\n")
                            }
                            withStyle(
                                SpanStyle(
                                    fontFamily = FontFamily.Serif,
                                    fontStyle = FontStyle.Italic,
                                    fontWeight = FontWeight.Normal,
                                    fontSize = 34.sp,
                                    color = Color(0xFFA6F2FA)
                                )
                            ) {
                                append("meets ")
                            }
                            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = Color(0xFFF4FDFF))) {
                                append("intelligence")
                            }
                        },
                        fontSize = 29.sp,
                        lineHeight = 35.sp,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Your AI layer, every app. Five precision symbols anywhere you type.",
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = Color(0xFFD6F4F8).copy(alpha = 0.78f),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )
                }

                // Center Glass Cycling Action Pill
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(99.dp))
                        .background(Color(0xFF03161E).copy(alpha = 0.78f))
                        .border(1.dp, Color(0xFF9AEEF8).copy(alpha = 0.36f), RoundedCornerShape(99.dp))
                        .padding(horizontal = 20.dp, vertical = 9.dp)
                ) {
                    AnimatedContent(
                        targetState = actionWords[actionIndex],
                        transitionSpec = {
                            (fadeIn(tween(240)) + scaleIn(initialScale = 0.9f)) togetherWith fadeOut(tween(180))
                        },
                        label = "centerActionWord"
                    ) { word ->
                        Text(
                            text = word,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 2.2.sp,
                            color = Color(0xFFE8FDFF)
                        )
                    }
                }

                // Bottom Sign in / Sign up Pills + Guest option
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Button(
                        onClick = onOpenSignIn,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp),
                        shape = RoundedCornerShape(99.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFFF4FDFF),
                            contentColor = Color(0xFF031920)
                        )
                    ) {
                        Text(
                            text = "Sign in",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .clip(RoundedCornerShape(99.dp))
                            .background(Color(0xFF021218).copy(alpha = 0.66f))
                            .border(1.dp, Color(0xFFB0F2FA).copy(alpha = 0.28f), RoundedCornerShape(99.dp))
                            .clickable { onOpenSignUp() },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Sign up",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFFEEFCFE)
                        )
                    }

                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Continue as guest",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color(0xFF052732).copy(alpha = 0.85f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onContinueAsGuest() }
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}

/**
 * Fast, silky 1.35s cold-start Obsidian-Cyan 3D Mystx reveal overlay for returning signed-in users.
 */
@Composable
fun MystxColdStartSplashOverlay(
    onFinished: () -> Unit
) {
    val scale = remember { Animatable(0.92f) }
    val alpha = remember { Animatable(1f) }

    LaunchedEffect(Unit) {
        scale.animateTo(
            targetValue = 1.04f,
            animationSpec = tween(durationMillis = 950, easing = FastOutSlowInEasing)
        )
        delay(120L)
        alpha.animateTo(
            targetValue = 0f,
            animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing)
        )
        onFinished()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .alpha(alpha.value)
            .background(MystxAbyssTop),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(id = R.drawable.mystx_identity_hero),
            contentDescription = "Mystx Launch",
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .scale(scale.value)
        )
    }
}
