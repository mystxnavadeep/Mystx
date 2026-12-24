package com.mystx.app.api

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.edit
import com.mystx.app.model.GeminiModels
import kotlinx.coroutines.delay
import com.mystx.app.manager.AccessGateManager
import com.mystx.app.manager.AndroidKeystoreCipher
import com.mystx.app.manager.ProExpiryPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

// Offline defaults for the public plan. A verified account may have its own quota.
private const val DEFAULT_DAILY_LIMIT = 50
private const val DEFAULT_MONTHLY_INR = 99
private const val DEFAULT_SIX_MONTH_INR = 549

data class CloudSession(
    val accessToken: String,
    val refreshToken: String,
    val userId: String,
    val email: String,
    val displayName: String,
    val isPaid: Boolean = false,
    val plan: String = "free",
    val paidUntil: String? = null,
    val dailyAiLimit: Int = DEFAULT_DAILY_LIMIT,
    val referralCode: String = ""
)

data class MystxAiUsage(
    val usedToday: Int,
    val dailyLimit: Int,
    val remaining: Int,
    val isProActive: Boolean,
    val isExpired: Boolean,
    val paidUntilLabel: String,
    val usingMystxAi: Boolean
)

data class LiveAppConfig(
    val donateUpi: String = "peedavan630-1@okaxis",
    val proMonthlyInr: Int = DEFAULT_MONTHLY_INR,
    val proSixMonthInr: Int = DEFAULT_SIX_MONTH_INR,
    val dailyAiLimit: Int = DEFAULT_DAILY_LIMIT
) {
    internal fun matchesPlan(plan: String, amount: Int): Boolean = amount > 0 && when (plan) {
        "monthly" -> amount == proMonthlyInr
        "6months" -> amount == proSixMonthInr
        else -> false
    }
}

data class CloudAnnouncement(
    val id: String,
    val kind: String,
    val title: String,
    val body: String,
    val minVersionCode: Int,
    val apkUrl: String?,
    val actionUrl: String? = null,
    val actionLabel: String? = null,
    val imageUrl: String? = null
)

data class CommunityCommandPack(
    val id: String,
    val authorName: String,
    val title: String,
    val category: String,
    val commandJson: String,
    val downloads: Int
)

data class CommunityChatMessage(
    val id: Long,
    val userName: String,
    val message: String,
    val createdAt: String
)

/**
 * Mystx V3 Cloud Client — zero external SDK dependencies.
 * Connects directly to Supabase Auth/Postgres (Mumbai) and Cloudflare Worker Edge (api.mystx.in).
 */
object MystxCloudClient {
    const val SUPABASE_URL = "https://xzcryjliiohoklupopqw.supabase.co"
    const val SUPABASE_PUBLISHABLE_KEY = "sb_publishable_zKTkewhhmIIdymmG-BCETg_6ctOp4KI"
    const val API_BASE_URL = "https://api.mystx.in"

    private const val PREFS_NAME = "mystx_cloud_session"
    private const val KEY_SESSION = "session_blob"

    private val cipher by lazy { AndroidKeystoreCipher() }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // If secure storage is unavailable the signed-in session lasts only for this process.
    private var temporarySession: CloudSession? = null

