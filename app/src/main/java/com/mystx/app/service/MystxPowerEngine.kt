package com.mystx.app.service

import com.mystx.app.ui.files.QuickFileSearchActivity
import com.mystx.app.ui.tools.MystxToolsActivity
import com.mystx.app.model.MystxToolsStore
import com.mystx.app.ui.processtext.SmartTextActionsActivity
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import com.mystx.app.model.MystxVaultStore
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.pow

/**
 * Zero-API, 0ms OS-level Power Engine for Mystx:
 * - Fixed Inline Math Calculator (supports =, = , *, ×, /, ÷, +, -, ^, and "18% of 1499=")
 * - Fixed `!` Instant Actions (`!numsave1234567890 nava`, `! numsave ...`, custom `!app` shortcuts, fuzzy app launch, `!wa`, `!timer`, `!yt`, `!maps`, `!flash`)
 * - Live `@` Dynamic Variables (`@date`, `@time`, `@now`, `@split 2400/4`)
 * - Glassmorphism `!` Autocomplete Suggestion Provider
 */
object MystxPowerEngine {

    @Volatile
    private var torchEnabled = false

    data class InlineReplaceResult(
        val matchStart: Int,
        val replacement: String
    )

    data class BangActionResult(
        val matchStart: Int,
        val statusToast: String
    )

    data class BangSuggestion(
        val trigger: String,
        val label: String,
        val subtitle: String,
        val packageName: String? = null,
        val autoInsertTemplate: String? = null
    )

    // =========================================================================
    // 1. 0ms Inline Math Calculator (`=` or `= ` trigger, supports × and ÷)
    // =========================================================================

    private class ExprParser(private val s: String) {
        private var pos = 0

        fun parse(): Double? {
            return try {
                val res = parseExpression()
                if (pos != s.length || res.isNaN() || res.isInfinite()) null else res
            } catch (_: Exception) {
                null
            }
        }

        private fun parseExpression(): Double {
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

        private fun parseTerm(): Double {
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

        private fun parsePower(): Double {
            var x = parseFactor()
            if (pos < s.length && s[pos] == '^') {
                pos++
                x = x.pow(parsePower())
            }
            return x
        }

        private fun parseFactor(): Double {
            if (pos < s.length && s[pos] == '(') {
                pos++
                val v = parseExpression()
                if (pos < s.length && s[pos] == ')') pos++
                return v
            }
            val start = pos
            while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) pos++
            if (start == pos) throw IllegalArgumentException("Expected number")
            return s.substring(start, pos).toDouble()
        }
    }

