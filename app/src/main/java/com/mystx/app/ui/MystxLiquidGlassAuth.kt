package com.mystx.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mystx.app.manager.AuthManager

/**
 * Translucent Obsidian-Cyan Liquid Glass card with specular rim lighting
 * and subtle 3D perspective tilt during login morph transitions.
 */
@Composable
fun MystxLiquidGlassCard(
    modifier: Modifier = Modifier,
    isMorphing: Boolean = false,
    settledWelcome: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    val rotY by animateFloatAsState(
        targetValue = when {
            isMorphing -> -5.5f
            settledWelcome -> -2.5f
            else -> 0f
        },
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessLow),
        label = "glassCardRotY"
    )
    val rotX by animateFloatAsState(
        targetValue = when {
            isMorphing -> 2.5f
            settledWelcome -> 1.0f
            else -> 0f
        },
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessLow),
        label = "glassCardRotX"
    )
    val cardScale by animateFloatAsState(
        targetValue = if (isMorphing) 0.985f else 1f,
        animationSpec = tween(360),
        label = "glassCardScale"
    )

    val shape = RoundedCornerShape(32.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                rotationY = rotY
                rotationX = rotX
                scaleX = cardScale
                scaleY = cardScale
                cameraDistance = 14f * density
            }
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        Color(0xFFB0F2FA).copy(alpha = 0.14f),
                        Color(0xFF0C3240).copy(alpha = 0.56f),
                        Color(0xFF03141C).copy(alpha = 0.78f)
                    )
                )
            )
            .border(
                width = 1.dp,
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color(0xFFD8FBFF).copy(alpha = 0.44f),
                        Color(0xFF7FD5E2).copy(alpha = 0.18f),
                        Color(0xFF297E92).copy(alpha = 0.28f)
                    )
                ),
                shape = shape
            )
            .padding(horizontal = 22.dp, vertical = 24.dp),
        content = content
    )
}

/**
 * Dark frosted glass pill input matching Mystx's Liquid Glass login design,
 * with live emerald validation check and optional password eye toggle.
 */
@Composable
fun MystxGlassInputPill(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    leadingIcon: ImageVector,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    enabled: Boolean = true,
    isPassword: Boolean = false,
    showPassword: Boolean = false,
    onTogglePassword: (() -> Unit)? = null,
    showValidCheck: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(18.dp)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(58.dp)
            .clip(shape)
            .background(
                if (focused) Color(0xFF031822).copy(alpha = 0.78f)
                else Color(0xFF020F15).copy(alpha = 0.56f)
            )
            .border(
                width = if (focused) 1.25.dp else 1.dp,
                color = if (focused) Color(0xFF8AEAF6).copy(alpha = 0.62f)
                else Color(0xFFB0F2FA).copy(alpha = 0.16f),
                shape = shape
            )
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = leadingIcon,
            contentDescription = null,
            tint = Color(0xFFA4E0EA).copy(alpha = 0.74f),
            modifier = Modifier.size(19.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = label,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFFA8DEE8).copy(alpha = 0.68f),
                maxLines = 1
            )
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                enabled = enabled,
                singleLine = true,
                textStyle = TextStyle(
                    color = Color(0xFFF2FDFF),
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Medium
                ),
                cursorBrush = SolidColor(Color(0xFF8AEAF6)),
                keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
                visualTransformation = if (isPassword && !showPassword) {
                    PasswordVisualTransformation()
                } else {
                    VisualTransformation.None
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { focused = it.isFocused },
                decorationBox = { innerTextField ->
                    Box {
                        if (value.isEmpty() && placeholder.isNotEmpty()) {
                            Text(
                                text = placeholder,
                                color = Color(0xFFB0DCE6).copy(alpha = 0.36f),
                                fontSize = 14.5.sp
                            )
                        }
                        innerTextField()
                    }
                }
            )
        }

        AnimatedVisibility(
            visible = showValidCheck && !isPassword,
            enter = fadeIn(tween(200)) + scaleIn(initialScale = 0.5f),
            exit = fadeOut(tween(150)) + scaleOut(targetScale = 0.5f)
        ) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF38E5A2).copy(alpha = 0.16f))
                    .border(1.dp, Color(0xFF38E5A2).copy(alpha = 0.65f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "Valid",
                    tint = Color(0xFF38E5A2),
                    modifier = Modifier.size(13.dp)
                )
            }
        }

        if (isPassword && onTogglePassword != null) {
            IconButton(
                onClick = onTogglePassword,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    contentDescription = if (showPassword) "Hide password" else "Show password",
                    tint = Color(0xFFAEE4EC).copy(alpha = 0.72f),
                    modifier = Modifier.size(19.dp)
                )
            }
        }
    }
}

/**
 * Luminous pill button that elastically morphs into a 54dp spinning circular orb while loading.
 */
@Composable
fun MystxMorphingSignInButton(
    text: String,
    isLoading: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val pillWidth by animateDpAsState(
        targetValue = if (isLoading) 54.dp else 320.dp,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "morphBtnWidth"
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(54.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .then(if (isLoading) Modifier.width(pillWidth) else Modifier.fillMaxWidth())
                .height(54.dp)
                .clip(CircleShape)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color(0xFFF6FEFF), Color(0xFFD2F3F7))
                    )
                )
                .clickable(enabled = !isLoading) { onClick() },
            contentAlignment = Alignment.Center
        ) {
            AnimatedContent(
                targetState = isLoading,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
                label = "morphBtnContent"
            ) { loading ->
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.5.dp,
                        color = Color(0xFF031B22)
                    )
                } else {
                    Text(
                        text = text,
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF031B22)
                    )
                }
            }
        }
    }
}