    @Synchronized
    fun getSession(context: Context): CloudSession? {
        temporarySession?.let { return it }
        val raw = prefs(context).getString(KEY_SESSION, null) ?: return null
        val jsonStr = if (raw.trimStart().startsWith("{")) raw else (cipher.decrypt(raw) ?: return null)
        return try {
            val o = JSONObject(jsonStr)
            val token = o.optString("accessToken")
            val uid = o.optString("userId")
            if (token.isBlank() || uid.isBlank()) return null
            CloudSession(
                accessToken = token,
                refreshToken = o.optString("refreshToken"),
                userId = uid,
                email = o.optString("email"),
                displayName = o.optString("displayName"),
                isPaid = o.optBoolean("isPaid", false),
                plan = o.optString("plan", "free"),
                paidUntil = readPaidUntil(o, "paidUntil"),
                dailyAiLimit = o.optInt("dailyAiLimit", getCachedAppConfig(context).dailyAiLimit),
                referralCode = o.optString("referralCode")
            ).also { session ->
                if (raw.trimStart().startsWith("{")) saveSession(context, session)
            }
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    fun saveSession(context: Context, session: CloudSession) {
        val o = JSONObject().apply {
            put("accessToken", session.accessToken)
            put("refreshToken", session.refreshToken)
            put("userId", session.userId)
            put("email", session.email)
            put("displayName", session.displayName)
            put("isPaid", session.isPaid)
            put("plan", session.plan)
            put("paidUntil", session.paidUntil ?: "")
            put("dailyAiLimit", session.dailyAiLimit)
            put("referralCode", session.referralCode)
        }.toString()
        val encrypted = runCatching { cipher.encrypt(o) }.getOrNull()
        temporarySession = if (encrypted == null) session else null
        prefs(context).edit {
            if (encrypted == null) remove(KEY_SESSION) else putString(KEY_SESSION, encrypted)
        }
    }

    @Synchronized
    fun clearSession(context: Context) {
        temporarySession = null
        prefs(context).edit { remove(KEY_SESSION) }
    }

    private const val PREF_USE_MYSTX_AI = "use_mystx_cloud_ai"
    private const val PREF_USAGE_DATE = "mystx_ai_usage_date"
    private const val PREF_USAGE_COUNT = "mystx_ai_usage_count"

    private fun todayUtcKey(): String {
        val sdf = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("Asia/Kolkata")
        }
        return sdf.format(java.util.Date())
    }

    fun parseIsoUtcMillis(iso: String?): Long {
        return ProExpiryPolicy.parseMillis(iso)
    }

    internal fun readPaidUntil(json: JSONObject, key: String): String? {
        if (!json.has(key) || json.isNull(key)) return null
        // Real JSON null/absence means the legacy no-expiry record. The literal text
        // "null" (or another malformed nonblank value) must still fail validation.
        return json.optString(key).takeIf { it.isNotBlank() }
    }

    fun isProExpired(session: CloudSession?): Boolean {
        if (session == null) return false
        return ProExpiryPolicy.isExpired(session.paidUntil, System.currentTimeMillis())
    }

    fun isProActive(session: CloudSession?): Boolean {
        if (session == null || !session.isPaid) return false
        return ProExpiryPolicy.isActive(session.isPaid, session.paidUntil, System.currentTimeMillis())
    }

    /** A well-formed paid record; AccessGateManager separately enforces its timed lease. */
    fun hasValidProRecord(session: CloudSession?): Boolean = session != null &&
        ProExpiryPolicy.hasValidPaidRecord(session.isPaid, session.paidUntil)

    fun getPreferMystxAi(context: Context): Boolean =
        context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
            .getBoolean(PREF_USE_MYSTX_AI, true)

    fun setPreferMystxAi(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
            .edit { putBoolean(PREF_USE_MYSTX_AI, enabled) }
    }

    fun recordMystxAiUsage(context: Context, serverUsed: Int? = null, serverLimit: Int? = null) {
        val p = prefs(context)
        val today = todayUtcKey()
        val storedDate = p.getString(PREF_USAGE_DATE, "")
        val currentCount = if (storedDate == today) p.getInt(PREF_USAGE_COUNT, 0) else 0
        val nextCount = serverUsed?.coerceAtLeast(0) ?: (currentCount + 1)
        p.edit {
                putString(PREF_USAGE_DATE, today)
                .putInt(PREF_USAGE_COUNT, nextCount)
            }
        if (serverLimit != null && serverLimit > 0) {
            getSession(context)?.let { s ->
                if (s.dailyAiLimit != serverLimit) saveSession(context, s.copy(dailyAiLimit = serverLimit))
            }
        }
    }

    fun getDailyUsage(context: Context): MystxAiUsage {
        val s = getSession(context)
        val expired = isProExpired(s)
        val activePro = isProActive(s)
        val limit = (s?.dailyAiLimit ?: getCachedAppConfig(context).dailyAiLimit).coerceAtLeast(1)
        val p = prefs(context)
        val today = todayUtcKey()
        val used = if (p.getString(PREF_USAGE_DATE, "") == today) p.getInt(PREF_USAGE_COUNT, 0) else 0
        val rem = (limit - used).coerceAtLeast(0)
        val expMs = parseIsoUtcMillis(s?.paidUntil)
        val paidLabel = if (expMs > 0L) {
            val sdf = java.text.SimpleDateFormat("dd MMM yyyy", java.util.Locale.US)
            sdf.format(java.util.Date(expMs))
        } else ""
        val preferMystx = getPreferMystxAi(context)
        return MystxAiUsage(
            usedToday = used,
            dailyLimit = limit,
            remaining = rem,
            isProActive = activePro,
            isExpired = expired,
            paidUntilLabel = paidLabel,
            usingMystxAi = activePro && preferMystx
        )
    }

    /** True ONLY when user has active non-expired Pro AND has selected Mystx AI (not BYOK). */
    fun hasActivePaidCloudAi(context: Context): Boolean {
        val s = getSession(context) ?: return false
        return isProActive(s) && s.accessToken.isNotBlank() && getPreferMystxAi(context)
    }

    /** Compute release APK signing certificate SHA-256 for anti-crack header verification. */
    private fun getApkCertSha256(context: Context): String {
        return try {
            val pm = context.packageManager
            val sigBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val pi = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                pi.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
            } else {
                @Suppress("DEPRECATION")
                val pi = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
                @Suppress("DEPRECATION")
                pi.signatures?.firstOrNull()?.toByteArray()
            } ?: return ""
            MessageDigest.getInstance("SHA-256").digest(sigBytes)
                .joinToString("") { "%02X".format(it) }
        } catch (_: Exception) {
            ""
        }
    }