    fun tryEvaluateInlineMath(text: String): InlineReplaceResult? {
        val hasTrailingSpace = text.endsWith("= ")
        val endsEq = text.endsWith("=") || hasTrailingSpace
        if (!endsEq || text.length < 4) return null

        val beforeEq = if (hasTrailingSpace) text.dropLast(2) else text.dropLast(1)
        val suffixSpace = if (hasTrailingSpace) " " else ""

        // Pattern 0: 0ms Offline Currency & Unit Converter (e.g. 50usd=, 10km=, 5.8ft=, 70kg=, 100c=, 2gb=)
        val unitRegex = Regex("""(\d+(?:\.\d+)?)\s*(usd|eur|gbp|aed|cad|aud|jpy|inr|km|mi|cm|ft|in|kg|lb|lbs|oz|gb|mb|tb|c|f)\s*$""", RegexOption.IGNORE_CASE)
        unitRegex.find(beforeEq)?.let { m ->
            val v = m.groupValues[1].toDoubleOrNull() ?: return null
            val u = m.groupValues[2].lowercase(Locale.ROOT)
            val converted = when (u) {
                "usd" -> "₹${formatNumber(v * 84.5)}"
                "eur" -> "₹${formatNumber(v * 91.2)}"
                "gbp" -> "₹${formatNumber(v * 107.0)}"
                "aed" -> "₹${formatNumber(v * 23.0)}"
                "cad" -> "₹${formatNumber(v * 60.5)}"
                "aud" -> "₹${formatNumber(v * 55.0)}"
                "jpy" -> "₹${formatNumber(v * 0.56)}"
                "inr" -> "$${formatNumber(v / 84.5)}"
                "km" -> "${formatNumber(v * 0.621371)} mi"
                "mi" -> "${formatNumber(v * 1.60934)} km"
                "ft" -> "${formatNumber(v * 30.48)} cm"
                "cm" -> "${formatNumber(v / 30.48)} ft"
                "in" -> "${formatNumber(v * 2.54)} cm"
                "kg" -> "${formatNumber(v * 2.20462)} lb"
                "lb", "lbs" -> "${formatNumber(v * 0.453592)} kg"
                "oz" -> "${formatNumber(v * 28.3495)} g"
                "c" -> "${formatNumber((v * 9.0 / 5.0) + 32.0)} °F"
                "f" -> "${formatNumber((v - 32.0) * 5.0 / 9.0)} °C"
                "gb" -> "${formatNumber(v * 1024.0)} MB"
                "tb" -> "${formatNumber(v * 1024.0)} GB"
                "mb" -> "${formatNumber(v * 1024.0)} KB"
                else -> null
            }
            if (converted != null) {
                return InlineReplaceResult(m.range.first, converted + suffixSpace)
            }
        }

        // Pattern A: "18% of 1499="
        val pctRegex = Regex("""(\d+(?:\.\d+)?)\s*%\s*of\s*(\d+(?:\.\d+)?)\s*$""", RegexOption.IGNORE_CASE)
        pctRegex.find(beforeEq)?.let { m ->
            val pct = m.groupValues[1].toDoubleOrNull() ?: return null
            val base = m.groupValues[2].toDoubleOrNull() ?: return null
            val ans = (pct / 100.0) * base
            return InlineReplaceResult(m.range.first, formatNumber(ans) + suffixSpace)
        }

        // Normalize × -> * and ÷ -> / (Gboard & Samsung keyboards emit × and ÷)
        val exprRegex = Regex("""([0-9]+(?:\.[0-9]+)?(?:\s*[+\-*/×÷^]\s*[0-9]+(?:\.[0-9]+)?)+)\s*$""")
        val match = exprRegex.find(beforeEq) ?: return null
        val normalized = match.groupValues[1]
            .replace("×", "*")
            .replace("÷", "/")
            .replace(" ", "")
        val value = ExprParser(normalized).parse() ?: return null
        return InlineReplaceResult(match.range.first, formatNumber(value) + suffixSpace)
    }

    private fun formatNumber(value: Double): String = DecimalFormat("#,##0.##").format(value)

    // =========================================================================
    // 2. Live `@` Instant Variables (`@date`, `@time`, `@now`, `@split`)
    // =========================================================================