/**
 * Subtle hairline OR divider + frosted obsidian-glass Continue with Google pill
 * with a native 4-color Google G vector emblem.
 */
@Composable
fun MystxGoogleGlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    showOrDivider: Boolean = true,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (showOrDivider) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(1.dp)
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(Color.Transparent, Color(0xFFB0F2FA).copy(alpha = 0.24f))
                            )
                        )
                )
                Text(
                    text = "OR",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.4.sp,
                    color = Color(0xFFBAE4EC).copy(alpha = 0.56f),
                    modifier = Modifier.padding(horizontal = 12.dp)
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(1.dp)
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(Color(0xFFB0F2FA).copy(alpha = 0.24f), Color.Transparent)
                            )
                        )
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .clip(CircleShape)
                .background(Color(0xFF03161E).copy(alpha = 0.62f))
                .border(1.dp, Color(0xFFBAF4FC).copy(alpha = 0.24f), CircleShape)
                .clickable(enabled = enabled) { onClick() },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            GoogleFourColorGIcon(modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "Continue with Google",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFFEFFBFD)
            )
        }
    }
}

@Composable
private fun GoogleFourColorGIcon(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val strokeW = size.minDimension * 0.20f
        val inset = strokeW * 0.5f
        val arcSize = Size(size.width - strokeW, size.height - strokeW)
        val topLeft = Offset(inset, inset)
        val stroke = Stroke(width = strokeW, cap = StrokeCap.Butt)

        // Red top-left arc
        drawArc(
            color = Color(0xFFEA4335),
            startAngle = -145f,
            sweepAngle = 100f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke
        )
        // Yellow left arc
        drawArc(
            color = Color(0xFFFBBC05),
            startAngle = 145f,
            sweepAngle = 70f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke
        )
        // Green bottom arc
        drawArc(
            color = Color(0xFF34A853),
            startAngle = 40f,
            sweepAngle = 108f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke
        )
        // Blue right arc
        drawArc(
            color = Color(0xFF4285F4),
            startAngle = -5f,
            sweepAngle = 50f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke
        )
        // Blue horizontal crossbar
        drawLine(
            color = Color(0xFF4285F4),
            start = Offset(size.width * 0.52f, size.height * 0.50f),
            end = Offset(size.width - inset, size.height * 0.50f),
            strokeWidth = strokeW,
            cap = StrokeCap.Butt
        )
    }
}

/**
 * Post-login "Welcome back" Liquid Glass destination with rotating luminous cyan avatar ring,
 * green online dot + user email, frosted Continue -> pill, and Sign out link.
 */
@Composable
fun MystxWelcomeBackGlassCard(
    account: AuthManager.UserAccount,
    onContinue: () -> Unit,
    onSignOut: () -> Unit
) {
    val infinite = rememberInfiniteTransition(label = "welcomeAvatarRing")
    val ringRotation by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "ringRot"
    )

    val initial = remember(account) {
        (account.displayName.firstOrNull() ?: account.email.firstOrNull() ?: 'M').uppercaseChar().toString()
    }

    MystxLiquidGlassCard(settledWelcome = true) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Rotating Cyan Luminous Ring + Avatar Circle
            Box(
                modifier = Modifier.size(98.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(98.dp)
                        .graphicsLayer { rotationZ = ringRotation }
                        .clip(CircleShape)
                        .background(
                            Brush.sweepGradient(
                                colors = listOf(
                                    Color(0xFF6CEEFF),
                                    Color(0xFF1B7A90),
                                    Color(0xFFD8FCFF),
                                    Color(0xFF2CA2B8),
                                    Color(0xFF6CEEFF)
                                )
                            )
                        )
                )
                Box(
                    modifier = Modifier
                        .size(88.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.radialGradient(
                                colors = listOf(Color.White, Color(0xFFDEF9FC), Color(0xFFA6E8F2))
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = initial,
                        fontSize = 34.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF031B22)
                    )
                }
            }

            Spacer(modifier = Modifier.height(22.dp))
            Text(
                text = "Welcome back",
                fontSize = 27.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFFF4FDFF),
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF38E5A2))
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = account.email.ifBlank { account.displayName },
                    fontSize = 13.5.sp,
                    color = Color(0xFFD2F2F8).copy(alpha = 0.82f)
                )
            }

            Spacer(modifier = Modifier.height(28.dp))

            Box(
                modifier = Modifier
                    .height(48.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFB0F2FA).copy(alpha = 0.16f))
                    .border(1.dp, Color(0xFFB6F4FC).copy(alpha = 0.34f), CircleShape)
                    .clickable { onContinue() }
                    .padding(horizontal = 32.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Continue →",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFFF2FDFF)
                )
            }

            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "Sign out",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                color = Color(0xFFBEE4EC).copy(alpha = 0.66f),
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onSignOut() }
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            )
        }
    }
}
