package com.mystx.app.model

import androidx.core.content.edit
import android.content.SharedPreferences

object WritingPreferences {
    val styles = listOf("Match my tone", "Friendly", "Professional", "Short and direct")
    const val DEFAULT = "Use default"

    fun styleKey(pkg: String) = "writing_style.$pkg"

    fun style(prefs: SharedPreferences, pkg: String? = null): String? {
        val default = prefs.getString(PrefKeys.WRITING_STYLE, null)
        val selected = if (pkg != null) prefs.getString(styleKey(pkg), default) else default
        return selected?.takeIf { it in styles && it != styles.first() }
    }

    fun excluded(prefs: SharedPreferences?, pkg: String?): Boolean =
        pkg != null && prefs?.getStringSet(PrefKeys.EXCLUDED_APPS, emptySet())?.contains(pkg) == true

    fun setTone(prefs: SharedPreferences, pkg: String, mode: String) {
        prefs.edit {
            if (mode in styles) putString(styleKey(pkg), mode) else remove(styleKey(pkg))
        }
    }
}