    fun tryExpandInstantAtVariable(text: String, vaultStore: MystxVaultStore): InlineReplaceResult? {
        if (!text.endsWith(" ")) return null
        val trimmed = text.dropLast(1)

        val splitRegex = Regex("""@split\s+(\d+(?:\.\d+)?)\s*[/÷]\s*(\d+)\s*$""", RegexOption.IGNORE_CASE)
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
    // 3. `!` Glassmorphism Suggestions (triggers immediately when user types `!`)
    // =========================================================================

    fun getBangSuggestions(vaultStore: MystxVaultStore, partialBangToken: String): List<BangSuggestion> {
        val q = partialBangToken.trim().lowercase(Locale.ROOT).removePrefix("!")
        val out = ArrayList<BangSuggestion>()

        // 1. User's saved custom App Shortcuts first
        vaultStore.getAppShortcuts().forEach { sc ->
            if (q.isEmpty() ||
                sc.trigger.removePrefix("!").startsWith(q) ||
                sc.appLabel.lowercase(Locale.ROOT).contains(q)
            ) {
                out.add(
                    BangSuggestion(
                        trigger = sc.trigger,
                        label = sc.appLabel,
                        subtitle = "Launch app",
                        packageName = sc.packageName
                    )
                )
            }
        }

        // 2. Built-in `!` Power Actions
        val builtIns = listOf(
            BangSuggestion("!numsave", "Save Contact", "!numsave 9876543210 Name", autoInsertTemplate = "!numsave "),
            BangSuggestion("!find", "Find Files", "!find filename", autoInsertTemplate = "!find "),
            BangSuggestion("!drop", "Mystx Drop", "Open temporary pocket", autoInsertTemplate = "!drop "),
            BangSuggestion("!history", "Time Machine", "Recover previous Mystx text", autoInsertTemplate = "!history "),
            BangSuggestion("!profile", "Edit Profile", "Set your own form values", autoInsertTemplate = "!profile "),
            BangSuggestion("!builder", "Command Builder", "Create a local command", autoInsertTemplate = "!builder "),
            BangSuggestion("!run", "Run Command", "!run study", autoInsertTemplate = "!run "),
            BangSuggestion("!wa", "Direct WhatsApp", "!wa 9876543210", autoInsertTemplate = "!wa "),
            BangSuggestion("!timer", "Set Timer", "!timer 10m", autoInsertTemplate = "!timer "),
            BangSuggestion("!yt", "YouTube Search", "!yt query", autoInsertTemplate = "!yt "),
            BangSuggestion("!maps", "Google Maps", "!maps place", autoInsertTemplate = "!maps "),
            BangSuggestion("!flash", "Toggle Flashlight", "Instant torch ON/OFF")
        )
        builtIns.forEach { b ->
            if (q.isEmpty() || b.trigger.removePrefix("!").startsWith(q) || b.label.lowercase(Locale.ROOT).contains(q)) {
                out.add(b)
            }
        }

        // 3. Live fuzzy match installed apps when user typed 2+ chars (e.g. !free -> Free Fire MAX)
        if (q.length >= 2) {
            val savedPkgs = out.mapNotNull { it.packageName }.toHashSet()
            vaultStore.getCachedInstalledApps().forEach { app ->
                if (out.size < 10 && app.packageName !in savedPkgs) {
                    val norm = app.appLabel.lowercase(Locale.ROOT).replace(" ", "")
                    val alias = APP_ALIASES[q] ?: q
                    if (norm.contains(q) || norm.contains(alias)) {
                        out.add(
                            BangSuggestion(
                                trigger = "!${norm.take(12)}",
                                label = app.appLabel,
                                subtitle = "Open app",
                                packageName = app.packageName
                            )
                        )
                    }
                }
            }
        }

        return out.take(10)
    }

    fun launchPackage(context: Context, packageName: String): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        } ?: return false
        return safeStartActivity(context, intent)
    }

    // =========================================================================
    // 4. `!` Instant Actions Executor (handles "!numsave...", "! numsave...", "!freefire ")
    // =========================================================================

