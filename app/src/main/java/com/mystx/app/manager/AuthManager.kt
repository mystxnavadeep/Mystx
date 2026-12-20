package com.mystx.app.manager

import android.content.Context
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.mystx.app.api.CloudSession
import com.mystx.app.api.MystxCloudClient
import kotlinx.coroutines.CancellationException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Mystx V3 Auth & Pro-Status Manager backed 100% by Supabase Auth + Postgres
 * via [MystxCloudClient] (zero Firebase Auth / zero Firestore).
 */
object AuthManager {

    data class UserAccount(
        val uid: String,
        val email: String,
        val displayName: String,
        val isPro: Boolean = false,
        val plan: String = "free",
        val proExpiresAtMillis: Long = 0L
    ) {
        val isProActive: Boolean
            get() = isPro && (proExpiresAtMillis == 0L || proExpiresAtMillis > System.currentTimeMillis())
    }

    /** Supabase backend is always configured directly inside MystxCloudClient. */
    fun isFirebaseConfigured(@Suppress("UNUSED_PARAMETER") context: Context): Boolean = true

    fun currentUser(context: Context): UserAccount? {
        val session = MystxCloudClient.getSession(context) ?: return null
        return session.toUserAccount()
    }

    suspend fun signInWithEmail(
        context: Context,
        email: String,
        password: String
    ): Result<UserAccount> {
        val cleanEmail = email.trim()
        if (cleanEmail.isEmpty() || password.isEmpty()) {
            return Result.failure(IllegalArgumentException("Email and password are required."))
        }
        return try {
            val res = MystxCloudClient.signInWithEmailPassword(context, cleanEmail, password)
            res.map { session ->
                val acc = session.toUserAccount()
                AccessGateManager.setProStatus(context, acc.isProActive, acc.proExpiresAtMillis)
                acc
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(Exception(friendlyAuthError(e)))
        }
    }

    suspend fun signUpWithEmail(
        context: Context,
        name: String,
        email: String,
        password: String
    ): Result<UserAccount> {
        val cleanName = name.trim()
        val cleanEmail = email.trim()
        if (cleanEmail.isEmpty() || !cleanEmail.contains("@")) {
            return Result.failure(IllegalArgumentException("Please enter a valid email address."))
        }
        if (password.length < 6) {
            return Result.failure(IllegalArgumentException("Password must be at least 6 characters."))
        }
        return try {
            val res = MystxCloudClient.signUpWithEmailPassword(context, cleanName, cleanEmail, password)
            res.map { session ->
                val acc = session.toUserAccount()
                AccessGateManager.setProStatus(context, acc.isProActive, acc.proExpiresAtMillis)
                acc
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(Exception(friendlyAuthError(e)))
        }
    }

    private fun googleWebClientId(context: Context): String {
        val resId = context.resources.getIdentifier("default_web_client_id", "string", context.packageName)
        return if (resId != 0) context.getString(resId) else ""
    }

    fun supportsGoogleSignIn(context: Context) = googleWebClientId(context).isNotBlank()

    /**
     * Native Android Credential Manager Google Sign-In -> exchanges Google ID token
     * directly with Supabase Auth (`/auth/v1/token?grant_type=id_token`).
     */
    suspend fun signInWithGoogle(context: Context): Result<UserAccount> {
        val webClientId = googleWebClientId(context)
        if (webClientId.isBlank()) {
            return Result.failure(
                IllegalStateException("Google Web Client ID is missing. Check default_web_client_id in strings/google-services.json.")
            )
        }
        return try {
            val googleIdOption = GetGoogleIdOption.Builder()
                .setFilterByAuthorizedAccounts(false)
                .setServerClientId(webClientId)
                .setAutoSelectEnabled(false)
                .build()
            val request = GetCredentialRequest.Builder()
                .addCredentialOption(googleIdOption)
                .build()
            val credentialManager = CredentialManager.create(context)
            val response = credentialManager.getCredential(context, request)
            val googleIdTokenCredential = GoogleIdTokenCredential.createFrom(response.credential.data)

            val res = MystxCloudClient.signInWithGoogleIdToken(context, googleIdTokenCredential.idToken)
            res.map { session ->
                val acc = session.toUserAccount()
                AccessGateManager.setProStatus(context, acc.isProActive, acc.proExpiresAtMillis)
                acc
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: GetCredentialCancellationException) {
            Result.failure(IllegalStateException("Google Sign-In cancelled."))
        } catch (e: Exception) {
            Result.failure(Exception(friendlyAuthError(e)))
        }
    }

    suspend fun sendPasswordReset(
        @Suppress("UNUSED_PARAMETER") context: Context,
        email: String
    ): Result<Unit> {
        val cleanEmail = email.trim()
        if (cleanEmail.isEmpty() || !cleanEmail.contains("@")) {
            return Result.failure(IllegalArgumentException("Enter your email first to receive a reset link."))
        }
        return try {
            MystxCloudClient.sendPasswordReset(cleanEmail)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(Exception(friendlyAuthError(e)))
        }
    }

    suspend fun fetchUserProfile(context: Context): Result<UserAccount> {
        val current = MystxCloudClient.getSession(context)
            ?: return Result.failure(IllegalStateException("Not signed in"))
        return try {
            val synced = MystxCloudClient.syncProfile(context) ?: current
            val acc = synced.toUserAccount()
            AccessGateManager.setProStatus(context, acc.isProActive, acc.proExpiresAtMillis)
            Result.success(acc)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun signOut(context: Context) {
        AccessGateManager.setProStatus(context, false)
        MystxCloudClient.clearSession(context)
    }

    private fun CloudSession.toUserAccount(): UserAccount = UserAccount(
        uid = userId,
        email = email,
        displayName = displayName.ifBlank { email.substringBefore("@") },
        isPro = isPaid,
        plan = plan.ifBlank { "free" },
        proExpiresAtMillis = parseIsoMillis(paidUntil)
    )

    private fun parseIsoMillis(iso: String?): Long {
        if (iso.isNullOrBlank()) return 0L
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'"
        )
        for (p in patterns) {
            try {
                val sdf = SimpleDateFormat(p, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                val parsed = sdf.parse(iso)?.time
                if (parsed != null) return parsed
            } catch (_: Exception) {
            }
        }
        return 0L
    }

    private fun friendlyAuthError(e: Exception): String {
        val msg = e.message.orEmpty()
        return when {
            msg.contains("Invalid login credentials", ignoreCase = true) ->
                "Invalid email or password."
            msg.contains("User already registered", ignoreCase = true) ->
                "An account with this email already exists. Try signing in or using Email OTP."
            msg.contains("network", ignoreCase = true) || msg.contains("Unable to resolve host", ignoreCase = true) ->
                "Network error. Please check your internet connection."
            else -> msg.ifBlank { "Authentication failed. Please try again." }
        }
    }
}
