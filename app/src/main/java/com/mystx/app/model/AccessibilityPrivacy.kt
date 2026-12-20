package com.mystx.app.model

import android.content.SharedPreferences
import androidx.core.content.edit
import java.util.Locale

/** Applies to Accessibility only. Android selection and share intents are explicit, separate actions. */
internal object AccessibilityPrivacy {
    private const val CONSENT_VERSION = 1
    val policyKeys = setOf(
        PrefKeys.ACCESS_CONSENT, PrefKeys.PAUSE_TYPING, PrefKeys.EXCLUDED_APPS,
        PrefKeys.SHORTCUTS_ONLY_APPS, PrefKeys.ALLOW_SCREEN_CONTEXT
    )

    enum class AppAccess(val label: String) {
        STANDARD("Shortcuts and Lens"), SHORTCUTS("Shortcuts only"), BLOCK("Block access")
    }

    fun agreed(prefs: SharedPreferences?) = prefs?.getInt(PrefKeys.ACCESS_CONSENT, 0) == CONSENT_VERSION

    fun setConsent(prefs: SharedPreferences, agree: Boolean) {
        prefs.edit {
            if (agree) putInt(PrefKeys.ACCESS_CONSENT, CONSENT_VERSION)
            else {
                remove(PrefKeys.ACCESS_CONSENT)
                putBoolean(PrefKeys.ALLOW_SCREEN_CONTEXT, false)
            }
        }
    }

    fun active(prefs: SharedPreferences?) = prefs != null && agreed(prefs) && !prefs.getBoolean(PrefKeys.PAUSE_TYPING, false)

    fun isPaymentApp(pkg: String): Boolean {
        val lower = pkg.lowercase(Locale.ROOT)
        return lower in UPI_BANKING_PACKAGES || UPI_BANKING_KEYWORDS.any { lower.contains(it) }
    }

    fun protected(pkg: String?, ownPackage: String): Boolean {
        if (pkg.isNullOrBlank() || pkg == ownPackage || pkg == "android") return true
        val lower = pkg.lowercase(Locale.ROOT)
        return lower in SENSITIVE_PACKAGES || isPaymentApp(lower) || SENSITIVE_PACKAGE_KEYWORDS.any {
            if (it == ".pay") lower.endsWith(it) else lower.contains(it)
        }
    }

    fun appAccess(prefs: SharedPreferences, pkg: String): AppAccess = when {
        WritingPreferences.excluded(prefs, pkg) -> AppAccess.BLOCK
        pkg in prefs.getStringSet(PrefKeys.SHORTCUTS_ONLY_APPS, emptySet()).orEmpty() -> AppAccess.SHORTCUTS
        else -> AppAccess.STANDARD
    }

    fun setAppAccess(prefs: SharedPreferences, pkg: String, access: AppAccess) {
        prefs.edit {
            fun update(key: String, include: Boolean) {
                val previous = prefs.getStringSet(key, emptySet()).orEmpty()
                putStringSet(key, if (include) previous + pkg else previous - pkg)
            }
            update(PrefKeys.EXCLUDED_APPS, access == AppAccess.BLOCK)
            update(PrefKeys.SHORTCUTS_ONLY_APPS, access == AppAccess.SHORTCUTS)
        }
    }

    fun allows(prefs: SharedPreferences?, pkg: String?, ownPackage: String, password: Boolean = false,
               screen: Boolean = false): Boolean {
        if (password || pkg == null || prefs == null || !active(prefs) || protected(pkg, ownPackage)) return false
        return when (appAccess(prefs, pkg)) {
            AppAccess.STANDARD -> true
            AppAccess.SHORTCUTS -> !screen
            AppAccess.BLOCK -> false
        }
    }

    fun canIncludeContext(prefs: SharedPreferences?, pkg: String?, ownPackage: String) =
        prefs?.getBoolean(PrefKeys.ALLOW_SCREEN_CONTEXT, false) == true && allows(prefs, pkg, ownPackage, screen = true)

    private val SENSITIVE_PACKAGES = setOf(
        "com.android.systemui",
        // Password managers
        "com.agilebits.onepassword",
        "com.onepassword.android",
        "com.x8bit.bitwarden",
        "com.dashlane",
        "com.lastpass.lpandroid",
        "keepass2android.keepass2android",
        "keepass2android.keepass2android_nonet",
        "com.kunzisoft.keepass.free",
        "com.kunzisoft.keepass.libre",
        "com.kunzisoft.keepass.pro",
        "com.callpod.android_apps.keeper",
        "com.nordpass.android.app.password.manager",
        "proton.android.pass",
        "com.enpass.android",
        // Authenticators / 2FA
        "com.google.android.apps.authenticator2",
        "com.authy.authy",
        "com.azure.authenticator",
        "com.duosecurity.duomobile",
        "org.fedorahosted.freeotp",
        "org.fedorahosted.freeotpplus",
        "com.yubico.yubioath",
        "com.beemdevelopment.aegis",
        // Payments / wallets
        "com.google.android.apps.walletnfcrel",
        "com.google.android.apps.nbu.paisa.user",
        "com.phonepe.app",
        "net.one97.paytm",
        "com.paypal.android.p2pmobile",
        "com.venmo",
        "com.squareup.cash"
    )

    private val SENSITIVE_PACKAGE_KEYWORDS = listOf(
        "1password",
        "bitwarden",
        "keepass",
        "dashlane",
        "lastpass",
        "authenticator",
        "password",
        "keychain",
        "bank",
        "banking",
        "wallet",
        "payment",
        ".pay.",
        ".pay"
    )

    private val UPI_BANKING_PACKAGES = setOf(
        "com.phonepe.app",
        "in.org.npci.upiapp",
        "net.one97.paytm",
        "com.google.android.apps.nbu.paisa.user",
        "com.dreamplug.androidapp",
        "com.fampay.in",
        "com.naviapp",
        "money.super.payments",
        "com.sbi.lotusintouch",
        "com.sbi.sbifreedomplus",
        "com.snapwork.hdfc",
        "com.csam.icici.bank.imobile",
        "com.axis.mobile",
        "com.msf.kbank.mobile",
        "com.bankofbaroda.mconnect",
        "com.canarabank.mobility",
        "com.freecharge.android",
        "com.mobikwik_new",
        "in.amazon.mshop.android.shopping"
    )

    private val UPI_BANKING_KEYWORDS = listOf(
        "phonepe", "paytm", "bhim", "upiapp", "yono", "imobile", "hdfc", "netbanking"
    )
}
