package com.mystx.app.service

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.ContactsContract
import com.mystx.app.model.MystxVaultStore
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.pow

/**
 * Zero-API, 0ms OS-level Power Engine for Mystx:
 * - Inline Math Calculator (`450*12=`, `2400/4=`, `18% of 1499=`)
 * - `!` Instant Actions (`!numsave1234567890name`, `!freefire`, `!wa 9876543210`, `!timer 10m`, `!yt <q>`, `!maps <q>`, `!flash`)
 * - `@` Live Dynamic Variables (`@date`, `@time`, `@split 2400/4`)
 * - Zero-AI Text Power Tools (`cleanTrackingLinks`, `toTitleCase`, `cleanSpaces`)
 */
object MystxPowerEngine {

    @Volatile
    private var torchEnabled = false

    // =========================================================================
    // 1. 0ms Inline Math Calculator (`=` Trigger)
    // =========================================================================

    data class InlineReplaceResult(
        val matchStart: Int,
        val replacement: String
    )

    fun tryEvaluateInlineMath(text: String): InlineReplaceResult? {
        if (!text.endsWith("=") || text.length < 4) return null
        val beforeEq = text.dropLast(1)

        // Pattern A: "18% of 1499="
        val pctRegex = Regex("""(\d+(?:\.\d+)?)\s*%\s*of\s*(\d+(?:\.\d+)?)\s*$""", RegexOption.IGNORE_CASE)
        pctRegex.find(beforeEq)?.let { m ->
            val pct = m.groupValues[1].toDoubleOrNull() ?: return null
            val base = m.groupValues[2].toDoubleOrNull() ?: return null
            val ans = (pct / 100.0) * base
            return InlineReplaceResult(m.range.first, formatNumber(ans))
        }

        // Pattern B: Standard arithmetic expression ending with "=" (must contain at least one operator)
        val exprRegex = Regex("""([0-9]+(?:\.[0-9]+)?(?:\s*[+\-*/^]\s*[0-9]+(?:\.[0-9]+)?)+)\s*$""")
        val match = exprRegex.find(beforeEq) ?: return null
        val expr = match.groupValues[1]
        val value = evaluateExpression(expr) ?: return null
        return InlineReplaceResult(match.range.first, formatNumber(value))
    }