    private fun httpJson(
        urlStr: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
        onServerTime: ((Long) -> Unit)? = null
    ): Pair<Int, String> {
        var conn: HttpURLConnection? = null
        val requestStarted = SystemClock.elapsedRealtime()
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                if (urlStr == "$API_BASE_URL/payments/submit-utr") instanceFollowRedirects = false
                connectTimeout = 12_000
                readTimeout = 25_000
                setRequestProperty("Content-Type", "application/json")
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
                if (onServerTime != null) {
                    // Only an uncached successful response from this HTTPS endpoint may
                    // repair a clock-sealed Pro lease. A redirect is not a profile result.
                    useCaches = false
                    instanceFollowRedirects = false
                    setRequestProperty("Cache-Control", "no-cache, no-store")
                    setRequestProperty("Pragma", "no-cache")
                }
                if (body != null) {
                    doOutput = true
                    outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (onServerTime != null && code in 200..299 && conn is HttpsURLConnection) {
                val age = conn.getHeaderField("Age")
                val fresh = age.isNullOrBlank() || age.trim().toLongOrNull() == 0L
                val serverDate = ProExpiryPolicy.parseHttpDateMillis(conn.getHeaderField("Date"))
                if (fresh && serverDate > 0L) {
                    // Date has one-second precision. Include the complete request duration
                    // conservatively so transit/body time cannot lengthen a paid lease.
                    val elapsed = (SystemClock.elapsedRealtime() - requestStarted).coerceAtLeast(0L)
                    onServerTime(serverDate + elapsed + 1_000L)
                }
            }
            code to text
        } catch (e: Exception) {
            0 to (e.message ?: "Network error")
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    // 1. Send 6-Digit Email OTP (delivered via Zoho ZeptoMail noreply@mystx.in)
    suspend fun sendEmailOtp(email: String, fullName: String? = null): Result<Unit> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("email", email.trim())
            put("create_user", true)
            if (!fullName.isNullOrBlank()) {
                put("data", JSONObject().apply { put("full_name", fullName.trim()) })
            }
        }.toString()
        val (code, resp) = httpJson(
            urlStr = "$SUPABASE_URL/auth/v1/otp",
            method = "POST",
            headers = mapOf("apikey" to SUPABASE_PUBLISHABLE_KEY),
            body = payload
        )
        if (code in 200..299) Result.success(Unit)
        else Result.failure(Exception(parseError(resp, "Could not send OTP (HTTP $code)")))
    }

    // 2. Verify 6-Digit Email OTP (tries 'email', falls back to 'signup' for fresh accounts)
    suspend fun verifyEmailOtp(context: Context, email: String, otp: String): Result<CloudSession> =
        withContext(Dispatchers.IO) {
            val types = listOf("email", "signup")
            var lastCode = 0
            var lastResp = ""
            for (otpType in types) {
                val payload = JSONObject().apply {
                    put("email", email.trim())
                    put("token", otp.trim())
                    put("type", otpType)
                }.toString()
                val (code, resp) = httpJson(
                    urlStr = "$SUPABASE_URL/auth/v1/verify",
                    method = "POST",
                    headers = mapOf("apikey" to SUPABASE_PUBLISHABLE_KEY),
                    body = payload
                )
                lastCode = code
                lastResp = resp
                if (code in 200..299) {
                    val parsed = parseAuthResponse(context, resp)
                        ?: return@withContext Result.failure(Exception("Could not read login session"))
                    saveSession(context, parsed)
                    val synced = syncProfile(context) ?: parsed
                    return@withContext Result.success(synced)
                }
            }
            Result.failure(Exception(parseError(lastResp, "Invalid or expired OTP (HTTP $lastCode)")))
        }

