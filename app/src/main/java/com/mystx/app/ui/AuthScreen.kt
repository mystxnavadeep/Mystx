package com.mystx.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import com.mystx.app.R
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mystx.app.api.CloudSession
import com.mystx.app.api.MystxCloudClient
import com.mystx.app.manager.AccessGateManager
import com.mystx.app.manager.AuthManager
import com.mystx.app.ui.components.MystGradientButton
import com.mystx.app.ui.components.MystTonalButton
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class AuthEntryStage {
    LAUNCH_FLOW,
    AUTH_FORM
}

private enum class SignUpStep {
    DETAILS,       // Step 1: First Name + Email -> Send OTP
    VERIFY_OTP,    // Step 2: Animated OTP V2 auto-verify -> morph to green tick
    SET_PASSWORD   // Step 3: Set Password & Finish
}

@Composable
fun AuthScreen(
    onAuthSuccess: (AuthManager.UserAccount) -> Unit,
    onContinueAsGuest: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var isSignUp by remember { mutableStateOf(false) }
    var entryStage by remember { mutableStateOf(AuthEntryStage.LAUNCH_FLOW) }
    var authenticatedAccount by remember { mutableStateOf<AuthManager.UserAccount?>(null) }

    // Shared / Sign-In fields
    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }

    // Guided Sign-Up state
    var signUpStep by remember { mutableStateOf(SignUpStep.DETAILS) }
    var verifiedSession by remember { mutableStateOf<CloudSession?>(null) }

    // Sign-In OTP & In-App Forgot Password Reset state
    var signInOtpMode by remember { mutableStateOf(false) }
    var isPasswordResetFlow by remember { mutableStateOf(false) }

    // OTP Verification V2 state
    var otpCode by remember { mutableStateOf("") }
    var otpVerifying by remember { mutableStateOf(false) }
    var otpVerified by remember { mutableStateOf(false) }
    var resendCooldown by remember { mutableIntStateOf(0) }

    var isLoading by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }

    LaunchedEffect(resendCooldown) {
        if (resendCooldown > 0) {
            delay(1000L)
            resendCooldown -= 1
        }
    }

    fun sessionToAccount(session: CloudSession): AuthManager.UserAccount {
        val expMs = MystxCloudClient.parseIsoUtcMillis(session.paidUntil)
        val acc = AuthManager.UserAccount(
            uid = session.userId,
            email = session.email,
            displayName = session.displayName.ifBlank { name.trim().ifBlank { session.email.substringBefore("@") } },
            isPro = session.isPaid,
            plan = session.plan.ifBlank { "free" },
            proExpiresAtMillis = expMs
        )
        AccessGateManager.setProStatus(context, acc.isProActive, acc.proExpiresAtMillis)
        return acc
    }

    fun triggerOtpVerify(code: String, forSignUp: Boolean) {
        if (otpVerifying || otpVerified) return
        scope.launch {
            otpVerifying = true
            isError = false
            statusMessage = null
            val res = MystxCloudClient.verifyEmailOtp(context, email, code)
            otpVerifying = false
            res.fold(
                onSuccess = { session ->
                    otpVerified = true
                    verifiedSession = session
                    delay(950L)
                    if (forSignUp || isPasswordResetFlow) {
                        isSignUp = true
                        signInOtpMode = false
                        signUpStep = SignUpStep.SET_PASSWORD
                        password = ""
                        confirmPassword = ""
                        otpCode = ""
                        otpVerified = false
                        statusMessage = null
                    } else {
                        authenticatedAccount = sessionToAccount(session)
                    }
                },
                onFailure = { err ->
                    isError = true
                    otpCode = ""
                    statusMessage = err.message ?: "Invalid or expired code. Try again."
                }
            )
        }
    }

    if (entryStage == AuthEntryStage.LAUNCH_FLOW) {
        MystxWelcomeLaunchFlow(
            onOpenSignIn = {
                isSignUp = false
                signInOtpMode = false
                isPasswordResetFlow = false
                statusMessage = null
                entryStage = AuthEntryStage.AUTH_FORM
            },
            onOpenSignUp = {
                isSignUp = true
                signUpStep = SignUpStep.DETAILS
                isPasswordResetFlow = false
                statusMessage = null
                entryStage = AuthEntryStage.AUTH_FORM
            },
            onContinueAsGuest = onContinueAsGuest
        )
        return
    }

    Box(modifier = Modifier.fillMaxSize()) {
        MystxObsidianVortexCanvas(
            vortexIntensity = 1f,
            dimmed = true
        )
        IconButton(
            onClick = { entryStage = AuthEntryStage.LAUNCH_FLOW },
            modifier = Modifier
                .align(Alignment.TopStart)
                .statusBarsPadding()
                .padding(start = 12.dp, top = 8.dp)
                .clip(CircleShape)
                .background(Color(0xFF031820).copy(alpha = 0.65f))
                .border(1.dp, Color(0xFFB0F2FA).copy(alpha = 0.25f), CircleShape)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "Back to launch screen",
                tint = Color(0xFFE8FDFF)
            )
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(68.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .border(1.dp, Color(0xFFA2F0FA).copy(alpha = 0.42f), RoundedCornerShape(20.dp))
            ) {
                Image(
                    painter = painterResource(id = R.drawable.mystx_identity_hero),
                    contentDescription = "Mystx Crest",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().scale(1.22f)
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            if (authenticatedAccount == null) {
                Text(
                    text = if (isSignUp) "Create your Mystx" else "Hello again",
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFF4FDFF)
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = when {
                        isSignUp && signUpStep == SignUpStep.DETAILS -> "Start with instant 6-digit email OTP verification"
                        isSignUp && signUpStep == SignUpStep.VERIFY_OTP -> "Verify your email to continue"
                        isSignUp && signUpStep == SignUpStep.SET_PASSWORD -> "Almost done — set your password"
                        signInOtpMode -> "Passwordless sign-in with Email OTP"
                        else -> "Sign in to pick up where you left off"
                    },
                    fontSize = 13.5.sp,
                    color = Color(0xFFD2F2F8).copy(alpha = 0.78f),
                    textAlign = TextAlign.Center
                )
            }

            Spacer(modifier = Modifier.height(22.dp))

            val signedIn = authenticatedAccount
            if (signedIn != null) {
                MystxWelcomeBackGlassCard(
                    account = signedIn,
                    onContinue = { onAuthSuccess(signedIn) },
                    onSignOut = {
                        AuthManager.signOut(context)
                        authenticatedAccount = null
                        password = ""
                        statusMessage = null
                    }
                )
            } else {
            MystxLiquidGlassCard(isMorphing = isLoading) {
                // Top Mode Switcher (Sign In / Sign Up)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!isSignUp) {
                        MystGradientButton(
                            text = "Sign In",
                            onClick = {
                                isSignUp = false
                                signInOtpMode = false
                                isPasswordResetFlow = false
                                otpCode = ""
                                otpVerified = false
                                statusMessage = null
                            },
                            modifier = Modifier.weight(1f)
                        )
                        MystTonalButton(
                            text = "Sign Up",
                            onClick = {
                                isSignUp = true
                                signInOtpMode = false
                                isPasswordResetFlow = false
                                signUpStep = SignUpStep.DETAILS
                                otpCode = ""
                                otpVerified = false
                                statusMessage = null
                            },
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        MystTonalButton(
                            text = "Sign In",
                            onClick = {
                                isSignUp = false
                                signInOtpMode = false
                                isPasswordResetFlow = false
                                otpCode = ""
                                otpVerified = false
                                statusMessage = null
                            },
                            modifier = Modifier.weight(1f)
                        )
                        MystGradientButton(
                            text = "Sign Up",
                            onClick = {
                                isSignUp = true
                                statusMessage = null
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                if (isSignUp) {
                    // 3-Step Indicator Bar
                    SignUpStepIndicator(currentStep = signUpStep)
                    Spacer(modifier = Modifier.height(16.dp))

                    when (signUpStep) {
                        SignUpStep.DETAILS -> {
                            MystxGlassInputPill(
                                label = "First Name",
                                value = name,
                                onValueChange = { name = it },
                                leadingIcon = Icons.Rounded.Person,
                                placeholder = "Your name",
                                enabled = !isLoading,
                                showValidCheck = name.trim().length >= 2
                            )
                            Spacer(modifier = Modifier.height(11.dp))
                            MystxGlassInputPill(
                                label = "Email",
                                value = email,
                                onValueChange = { email = it },
                                leadingIcon = Icons.Rounded.Email,
                                placeholder = "you@mystx.in",
                                enabled = !isLoading,
                                showValidCheck = email.trim().contains("@") && email.trim().contains("."),
                                keyboardType = KeyboardType.Email
                            )
                            Spacer(modifier = Modifier.height(14.dp))

                            statusMessage?.let { msg ->
                                StatusBannerText(msg, isError)
                            }

                            if (isLoading) {
                                LoadingSpinnerRow()
                            } else {
                                MystGradientButton(
                                    text = "Send Verification OTP",
                                    onClick = {
                                        val cleanName = name.trim()
                                        val cleanEmail = email.trim()
                                        if (cleanName.length < 2) {
                                            isError = true
                                            statusMessage = "Please enter your name first."
                                        } else if (cleanEmail.isBlank() || !cleanEmail.contains("@")) {
                                            isError = true
                                            statusMessage = "Please enter a valid email address."
                                        } else {
                                            scope.launch {
                                                isLoading = true
                                                statusMessage = null
                                                val res = MystxCloudClient.sendEmailOtp(cleanEmail, cleanName)
                                                isLoading = false
                                                res.fold(
                                                    onSuccess = {
                                                        isError = false
                                                        otpCode = ""
                                                        otpVerified = false
                                                        resendCooldown = 30
                                                        signUpStep = SignUpStep.VERIFY_OTP
                                                        statusMessage = null
                                                    },
                                                    onFailure = { err ->
                                                        isError = true
                                                        statusMessage = err.message ?: "Could not send OTP."
                                                    }
                                                )
                                            }
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                MystxGoogleGlassButton(
                                    enabled = !isLoading,
                                    onClick = {
                                        scope.launch {
                                            isLoading = true
                                            statusMessage = null
                                            val result = AuthManager.signInWithGoogle(context)
                                            isLoading = false
                                            result.fold(
                                                onSuccess = { account -> authenticatedAccount = account },
                                                onFailure = { err ->
                                                    isError = true
                                                    statusMessage = err.message ?: "Google Sign-In failed."
                                                }
                                            )
                                        }
                                    }
                                )
                            }
                        }

                        SignUpStep.VERIFY_OTP -> {
                            AnimatedOtpVerificationV2(
                                email = email.trim(),
                                otpCode = otpCode,
                                onOtpChange = { updated ->
                                    otpCode = updated
                                    if (isError) {
                                        isError = false
                                        statusMessage = null
                                    }
                                    if (updated.length == 6) {
                                        triggerOtpVerify(updated, forSignUp = true)
                                    }
                                },
                                isVerifying = otpVerifying,
                                isVerified = otpVerified,
                                errorMessage = if (isError) statusMessage else null,
                                resendCooldown = resendCooldown,
                                onResend = {
                                    scope.launch {
                                        isLoading = true
                                        val res = MystxCloudClient.sendEmailOtp(email.trim(), name.trim())
                                        isLoading = false
                                        res.fold(
                                            onSuccess = {
                                                isError = false
                                                resendCooldown = 30
                                                statusMessage = "New 6-digit code sent!"
                                            },
                                            onFailure = { err ->
                                                isError = true
                                                statusMessage = err.message ?: "Could not resend OTP."
                                            }
                                        )
                                    }
                                },
                                onChangeEmail = {
                                    signUpStep = SignUpStep.DETAILS
                                    otpCode = ""
                                    otpVerified = false
                                    statusMessage = null
                                }
                            )
                        }

                        SignUpStep.SET_PASSWORD -> {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFF0F766E).copy(alpha = 0.10f))
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Verified",
                                    tint = Color(0xFF0F766E),
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "${email.trim()} verified",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFF0F766E)
                                )
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            OutlinedTextField(
                                value = password,
                                onValueChange = { password = it },
                                label = { Text("Set Password (min 6 chars)") },
                                singleLine = true,
                                enabled = !isLoading,
                                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                trailingIcon = {
                                    IconButton(onClick = { showPassword = !showPassword }) {
                                        Icon(
                                            imageVector = if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                            contentDescription = if (showPassword) "Hide password" else "Show password"
                                        )
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedTextField(
                                value = confirmPassword,
                                onValueChange = { confirmPassword = it },
                                label = { Text("Confirm Password") },
                                singleLine = true,
                                enabled = !isLoading,
                                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                modifier = Modifier.fillMaxWidth()
                            )

                            Spacer(modifier = Modifier.height(14.dp))

                            statusMessage?.let { msg ->
                                StatusBannerText(msg, isError)
                            }

                            if (isLoading) {
                                LoadingSpinnerRow()
                            } else {
                                MystGradientButton(
                                    text = if (isPasswordResetFlow) "Save New Password & Sign In" else "Finish & Enter Mystx",
                                    onClick = {
                                        if (password.length < 6) {
                                            isError = true
                                            statusMessage = "Password must be at least 6 characters."
                                        } else if (password != confirmPassword) {
                                            isError = true
                                            statusMessage = "Passwords do not match."
                                        } else {
                                            scope.launch {
                                                isLoading = true
                                                statusMessage = null
                                                val res = MystxCloudClient.setAccountPassword(
                                                    context = context,
                                                    password = password,
                                                    fullName = name.trim()
                                                )
                                                isLoading = false
                                                res.fold(
                                                    onSuccess = { session ->
                                                        authenticatedAccount = sessionToAccount(session)
                                                    },
                                                    onFailure = { err ->
                                                        isError = true
                                                        statusMessage = err.message ?: "Could not save password."
                                                    }
                                                )
                                            }
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                } else {
                    // SIGN IN TAB
                    if (signInOtpMode) {
                        AnimatedOtpVerificationV2(
                            email = email.trim(),
                            otpCode = otpCode,
                            onOtpChange = { updated ->
                                otpCode = updated
                                if (isError) {
                                    isError = false
                                    statusMessage = null
                                }
                                if (updated.length == 6) {
                                    triggerOtpVerify(updated, forSignUp = false)
                                }
                            },
                            isVerifying = otpVerifying,
                            isVerified = otpVerified,
                            errorMessage = if (isError) statusMessage else null,
                            resendCooldown = resendCooldown,
                            onResend = {
                                scope.launch {
                                    isLoading = true
                                    val res = MystxCloudClient.sendEmailOtp(email.trim())
                                    isLoading = false
                                    res.fold(
                                        onSuccess = {
                                            isError = false
                                            resendCooldown = 30
                                            statusMessage = "New 6-digit code sent!"
                                        },
                                        onFailure = { err ->
                                            isError = true
                                            statusMessage = err.message ?: "Could not resend OTP."
                                        }
                                    )
                                }
                            },
                            onChangeEmail = {
                                signInOtpMode = false
                                isPasswordResetFlow = false
                                otpCode = ""
                                otpVerified = false
                                statusMessage = null
                            }
                        )
                    } else {
                        MystxGlassInputPill(
                            label = "Email",
                            value = email,
                            onValueChange = { email = it },
                            leadingIcon = Icons.Rounded.Email,
                            placeholder = "you@mystx.in",
                            enabled = !isLoading,
                            showValidCheck = email.trim().contains("@") && email.trim().contains("."),
                            keyboardType = KeyboardType.Email
                        )
                        Spacer(modifier = Modifier.height(11.dp))
                        MystxGlassInputPill(
                            label = "Password",
                            value = password,
                            onValueChange = { password = it },
                            leadingIcon = Icons.Rounded.Lock,
                            placeholder = "Enter password",
                            enabled = !isLoading,
                            isPassword = true,
                            showPassword = showPassword,
                            onTogglePassword = { showPassword = !showPassword },
                            keyboardType = KeyboardType.Password
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(
                                enabled = !isLoading,
                                onClick = {
                                    val cleanEmail = email.trim()
                                    if (cleanEmail.isBlank() || !cleanEmail.contains("@")) {
                                        isError = true
                                        statusMessage = "Enter your email above first, then tap Forgot password."
                                    } else {
                                        scope.launch {
                                            isLoading = true
                                            statusMessage = null
                                            val res = MystxCloudClient.sendEmailOtp(cleanEmail)
                                            isLoading = false
                                            res.fold(
                                                onSuccess = {
                                                    isError = false
                                                    isPasswordResetFlow = true
                                                    otpCode = ""
                                                    otpVerified = false
                                                    resendCooldown = 30
                                                    signInOtpMode = true
                                                    statusMessage = null
                                                },
                                                onFailure = { err ->
                                                    isError = true
                                                    statusMessage = err.message ?: "Could not send reset OTP."
                                                }
                                            )
                                        }
                                    }
                                }
                            ) {
                                Text("Forgot password?", fontSize = 12.5.sp, color = Color(0xFFB6ECF4).copy(alpha = 0.82f))
                            }
                        }

                        statusMessage?.let { msg ->
                            StatusBannerText(msg, isError)
                        }

                        MystxMorphingSignInButton(
                            text = "Sign in →",
                            isLoading = isLoading,
                            onClick = {
                                scope.launch {
                                    isLoading = true
                                    statusMessage = null
                                    val result = AuthManager.signInWithEmail(context, email, password)
                                    isLoading = false
                                    result.fold(
                                        onSuccess = { account -> authenticatedAccount = account },
                                        onFailure = { err ->
                                            isError = true
                                            statusMessage = err.message ?: "Authentication failed."
                                        }
                                    )
                                }
                            }
                        )
                        if (!isLoading) {
                            MystxGoogleGlassButton(
                                enabled = !isLoading,
                                onClick = {
                                    scope.launch {
                                        isLoading = true
                                        statusMessage = null
                                        val result = AuthManager.signInWithGoogle(context)
                                        isLoading = false
                                        result.fold(
                                            onSuccess = { account -> authenticatedAccount = account },
                                            onFailure = { err ->
                                                isError = true
                                                statusMessage = err.message ?: "Google Sign-In failed."
                                            }
                                        )
                                    }
                                }
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            TextButton(
                                onClick = {
                                    val cleanEmail = email.trim()
                                    if (cleanEmail.isBlank() || !cleanEmail.contains("@")) {
                                        isError = true
                                        statusMessage = "Enter your email above first."
                                    } else {
                                        scope.launch {
                                            isLoading = true
                                            statusMessage = null
                                            val res = MystxCloudClient.sendEmailOtp(cleanEmail)
                                            isLoading = false
                                            res.fold(
                                                onSuccess = {
                                                    isError = false
                                                    otpCode = ""
                                                    otpVerified = false
                                                    resendCooldown = 30
                                                    signInOtpMode = true
                                                },
                                                onFailure = { err ->
                                                    isError = true
                                                    statusMessage = err.message ?: "Could not send OTP."
                                                }
                                            )
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "Or sign in with 6-digit Email OTP",
                                    fontSize = 12.5.sp,
                                    color = Color(0xFFB8EEF6).copy(alpha = 0.82f)
                                )
                            }
                        }
                    }
                }
            }

            }

            if (authenticatedAccount == null) {
                Spacer(modifier = Modifier.height(14.dp))

                TextButton(
                    enabled = !isLoading && !otpVerifying,
                    onClick = onContinueAsGuest
                ) {
                    Text(
                        text = "Continue as Guest",
                        fontSize = 13.5.sp,
                        color = Color(0xFFD2F2F8).copy(alpha = 0.76f)
                    )
                }
            }
        }
    }
}

@Composable
private fun SignUpStepIndicator(currentStep: SignUpStep) {
    val steps = listOf("1. Details", "2. OTP", "3. Password")
    val activeIdx = currentStep.ordinal
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        steps.forEachIndexed { idx, label ->
            val completed = idx < activeIdx
            val active = idx == activeIdx
            val bg = when {
                completed -> Color(0xFF0F766E)
                active -> Color(0xFF0F766E).copy(alpha = 0.14f)
                else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
            }
            val fg = when {
                completed -> Color.White
                active -> Color(0xFF0F766E)
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(999.dp))
                    .background(bg)
                    .padding(vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (completed) "✓ ${label.substringAfter(". ")}" else label,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = fg,
                    maxLines = 1
                )
            }
        }
    }
}

/**
 * OTP Verification V2 — animated 6-box input with auto-advance,
 * border sweep while checking, and smooth morph into a centered green checkmark on verification.
 */
@Composable
private fun AnimatedOtpVerificationV2(
    email: String,
    otpCode: String,
    onOtpChange: (String) -> Unit,
    isVerifying: Boolean,
    isVerified: Boolean,
    errorMessage: String?,
    resendCooldown: Int,
    onResend: () -> Unit,
    onChangeEmail: () -> Unit
) {
    val focusRequester = remember { FocusRequester() }
    val tealPrimary = Color(0xFF0F766E)
    val emeraldSuccess = Color(0xFF10B981)

    // Sweep index animation while verifying
    val infiniteTransition = rememberInfiniteTransition(label = "otpSweep")
    val sweepPos by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 6f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 720, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "sweepPos"
    )

    // Tick pop animation on verified
    val tickScale = remember { Animatable(0.55f) }
    LaunchedEffect(isVerified) {
        if (isVerified) {
            tickScale.snapTo(0.55f)
            tickScale.animateTo(
                targetValue = 1.08f,
                animationSpec = tween(260, easing = FastOutSlowInEasing)
            )
            tickScale.animateTo(
                targetValue = 1.0f,
                animationSpec = tween(160, easing = FastOutSlowInEasing)
            )
        }
    }

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        AnimatedContent(
            targetState = isVerified,
            transitionSpec = {
                (fadeIn(tween(240)) + scaleIn(initialScale = 0.88f, animationSpec = tween(260)))
                    .togetherWith(fadeOut(tween(180)))
            },
            label = "otpHeader"
        ) { verified ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = if (verified) "You're verified" else "Let's check it's you",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFF4FDFF)
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = if (verified) "Your email is confirmed."
                    else "We emailed a 6-digit code to $email.\nIt checks itself as soon as it's in.",
                    fontSize = 12.5.sp,
                    color = Color(0xFFD2F2F8).copy(alpha = 0.80f),
                    textAlign = TextAlign.Center,
                    lineHeight = 18.sp
                )
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        // Morphing OTP Boxes -> Single Centered Verified Checkmark
        AnimatedContent(
            targetState = isVerified,
            transitionSpec = {
                (fadeIn(tween(280)) + scaleIn(initialScale = 0.65f, animationSpec = tween(320, easing = FastOutSlowInEasing)))
                    .togetherWith(fadeOut(tween(200)))
            },
            label = "otpMorph"
        ) { verified ->
            if (verified) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .scale(tickScale.value)
                        .clip(RoundedCornerShape(18.dp))
                        .background(emeraldSuccess.copy(alpha = 0.14f))
                        .border(2.dp, emeraldSuccess, RoundedCornerShape(18.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = "Verified",
                        tint = emeraldSuccess,
                        modifier = Modifier.size(34.dp)
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { runCatching { focusRequester.requestFocus() } },
                    contentAlignment = Alignment.Center
                ) {
                    // Hidden native text input for seamless keyboard + paste + backspace
                    BasicTextField(
                        value = otpCode,
                        onValueChange = { raw ->
                            if (!isVerifying) {
                                val digits = raw.filter { it.isDigit() }.take(6)
                                onOtpChange(digits)
                            }
                        },
                        enabled = !isVerifying,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        textStyle = TextStyle(color = Color.Transparent, fontSize = 1.sp),
                        cursorBrush = SolidColor(Color.Transparent),
                        modifier = Modifier
                            .focusRequester(focusRequester)
                            .size(1.dp)
                            .alpha(0f)
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
                    ) {
                        for (index in 0 until 6) {
                            val char = otpCode.getOrNull(index)?.toString().orEmpty()
                            val isFocusedBox = !isVerifying && index == otpCode.length.coerceAtMost(5)
                            val isSweepActive = isVerifying && kotlin.math.abs(sweepPos - index) < 0.85f

                            val borderColor by animateColorAsState(
                                targetValue = when {
                                    errorMessage != null -> MaterialTheme.colorScheme.error
                                    isSweepActive -> emeraldSuccess
                                    isFocusedBox -> tealPrimary
                                    char.isNotEmpty() -> tealPrimary.copy(alpha = 0.65f)
                                    else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
                                },
                                animationSpec = tween(180),
                                label = "boxBorder"
                            )
                            val borderWidth by animateDpAsState(
                                targetValue = if (isFocusedBox || isSweepActive) 2.dp else 1.2.dp,
                                animationSpec = tween(150),
                                label = "boxWidth"
                            )
                            val boxBg = when {
                                isSweepActive -> emeraldSuccess.copy(alpha = 0.16f)
                                char.isNotEmpty() -> Color(0xFF0A3240).copy(alpha = 0.72f)
                                else -> Color(0xFF020F15).copy(alpha = 0.58f)
                            }

                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(54.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(boxBg)
                                    .border(borderWidth, borderColor, RoundedCornerShape(14.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                if (char.isNotEmpty()) {
                                    Text(
                                        text = char,
                                        fontSize = 22.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFFF4FDFF)
                                    )
                                } else if (isFocusedBox) {
                                    Box(
                                        modifier = Modifier
                                            .width(2.dp)
                                            .height(22.dp)
                                            .clip(CircleShape)
                                            .background(tealPrimary)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        if (isVerifying) {
            Text(
                text = "Checking your code…",
                fontSize = 12.sp,
                color = tealPrimary,
                fontWeight = FontWeight.Medium
            )
        } else if (!isVerified) {
            errorMessage?.let { err ->
                Text(
                    text = err,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(bottom = 6.dp)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onChangeEmail) {
                    Text("Change email", fontSize = 12.sp)
                }
                TextButton(
                    enabled = resendCooldown == 0,
                    onClick = onResend
                ) {
                    Text(
                        text = if (resendCooldown > 0) "Resend in ${resendCooldown}s" else "Send again",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusBannerText(msg: String, isError: Boolean) {
    Text(
        text = msg,
        fontSize = 12.sp,
        color = if (isError) Color(0xFFFF8A8A) else Color(0xFF8AEAF6),
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
    )
}

@Composable
private fun LoadingSpinnerRow() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
    }
}