    private fun evaluateExpression(expr: String): Double? {
        return try {
            val s = expr.replace(" ", "")
            val parser = object {
                var pos = 0

                fun parseExpression(): Double {
                    var x = parseTerm()
                    while (pos < s.length) {
                        when (s[pos]) {
                            '+' -> { pos++; x += parseTerm() }
                            '-' -> { pos++; x -= parseTerm() }
                            else -> break
                        }
                    }
                    return x
                }

                fun parseTerm(): Double {
                    var x = parsePower()
                    while (pos < s.length) {
                        when (s[pos]) {
                            '*' -> { pos++; x *= parsePower() }
                            '/' -> {
                                pos++
                                val d = parsePower()
                                if (d == 0.0) throw ArithmeticException("div0")
                                x /= d
                            }
                            else -> break
                        }
                    }
                    return x
                }

                fun parsePower(): Double {
                    var x = parseFactor()
                    if (pos < s.length && s[pos] == '^') {
                        pos++
                        x = x.pow(parsePower())
                    }
                    return x
                }

                fun parseFactor(): Double {
                    val start = pos
                    while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) pos++
                    if (start == pos) throw IllegalArgumentException("Expected number")
                    return s.substring(start, pos).toDouble()
                }
            }

            val result = parser.parseExpression()
            if (parser.pos != s.length || result.isNaN() || result.isInfinite()) null else result
        } catch (_: Exception) {
            null
        }
    }

    private fun formatNumber(value: Double): String {
        val df = DecimalFormat("#,##0.##")
        return df.format(value)
    }

    // =========================================================================
    // 2. Live `@` Instant Dynamic Variables (`@date`, `@time`, `@split`)
    // =========================================================================

    fun tryExpandInstantAtVariable(text: String, vaultStore: MystxVaultStore): InlineReplaceResult? {
        // Must end with a trailing space so we don't fire prematurely while typing
        if (!text.endsWith(" ")) return null
        val trimmed = text.dropLast(1)

        // @split 2400/4
        val splitRegex = Regex("""@split\s+(\d+(?:\.\d+)?)\s*/\s*(\d+)\s*$""", RegexOption.IGNORE_CASE)
        splitRegex.find(trimmed)?.let { m ->
            val total = m.groupValues[1].toDoubleOrNull() ?: return null
            val people = m.groupValues[2].toIntOrNull()?.takeIf { it > 0 } ?: return null
            val each = total / people
            val upi = vaultStore.getDefaultUpiId()
            val upiSuffix = if (!upi.isNullOrBlank()) " · Pay: $upi" else ""
            val msg = "Total ₹${formatNumber(total)} ÷ $people = ₹${formatNumber(each)} each$upiSuffix "
            return InlineReplaceResult(m.range.first, msg)
        }

        val lastSpace = trimmed.indexOfLast { it.isWhitespace() }
        val token = if (lastSpace >= 0) trimmed.substring(lastSpace + 1) else trimmed
        val startIdx = if (lastSpace >= 0) lastSpace + 1 else 0

        return when (token.lowercase(Locale.ROOT)) {
            "@date" -> InlineReplaceResult(
                startIdx,
                SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(Date()) + " "
            )
            "@time" -> InlineReplaceResult(
                startIdx,
                SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date()) + " "
            )
            "@now" -> InlineReplaceResult(
                startIdx,
                SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()).format(Date()) + " "
            )
            else -> null
        }
    }

    // =========================================================================
    // 3. `!` Instant Actions & App Launcher (triggers on trailing space)
    // =========================================================================

    data class BangActionResult(
        val matchStart: Int,
        val statusToast: String
    )

    fun tryExecuteBangAction(context: Context, text: String): BangActionResult? {
        if (!text.endsWith(" ")) return null
        val trimmed = text.dropLast(1)
        val bangIdx = trimmed.lastIndexOf('!')
        if (bangIdx < 0) return null
        if (bangIdx > 0 && !trimmed[bangIdx - 1].isWhitespace()) return null

        val cmd = trimmed.substring(bangIdx).trim()
        if (cmd.length < 3) return null

        // 1. !numsave1234567890name  OR  !numsave 1234567890 nava
        val numSaveRegex = Regex("""^!numsave\s*([+0-9]{7,15})\s*(.+)$""", RegexOption.IGNORE_CASE)
        numSaveRegex.find(cmd)?.let { m ->
            val phone = m.groupValues[1].trim()
            val name = m.groupValues[2].trim()
            if (name.isNotBlank()) {
                val intent = Intent(ContactsContract.Intents.Insert.ACTION).apply {
                    type = ContactsContract.RawContacts.CONTENT_TYPE
                    putExtra(ContactsContract.Intents.Insert.PHONE, phone)
                    putExtra(ContactsContract.Intents.Insert.NAME, name)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (safeStartActivity(context, intent)) {
                    return BangActionResult(bangIdx, "Save contact: $name ($phone)")
                }
            }
            return null
        }

        // 2. !wa 9876543210 (Direct WhatsApp without saving number)
        val waRegex = Regex("""^!wa\s*([+0-9]{10,15})$""", RegexOption.IGNORE_CASE)
        waRegex.find(cmd)?.let { m ->
            val digits = m.groupValues[1].filter { it.isDigit() }
            val fullNum = if (digits.length == 10) "91$digits" else digits
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$fullNum")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (safeStartActivity(context, intent)) {
                return BangActionResult(bangIdx, "Opening WhatsApp chat…")
            }
            return null
        }

        // 3. !timer 10m / !timer 30s / !timer 1h
        val timerRegex = Regex("""^!timer\s+(\d+)\s*([smh])$""", RegexOption.IGNORE_CASE)
        timerRegex.find(cmd)?.let { m ->
            val amount = m.groupValues[1].toIntOrNull() ?: return null
            val unit = m.groupValues[2].lowercase(Locale.ROOT)
            val seconds = when (unit) {
                "s" -> amount
                "m" -> amount * 60
                "h" -> amount * 3600
                else -> amount * 60
            }
            val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (safeStartActivity(context, intent)) {
                return BangActionResult(bangIdx, "Timer set: $amount$unit")
            }
            return null
        }

        // 4. !yt <query>
        if (cmd.startsWith("!yt ", ignoreCase = true) && cmd.length > 5) {
            val q = Uri.encode(cmd.substring(4).trim())
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$q")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (safeStartActivity(context, intent)) {
                return BangActionResult(bangIdx, "Searching YouTube…")
            }
            return null
        }

        // 5. !maps <place>
        if (cmd.startsWith("!maps ", ignoreCase = true) && cmd.length > 7) {
            val q = Uri.encode(cmd.substring(6).trim())
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$q")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (safeStartActivity(context, intent)) {
                return BangActionResult(bangIdx, "Opening Maps…")
            }
            return null
        }

        // 6. !flash (Toggle Flashlight)
        if (cmd.equals("!flash", ignoreCase = true)) {
            val ok = toggleFlashlight(context)
            return if (ok) {
                BangActionResult(bangIdx, if (torchEnabled) "Flashlight ON" else "Flashlight OFF")
            } else null
        }

        // 7. !<appname> Instant Fuzzy App Launcher (e.g., !freefire, !bgmi, !insta, !youtube, !phonepe)
        val appQuery = cmd.removePrefix("!").trim()
        if (appQuery.length >= 2 && !appQuery.contains('\n')) {
            val launchedName = launchInstalledAppByQuery(context, appQuery)
            if (launchedName != null) {
                return BangActionResult(bangIdx, "Launching $launchedName")
            }
        }

        return null
    }

    private fun launchInstalledAppByQuery(context: Context, rawQuery: String): String? {
        val query = rawQuery.lowercase(Locale.ROOT).replace(" ", "")
        val alias = APP_ALIASES[query] ?: query
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = try {
            pm.queryIntentActivities(mainIntent, 0)
        } catch (_: Exception) {
            emptyList()
        }

        var bestPkg: String? = null
        var bestLabel: String? = null
        var bestScore = 0

        for (ri in apps) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (pkg == context.packageName) continue
            val label = ri.loadLabel(pm)?.toString().orEmpty()
            val normLabel = label.lowercase(Locale.ROOT).replace(" ", "")
            val normPkg = pkg.lowercase(Locale.ROOT)

            val score = when {
                normLabel == alias || normLabel == query -> 100
                normLabel.startsWith(alias) || normLabel.startsWith(query) -> 85
                normLabel.contains(alias) || normLabel.contains(query) -> 70
                normPkg.contains(alias) -> 55
                else -> 0
            }
            if (score > bestScore) {
                bestScore = score
                bestPkg = pkg
                bestLabel = label
            }
        }

        if (bestPkg != null && bestScore >= 55) {
            val launchIntent = pm.getLaunchIntentForPackage(bestPkg)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (launchIntent != null && safeStartActivity(context, launchIntent)) {
                return bestLabel ?: bestPkg
            }
        }
        return null
    }

    private fun toggleFlashlight(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return false
            val cameraId = cm.cameraIdList.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return false
            torchEnabled = !torchEnabled
            cm.setTorchMode(cameraId, torchEnabled)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun safeStartActivity(context: Context, intent: Intent): Boolean {
        return try {
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    // =========================================================================
    // 4. Zero-AI Text Power Tools
    // =========================================================================

    fun cleanTrackingLinks(text: String): String {
        val urlRegex = Regex("""https?://[^\s]+""")
        return urlRegex.replace(text) { m ->
            try {
                val uri = Uri.parse(m.value)
                val cleanParams = uri.queryParameterNames.filterNot { p ->
                    val lp = p.lowercase(Locale.ROOT)
                    lp.startsWith("utm_") || lp in TRACKING_PARAMS
                }
                val builder = uri.buildUpon().clearQuery()
                cleanParams.forEach { p ->
                    uri.getQueryParameter(p)?.let { v -> builder.appendQueryParameter(p, v) }
                }
                builder.build().toString()
            } catch (_: Exception) {
                m.value
            }
        }
    }

    fun toTitleCase(text: String): String =
        text.split(Regex("""\s+""")).joinToString(" ") { w ->
            w.lowercase(Locale.ROOT).replaceFirstChar {
                if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString()
            }
        }

    fun cleanExtraSpaces(text: String): String =
        text.replace(Regex("""[ \t]+"""), " ").replace(Regex("""\n{3,}"""), "\n\n").trim()

    private val TRACKING_PARAMS = setOf("igsh", "igshid", "si", "fbclid", "gclid", "ref", "ref_", "feature", "s", "t")

    private val APP_ALIASES = mapOf(
        "ff" to "freefire",
        "freefireindia" to "freefire",
        "freefiremax" to "freefire",
        "wa" to "whatsapp",
        "insta" to "instagram",
        "ig" to "instagram",
        "yt" to "youtube",
        "tg" to "telegram",
        "gpay" to "googlepay",
        "pp" to "phonepe",
        "bgmi" to "battlegrounds"
    )
}