    // 2b. Set Account Password & Display Name after OTP Verification
    suspend fun setAccountPassword(
        context: Context,
        password: String,
        fullName: String? = null
    ): Result<CloudSession> = withContext(Dispatchers.IO) {
        val current = getSession(context)
            ?: return@withContext Result.failure(Exception("Session expired. Please verify OTP again."))
        val payload = JSONObject().apply {
            put("password", password)
            if (!fullName.isNullOrBlank()) {
                put("data", JSONObject().apply { put("full_name", fullName.trim()) })
            }
        }.toString()
        val (code, resp) = httpJson(
            urlStr = "$SUPABASE_URL/auth/v1/user",
            method = "PUT",
            headers = mapOf(
                "apikey" to SUPABASE_PUBLISHABLE_KEY,
                "Authorization" to "Bearer ${current.accessToken}"
            ),
            body = payload
        )
        if (code !in 200..299) {
            return@withContext Result.failure(Exception(parseError(resp, "Could not set password (HTTP $code)")))
        }
        val updated = if (!fullName.isNullOrBlank()) {
            current.copy(displayName = fullName.trim())
        } else current
        saveSession(context, updated)
        val synced = syncProfile(context) ?: updated
        Result.success(synced)
    }

    // 3. Google Sign-In via ID Token
    suspend fun signInWithGoogleIdToken(context: Context, idToken: String): Result<CloudSession> =
        withContext(Dispatchers.IO) {
            val payload = JSONObject().apply {
                put("provider", "google")
                put("id_token", idToken)
            }.toString()
            val (code, resp) = httpJson(
                urlStr = "$SUPABASE_URL/auth/v1/token?grant_type=id_token",
                method = "POST",
                headers = mapOf("apikey" to SUPABASE_PUBLISHABLE_KEY),
                body = payload
            )
            if (code !in 200..299) {
                return@withContext Result.failure(Exception(parseError(resp, "Google sign-in failed")))
            }
            val parsed = parseAuthResponse(context, resp)
                ?: return@withContext Result.failure(Exception("Invalid Google auth response"))
            saveSession(context, parsed)
            val synced = syncProfile(context) ?: parsed
            Result.success(synced)
        }


    // 3b. Email + Password Sign-In via Supabase Auth
    suspend fun signInWithEmailPassword(context: Context, email: String, password: String): Result<CloudSession> =
        withContext(Dispatchers.IO) {
            val payload = JSONObject().apply {
                put("email", email.trim())
                put("password", password)
            }.toString()
            val (code, resp) = httpJson(
                urlStr = "$SUPABASE_URL/auth/v1/token?grant_type=password",
                method = "POST",
                headers = mapOf("apikey" to SUPABASE_PUBLISHABLE_KEY),
                body = payload
            )
            if (code !in 200..299) {
                return@withContext Result.failure(Exception(parseError(resp, "Invalid email or password")))
            }
            val parsed = parseAuthResponse(context, resp)
                ?: return@withContext Result.failure(Exception("Could not read login session"))
            saveSession(context, parsed)
            val synced = syncProfile(context) ?: parsed
            Result.success(synced)
        }