    fun tryExecuteBangAction(context: Context, text: String, vaultStore: MystxVaultStore): BangActionResult? {
        if (!text.endsWith(" ")) return null
        val trimmed = text.dropLast(1)
        val bangIdx = trimmed.lastIndexOf('!')
        if (bangIdx < 0) return null
        if (bangIdx > 0 && !trimmed[bangIdx - 1].isWhitespace()) return null

        // Allow optional space right after "!" (e.g. "! numsave 1234567890 nava" from auto-space keyboards)
        val rawCmd = trimmed.substring(bangIdx + 1).trim()
        if (rawCmd.length < 2) return null

        // Local tools and command runner. Existing reserved commands retain their meanings.
        val toolTab = when (rawCmd.lowercase(Locale.ROOT)) {
            "drop" -> "Drop"
            "history" -> "History"
            "profile" -> "Profile"
            "builder" -> "Commands"
            else -> null
        }
        if (toolTab != null) {
            return if (safeStartActivity(context, MystxToolsActivity.createIntent(context, toolTab))) {
                BangActionResult(bangIdx, "Opening Mystx " + toolTab)
            } else null
        }
        if (rawCmd.equals("run", ignoreCase = true) || rawCmd.startsWith("run ", ignoreCase = true)) {
            val recipe = rawCmd.substring(3).trim().lowercase(Locale.ROOT)
            if (!MystxToolsStore.validName(recipe)) return null
            return if (safeStartActivity(context, MystxToolsActivity.createIntent(context, "Commands", recipe))) {
                BangActionResult(bangIdx, "Opening command runner")
            } else null
        }

        // !find <filename> opens a private search UI, using granted folders only.
        if (rawCmd.equals("find", ignoreCase = true) || rawCmd.startsWith("find ", ignoreCase = true)) {
            val query = rawCmd.substring(4).trim()
            if (query.isBlank() || query.length > 200) return null
            return if (safeStartActivity(context, QuickFileSearchActivity.createIntent(context, query))) {
                BangActionResult(bangIdx, "Opening file search…")
            } else null
        }

        // Contact writes are explicit. Require a valid number and an actual name.
        // When permissions are missing the Mystx action sheet requests them, rather
        // than silently sending the user to the external Contacts editor.
        if (rawCmd.startsWith("numsave", ignoreCase = true)) {
            val args = rawCmd.substring(7).trim()
            val match = Regex("""^(\+?[0-9]{7,15})\s+(.+)$""").matchEntire(args)
                ?: Regex("""^(\+?[0-9]{7,15})([\p{L}].*)$""").matchEntire(args)
                ?: return null
            val phone = SmartTextClassifier.normalizePhone(match.groupValues[1]) ?: return null
            val name = match.groupValues[2].trim()
            if (name.isBlank() || name.length > 120) return null
            when (SmartContactStore.save(context, name, phone)) {
                SmartContactStore.Result.SAVED -> return BangActionResult(bangIdx, "Saved contact: $name ✓")
                SmartContactStore.Result.EXISTS -> return BangActionResult(bangIdx, "Number is already saved")
                SmartContactStore.Result.PERMISSION_REQUIRED -> {
                    val intent = SmartTextActionsActivity.createIntent(context, "$name — $phone")
                        .putExtra(SmartTextActionsActivity.EXTRA_PHONE, phone)
                        .putExtra(SmartTextActionsActivity.EXTRA_NAME, name)
                    // Keep the typed command if opening the permission UI fails.
                    return if (safeStartActivity(context, intent)) {
                        BangActionResult(bangIdx, "Review and grant Contacts access to save")
                    } else null
                }
                SmartContactStore.Result.INVALID, SmartContactStore.Result.FAILED -> return null
            }
        }

        // 2. !wa 9876543210
        val waRegex = Regex("""^wa\s*([+0-9]{10,15})$""", RegexOption.IGNORE_CASE)
        waRegex.find(rawCmd)?.let { m ->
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

        // 3. !timer 10m / 30s / 1h
        val timerRegex = Regex("""^timer\s+(\d+)\s*([smh])$""", RegexOption.IGNORE_CASE)
        timerRegex.find(rawCmd)?.let { m ->
            val amount = m.groupValues[1].toIntOrNull() ?: return null
            val unit = m.groupValues[2].lowercase(Locale.ROOT)
            val seconds = when (unit) {
                "s" -> amount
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
        if (rawCmd.startsWith("yt ", ignoreCase = true) && rawCmd.length > 4) {
            val q = Uri.encode(rawCmd.substring(3).trim())
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$q")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (safeStartActivity(context, intent)) {
                return BangActionResult(bangIdx, "Searching YouTube…")
            }
            return null
        }

        // 5. !maps <place>
        if (rawCmd.startsWith("maps ", ignoreCase = true) && rawCmd.length > 6) {
            val q = Uri.encode(rawCmd.substring(5).trim())
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$q")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (safeStartActivity(context, intent)) {
                return BangActionResult(bangIdx, "Opening Maps…")
            }
            return null
        }

        // 6. !flash
        if (rawCmd.equals("flash", ignoreCase = true)) {
            if (toggleFlashlight(context)) {
                return BangActionResult(bangIdx, if (torchEnabled) "Flashlight ON" else "Flashlight OFF")
            }
            return null
        }

        // 7. User's custom saved `!shortcut` exact match
        val normCmd = "!${rawCmd.lowercase(Locale.ROOT).replace(" ", "")}"
        vaultStore.getAppShortcuts().firstOrNull { it.trigger.equals(normCmd, ignoreCase = true) }?.let { sc ->
            if (launchPackage(context, sc.packageName)) {
                return BangActionResult(bangIdx, "Launching ${sc.appLabel}")
            }
        }

        // 8. Fuzzy match installed apps (e.g. !freefire, !bgmi, !insta)
        if (!rawCmd.contains('\n')) {
            val launchedName = launchInstalledAppByQuery(context, rawCmd, vaultStore)
            if (launchedName != null) {
                return BangActionResult(bangIdx, "Launching $launchedName")
            }
        }

        return null
    }

    private fun launchInstalledAppByQuery(context: Context, rawQuery: String, vaultStore: MystxVaultStore): String? {
        val query = rawQuery.lowercase(Locale.ROOT).replace(" ", "")
        val alias = APP_ALIASES[query] ?: query
        val apps = vaultStore.getCachedInstalledApps()

        var bestPkg: String? = null
        var bestLabel: String? = null
        var bestScore = 0

        for (app in apps) {
            val pkg = app.packageName
            if (pkg == context.packageName) continue
            val label = app.appLabel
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

        if (bestPkg != null && bestScore >= 55 && launchPackage(context, bestPkg)) {
            return bestLabel ?: bestPkg
        }
        return null
    }

    fun toggleFlashlight(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return false
            val cameraId = cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return false
            torchEnabled = !torchEnabled
            cm.setTorchMode(cameraId, torchEnabled)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun isXiaomiOrMiuiDevice(): Boolean {
        val m = Build.MANUFACTURER.orEmpty().lowercase(Locale.ROOT)
        val b = Build.BRAND.orEmpty().lowercase(Locale.ROOT)
        return m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") ||
            b.contains("xiaomi") || b.contains("redmi") || b.contains("poco")
    }

    fun openMiuiBackgroundLaunchSettings(context: Context) {
        val intents = listOf(
            Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
                putExtra("extra_pkgname", context.packageName)
            },
            Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                putExtra("extra_pkgname", context.packageName)
            },
            Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
            }
        )
        for (i in intents) {
            try {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(i)
                return
            } catch (_: Exception) {
            }
        }
    }

    private fun safeStartActivity(context: Context, intent: Intent): Boolean {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        // On Android 10-13 (API 29-33), calling startActivity directly on the AccessibilityService
        // context is the cleanest & most reliable BAL-exempt path (avoids PendingIntent stalls on API 29).
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                context.startActivity(intent)
                return true
            } catch (_: Throwable) {
            }
        }
        // Android 14+ (API 34+) or fallback: PendingIntent with explicit BAL opt-in
        try {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pi = PendingIntent.getActivity(
                context,
                (System.currentTimeMillis() and 0xFFFF).toInt(),
                intent,
                flags
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val opts = ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                    )
                pi.send(context, 0, null, null, null, null, opts.toBundle())
            } else {
                pi.send()
            }
            return true
        } catch (_: Throwable) {
        }
        return try {
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }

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