    // 3c. Email + Password Sign-Up via Supabase Auth
    suspend fun signUpWithEmailPassword(
        context: Context,
        displayName: String,
        email: String,
        password: String
    ): Result<CloudSession> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("email", email.trim())
            put("password", password)
            if (displayName.isNotBlank()) {
                put("data", JSONObject().apply { put("full_name", displayName.trim()) })
            }
        }.toString()
        val (code, resp) = httpJson(
            urlStr = "$SUPABASE_URL/auth/v1/signup",
            method = "POST",
            headers = mapOf("apikey" to SUPABASE_PUBLISHABLE_KEY),
            body = payload
        )
        if (code !in 200..299) {
            return@withContext Result.failure(Exception(parseError(resp, "Could not create account")))
        }
        val parsed = parseAuthResponse(context, resp)
        if (parsed != null) {
            saveSession(context, parsed)
            val synced = syncProfile(context) ?: parsed
            Result.success(synced)
        } else {
            Result.failure(Exception("Verification email sent! Please verify your email or sign in using Email OTP."))
        }
    }

    // 3d. Send Password Reset Email via Supabase Auth (Zoho ZeptoMail SMTP)
    suspend fun sendPasswordReset(email: String): Result<Unit> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("email", email.trim())
        }.toString()
        val (code, resp) = httpJson(
            urlStr = "$SUPABASE_URL/auth/v1/recover",
            method = "POST",
            headers = mapOf("apikey" to SUPABASE_PUBLISHABLE_KEY),
            body = payload
        )
        if (code in 200..299) Result.success(Unit)
        else Result.failure(Exception(parseError(resp, "Could not send password reset email")))
    }

    // Only the authenticated payment API can accept a reference. Never set expiry on-device.
    suspend fun submitUpiPaymentRequest(
        context: Context,
        plan: String,
        amountInr: Int,
        utr: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val session = getSession(context)
            ?: return@withContext Result.failure(Exception("Please sign in first."))
        val config = getCachedAppConfig(context)
        if (!config.matchesPlan(plan, amountInr)) {
            return@withContext Result.failure(Exception("Check the current plan price before submitting your existing UTR."))
        }
        if (!utr.trim().matches(Regex("[A-Za-z0-9]{12,24}"))) {
            return@withContext Result.failure(Exception("Enter a valid payment reference."))
        }
        val workerPayload = JSONObject().apply {
            put("plan", plan)
            put("amount_inr", amountInr)
            put("utr", utr.trim())
        }.toString()
        val (wCode, wResp) = httpJson(
            urlStr = "$API_BASE_URL/payments/submit-utr",
            method = "POST",
            headers = mapOf(
                "Authorization" to "Bearer ${session.accessToken}",
                "X-Mystx-Sig" to getApkCertSha256(context)
            ),
            body = workerPayload
        )
        paymentSubmissionResult(wCode, wResp)
    }

    internal fun paymentSubmissionResult(code: Int, body: String): Result<Unit> {
        val response = runCatching { JSONObject(body) }.getOrNull()
        if (code in 200..299 && response != null && response.isNull("error")) {
            val accepted = when {
                response.has("ok") -> response.optBoolean("ok")
                response.has("success") -> response.optBoolean("success")
                else -> response.optString("status") in setOf("pending", "pending_verification")
            }
            if (accepted) return Result.success(Unit)
        }
        val message = if (code in 400..499 && code != 404) {
            parseError(body, "Payment reference rejected. Check the UTR and your sign-in.")
        } else {
            "Submission not confirmed. Keep your UTR and retry later. Do not pay again."
        }
        return Result.failure(Exception(message))
    }

    // 4. Sync Profile (is_paid, plan, referral_code, daily_ai_limit)
    suspend fun syncProfile(context: Context): CloudSession? = withContext(Dispatchers.IO) {
        val current = getSession(context) ?: return@withContext null
        var serverTime: Long? = null
        var serverTimeReceivedAt = 0L
        val (code, resp) = httpJson(
            urlStr = "$SUPABASE_URL/rest/v1/profiles?id=eq.${current.userId}&select=id,email,display_name,is_paid,plan,paid_until,daily_ai_limit,referral_code",
            method = "GET",
            headers = mapOf(
                "apikey" to SUPABASE_PUBLISHABLE_KEY,
                "Authorization" to "Bearer ${current.accessToken}"
            ),
            onServerTime = { value ->
                serverTime = value
                serverTimeReceivedAt = SystemClock.elapsedRealtime()
            }
        )
        if (code !in 200..299) return@withContext current
        val arr = try { JSONArray(resp) } catch (_: Exception) { return@withContext current }
        val row = arr.optJSONObject(0) ?: return@withContext current
        if (row.optString("id") != current.userId) return@withContext current
        // A response started for a prior account must not restore it after sign-out/switch.
        val latest = getSession(context) ?: return@withContext null
        if (latest.userId != current.userId) return@withContext latest
        val updated = latest.copy(
            displayName = row.optString("display_name").ifBlank { latest.displayName },
            isPaid = row.optBoolean("is_paid", false),
            plan = row.optString("plan", "free"),
            paidUntil = readPaidUntil(row, "paid_until"),
            dailyAiLimit = row.optInt("daily_ai_limit", getCachedAppConfig(context).dailyAiLimit),
            referralCode = row.optString("referral_code")
        )
        saveSession(context, updated)
        val verifiedNow = serverTime?.let {
            it + (SystemClock.elapsedRealtime() - serverTimeReceivedAt).coerceAtLeast(0L)
        }
        AccessGateManager.setProStatus(
            context, hasValidProRecord(updated), parseIsoUtcMillis(updated.paidUntil),
            verifiedServerTimeMillis = verifiedNow
        )
        updated
    }

    /** Refreshes an expired Supabase access token using the stored refresh_token. */
    suspend fun refreshSessionIfNeeded(context: Context): CloudSession? = withContext(Dispatchers.IO) {
        val current = getSession(context) ?: return@withContext null
        if (current.refreshToken.isBlank()) return@withContext null
        val payload = JSONObject().apply {
            put("refresh_token", current.refreshToken)
        }.toString()
        val (code, resp) = httpJson(
            urlStr = "$SUPABASE_URL/auth/v1/token?grant_type=refresh_token",
            method = "POST",
            headers = mapOf("apikey" to SUPABASE_PUBLISHABLE_KEY),
            body = payload
        )
        if (code !in 200..299) return@withContext null
        val parsed = parseAuthResponse(context, resp) ?: return@withContext null
        val merged = parsed.copy(
            isPaid = current.isPaid,
            plan = current.plan,
            paidUntil = current.paidUntil,
            dailyAiLimit = current.dailyAiLimit,
            referralCode = current.referralCode
        )
        saveSession(context, merged)
        merged
    }

    // 5. Built-In Paid AI Proxy (https://api.mystx.in/ai) with automatic 401 JWT refresh
    internal fun providerUnavailable(code: Int, body: String): Boolean {
        if (code == 0 || code in 400..499) return false
        val response = runCatching { JSONObject(body) }.getOrNull() ?: return false
        if ((response.opt("text") as? String)?.isNotBlank() == true) return false
        val message = parseError(body, "")
        return message.contains("all AI providers failed", ignoreCase = true) ||
            message.contains("all providers are temporarily unavailable", ignoreCase = true)
    }

    // Only an explicit provider failure can be retried. Never replay a timeout,
    // quota rejection, or a successful response. Keep both attempts on Mystx.
    internal suspend fun requestCloudText(
        model: String, send: suspend (String) -> Pair<Int, String>
    ): Pair<Int, String> {
        val primary = GeminiModels.sanitize(model)
        val first = send(primary)
        if (!providerUnavailable(first.first, first.second)) return first
        val alternate = GeminiModels.ALL.firstOrNull { it != primary } ?: return first
        delay(500L)
        return send(alternate)
    }

    suspend fun runCloudAi(
        context: Context,
        prompt: String,
        text: String,
        model: String = GeminiModels.DEFAULT
    ): Result<String> = withContext(Dispatchers.IO) {
        val session = getSession(context)
            ?: return@withContext Result.failure(Exception("Sign in to use Mystx Built-in AI"))
        val request = AiPrompts.request(prompt, text)
        val sig = getApkCertSha256(context)
        var token = session.accessToken
        var refreshed = false
        val (code, resp) = requestCloudText(model) { selected ->
            val payload = JSONObject().apply {
                put("prompt", request.system)
                put("text", request.input)
                put("model", selected)
            }.toString()
            fun send() = httpJson(
                urlStr = "$API_BASE_URL/ai",
                method = "POST",
                headers = mapOf("Authorization" to "Bearer $token", "X-Mystx-Sig" to sig),
                body = payload
            )
            val result = send()
            if (result.first == 401 && !refreshed) {
                refreshed = true
                val updated = refreshSessionIfNeeded(context)
                if (updated != null && updated.userId == session.userId) {
                    token = updated.accessToken
                    send()
                } else result
            } else result
        }
        if (providerUnavailable(code, resp)) {
            return@withContext Result.failure(Exception(
                "Mystx AI is unavailable. Retry later or choose your own key in Mystx."
            ))
        }
        if (code in 200..299) {
            val json = try { JSONObject(resp) } catch (_: Exception) { null }
            val out = (json?.opt("text") as? String).orEmpty().trim()
            val usedFromServer = when {
                json?.has("used_today") == true -> json.optInt("used_today", -1)
                json?.has("used") == true -> json.optInt("used", -1)
                else -> -1
            }.takeIf { it >= 0 }
            val limitFromServer = json?.optInt("daily_limit", json.optInt("limit", -1))?.takeIf { it > 0 }
            if (out.isNotBlank()) {
                recordMystxAiUsage(context, usedFromServer, limitFromServer)
                Result.success(out)
            } else {
                Result.failure(Exception("Empty AI response"))
            }
        } else {
            Result.failure(Exception(parseError(resp, "Mystx AI error (HTTP $code)")))
        }
    }


    fun getCachedAppConfig(context: Context): LiveAppConfig {
        val p = prefs(context)
        return LiveAppConfig(
            donateUpi = p.getString("live_donate_upi", "peedavan630-1@okaxis").orEmpty().ifBlank { "peedavan630-1@okaxis" },
            proMonthlyInr = p.getInt("live_pro_monthly_inr", DEFAULT_MONTHLY_INR).coerceAtLeast(1),
            proSixMonthInr = p.getInt("live_pro_six_month_inr", DEFAULT_SIX_MONTH_INR).coerceAtLeast(1),
            dailyAiLimit = p.getInt("live_daily_ai_limit", DEFAULT_DAILY_LIMIT).coerceAtLeast(1)
        )
    }

    fun getCachedDonateUpi(context: Context): String = getCachedAppConfig(context).donateUpi

    suspend fun fetchLiveAppConfig(context: Context): LiveAppConfig = withContext(Dispatchers.IO) {
        val (code, resp) = httpJson("$API_BASE_URL/app-config")
        if (code in 200..299) {
            try {
                val o = JSONObject(resp)
                if (!o.optBoolean("ok", true)) return@withContext getCachedAppConfig(context)
                val cached = getCachedAppConfig(context)
                val upi = o.optString("donate_upi", cached.donateUpi).trim().ifBlank { cached.donateUpi }
                val monthly = o.optInt("pro_monthly_inr", cached.proMonthlyInr).takeIf { it > 0 } ?: cached.proMonthlyInr
                val sixMo = o.optInt("pro_six_month_inr", cached.proSixMonthInr).takeIf { it > 0 } ?: cached.proSixMonthInr
                val limit = o.optInt("daily_ai_limit", cached.dailyAiLimit).takeIf { it > 0 } ?: cached.dailyAiLimit
                prefs(context).edit {
                        putString("live_donate_upi", upi)
                        .putInt("live_pro_monthly_inr", monthly)
                        .putInt("live_pro_six_month_inr", sixMo)
                        .putInt("live_daily_ai_limit", limit)
                    }
                return@withContext LiveAppConfig(upi, monthly, sixMo, limit)
            } catch (_: Exception) {}
        }
        getCachedAppConfig(context)
    }

    suspend fun fetchAppConfig(context: Context): String = fetchLiveAppConfig(context).donateUpi

    fun hasClaimedReferral(context: Context): Boolean =
        prefs(context).getBoolean("referral_claimed_once", false)

    fun markReferralClaimed(context: Context) {
        prefs(context).edit { putBoolean("referral_claimed_once", true) }
    }

    fun hasSeenPopup(context: Context, announcementId: String): Boolean =
        prefs(context).getString("last_seen_popup_id", "") == announcementId

    fun markPopupSeen(context: Context, announcementId: String) {
        prefs(context).edit { putString("last_seen_popup_id", announcementId) }
    }

    /** Lightweight fire-and-forget BYOK usage ping for Admin Monitor (never blocks commands). */
    fun pingByokUsageAsync(context: Context, provider: String) {
        if (!context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getBoolean(com.mystx.app.model.PrefKeys.USAGE_REPORTS, false)) return
        val appCtx = context.applicationContext
        Thread {
            try {
                val session = getSession(appCtx)
                val headers = buildMap {
                    if (session != null && session.accessToken.isNotBlank()) {
                        put("Authorization", "Bearer ${session.accessToken}")
                    }
                }
                val body = JSONObject().apply {
                    put("mode", "byok")
                    put("provider", provider)
                }.toString()
                httpJson("$API_BASE_URL/telemetry/byok", method = "POST", headers = headers, body = body)
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true }.start()
    }

    // 6. Live Announcements & Update News (edge-cached at api.mystx.in)
    suspend fun fetchAnnouncements(): List<CloudAnnouncement> = withContext(Dispatchers.IO) {
        val (code, resp) = httpJson("$API_BASE_URL/announcements")
        if (code !in 200..299) return@withContext emptyList()
        try {
            val obj = JSONObject(resp)
            val arr = obj.optJSONArray("announcements") ?: obj.optJSONArray("items") ?: return@withContext emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val a = arr.optJSONObject(i) ?: continue
                    add(
                        CloudAnnouncement(
                            id = a.optString("id"),
                            kind = a.optString("kind", "news"),
                            title = a.optString("title"),
                            body = a.optString("body"),
                            minVersionCode = a.optInt("min_version_code", 0),
                            apkUrl = a.optString("apk_url").ifBlank { null },
                            actionUrl = a.optString("action_url", a.optString("link_url")).ifBlank { null },
                            actionLabel = a.optString("action_label").ifBlank { null },
                            imageUrl = a.optString("image_url").ifBlank { null }
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    // 7. Mystx Community Command Packs
    suspend fun fetchCommunityCommands(): List<CommunityCommandPack> = withContext(Dispatchers.IO) {
        val (code, resp) = httpJson(
            urlStr = "$SUPABASE_URL/rest/v1/community_commands?select=id,author_name,title,category,command_json,downloads&order=created_at.desc&limit=40",
            headers = mapOf("apikey" to SUPABASE_PUBLISHABLE_KEY)
        )
        if (code !in 200..299) return@withContext emptyList()
        try {
            val arr = JSONArray(resp)
            buildList {
                for (i in 0 until arr.length()) {
                    val c = arr.optJSONObject(i) ?: continue
                    add(
                        CommunityCommandPack(
                            id = c.optString("id"),
                            authorName = c.optString("author_name", "Mystx User"),
                            title = c.optString("title"),
                            category = c.optString("category", "General"),
                            commandJson = c.opt("command_json")?.toString().orEmpty(),
                            downloads = c.optInt("downloads", 0)
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun publishCommunityCommand(
        context: Context,
        title: String,
        category: String,
        commandJson: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val session = getSession(context)
            ?: return@withContext Result.failure(Exception("Sign in to share commands"))
        val payload = JSONObject().apply {
            put("author_id", session.userId)
            put("author_name", session.displayName.ifBlank { session.email.substringBefore("@") })
            put("title", title.trim().take(80))
            put("category", category.trim().ifBlank { "General" })
            put("command_json", JSONArray(commandJson))
        }.toString()
        val (code, resp) = httpJson(
            urlStr = "$SUPABASE_URL/rest/v1/community_commands",
            method = "POST",
            headers = mapOf(
                "apikey" to SUPABASE_PUBLISHABLE_KEY,
                "Authorization" to "Bearer ${session.accessToken}"
            ),
            body = payload
        )
        if (code in 200..299) Result.success(Unit)
        else Result.failure(Exception(parseError(resp, "Could not publish pack")))
    }

    // 8. Mystx Community Live Chat
    suspend fun fetchCommunityChat(): List<CommunityChatMessage> = withContext(Dispatchers.IO) {
        val (code, resp) = httpJson(
            urlStr = "$SUPABASE_URL/rest/v1/community_chat?select=id,user_name,message,created_at&order=created_at.desc&limit=50",
            headers = mapOf("apikey" to SUPABASE_PUBLISHABLE_KEY)
        )
        if (code !in 200..299) return@withContext emptyList()
        try {
            val arr = JSONArray(resp)
            buildList {
                for (i in arr.length() - 1 downTo 0) {
                    val m = arr.optJSONObject(i) ?: continue
                    add(
                        CommunityChatMessage(
                            id = m.optLong("id"),
                            userName = m.optString("user_name", "User"),
                            message = m.optString("message"),
                            createdAt = m.optString("created_at")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun sendCommunityMessage(context: Context, message: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            val session = getSession(context)
                ?: return@withContext Result.failure(Exception("Sign in to chat"))
            val payload = JSONObject().apply {
                put("user_id", session.userId)
                put("user_name", session.displayName.ifBlank { session.email.substringBefore("@") })
                put("message", message.trim().take(500))
            }.toString()
            val (code, resp) = httpJson(
                urlStr = "$SUPABASE_URL/rest/v1/community_chat",
                method = "POST",
                headers = mapOf(
                    "apikey" to SUPABASE_PUBLISHABLE_KEY,
                    "Authorization" to "Bearer ${session.accessToken}"
                ),
                body = payload
            )
            if (code in 200..299) Result.success(Unit)
            else Result.failure(Exception(parseError(resp, "Could not send message")))
        }

    // 9. Claim Referral Code
    suspend fun claimReferralCode(context: Context, referralCode: String): Result<String> =
        withContext(Dispatchers.IO) {
            val session = getSession(context)
                ?: return@withContext Result.failure(Exception("Sign in first to claim a referral code"))
            val payload = JSONObject().apply {
                put("code", referralCode.trim().uppercase())
            }.toString()
            val (code, resp) = httpJson(
                urlStr = "$API_BASE_URL/referrals/claim",
                method = "POST",
                headers = mapOf("Authorization" to "Bearer ${session.accessToken}"),
                body = payload
            )
            if (code in 200..299) {
                Result.success(try { JSONObject(resp).optString("message", "Referral applied!") } catch (_: Exception) { "Referral applied!" })
            } else {
                Result.failure(Exception(parseError(resp, "Could not apply referral code")))
            }
        }

    private fun parseAuthResponse(context: Context, resp: String): CloudSession? {
        return try {
            val o = JSONObject(resp)
            val access = o.optString("access_token")
            val refresh = o.optString("refresh_token")
            val user = o.optJSONObject("user") ?: return null
            val uid = user.optString("id")
            val email = user.optString("email")
            val meta = user.optJSONObject("user_metadata")
            val name = meta?.optString("full_name").orEmpty().ifBlank { email.substringBefore("@") }
            if (access.isBlank() || uid.isBlank()) return null
            CloudSession(access, refresh, uid, email, name, dailyAiLimit = getCachedAppConfig(context).dailyAiLimit)
        } catch (_: Exception) {
            null
        }
    }

    private fun parseError(resp: String, fallback: String): String {
        return try {
            val o = JSONObject(resp)
            o.optString("error_description")
                .ifBlank { o.optString("msg") }
                .ifBlank { o.optString("error") }
                .ifBlank { o.optString("message") }
                .ifBlank { fallback }
        } catch (_: Exception) {
            fallback
        }
    }
}
