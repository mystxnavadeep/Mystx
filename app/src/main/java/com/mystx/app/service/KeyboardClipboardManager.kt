package com.mystx.app.service

import android.content.ClipboardManager
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class ClipboardEntry(
    val id: String,
    val text: String,
    val timestamp: Long,
    val pinned: Boolean = false
)

/**
 * Lightweight on-device clipboard history manager for [MystxKeyboardService].
 * Stores up to 25 recent + pinned text clips locally in SharedPreferences.
 */
class KeyboardClipboardManager(private val context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val clipboardManager: ClipboardManager? =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager

    private var listenerRegistered = false
    private var lastAutoAddedText: String? = null
    private var lastClipboardChangeMs: Long = 0L

    var onChanged: (() -> Unit)? = null

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        syncFromSystem(markFresh = true)
    }

    fun startListening() {
        syncFromSystem(markFresh = false)
        if (!listenerRegistered) {
            try {
                clipboardManager?.addPrimaryClipChangedListener(clipListener)
                listenerRegistered = true
            } catch (_: Exception) {
            }
        }
    }

    fun stopListening() {
        if (listenerRegistered) {
            try {
                clipboardManager?.removePrimaryClipChangedListener(clipListener)
            } catch (_: Exception) {
            }
            listenerRegistered = false
        }
    }

    fun syncFromSystem(markFresh: Boolean = false) {
        try {
            val clip = clipboardManager?.primaryClip ?: return
            if (clip.itemCount <= 0) return
            val raw = clip.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
            if (raw.isBlank() || raw.length > MAX_CLIP_LENGTH) return

            val entries = getEntries().toMutableList()
            val existingIdx = entries.indexOfFirst { it.text == raw }
            if (existingIdx >= 0) {
                val existing = entries.removeAt(existingIdx)
                entries.add(0, existing.copy(timestamp = System.currentTimeMillis()))
            } else {
                entries.add(
                    0,
                    ClipboardEntry(
                        id = UUID.randomUUID().toString(),
                        text = raw,
                        timestamp = System.currentTimeMillis(),
                        pinned = false
                    )
                )
            }

            if (markFresh || raw != lastAutoAddedText) {
                lastAutoAddedText = raw
                lastClipboardChangeMs = System.currentTimeMillis()
            }

            saveEntries(trimEntries(entries))
            onChanged?.invoke()
        } catch (_: Exception) {
        }
    }

    fun getEntries(): List<ClipboardEntry> {
        val rawJson = prefs.getString(KEY_ENTRIES, null) ?: return emptyList()
        return try {
            val arr = JSONArray(rawJson)
            val list = ArrayList<ClipboardEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id")
                val text = obj.optString("text")
                val ts = obj.optLong("ts", 0L)
                val pinned = obj.optBoolean("pinned", false)
                if (id.isNotBlank() && text.isNotBlank()) {
                    list.add(ClipboardEntry(id, text, ts, pinned))
                }
            }
            list.sortedWith(compareByDescending<ClipboardEntry> { it.pinned }.thenByDescending { it.timestamp })
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun getFreshPasteSuggestion(): ClipboardEntry? {
        val now = System.currentTimeMillis()
        if (now - lastClipboardChangeMs > FRESH_SUGGESTION_WINDOW_MS) return null
        return getEntries().firstOrNull { !it.pinned } ?: getEntries().firstOrNull()
    }

    fun togglePin(id: String) {
        val updated = getEntries().map {
            if (it.id == id) it.copy(pinned = !it.pinned) else it
        }
        saveEntries(updated)
        onChanged?.invoke()
    }

    fun deleteEntry(id: String) {
        val updated = getEntries().filterNot { it.id == id }
        saveEntries(updated)
        onChanged?.invoke()
    }

    fun clearUnpinned() {
        val updated = getEntries().filter { it.pinned }
        saveEntries(updated)
        onChanged?.invoke()
    }

    private fun trimEntries(entries: List<ClipboardEntry>): List<ClipboardEntry> {
        val pinned = entries.filter { it.pinned }
        val unpinned = entries.filterNot { it.pinned }.take(MAX_UNPINNED)
        return (pinned + unpinned).take(MAX_TOTAL)
    }

    private fun saveEntries(entries: List<ClipboardEntry>) {
        val arr = JSONArray()
        entries.forEach { e ->
            arr.put(
                JSONObject().apply {
                    put("id", e.id)
                    put("text", e.text)
                    put("ts", e.timestamp)
                    put("pinned", e.pinned)
                }
            )
        }
        prefs.edit().putString(KEY_ENTRIES, arr.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "mystx_ime_clipboard"
        private const val KEY_ENTRIES = "entries_json"
        private const val MAX_UNPINNED = 18
        private const val MAX_TOTAL = 25
        private const val MAX_CLIP_LENGTH = 2000
        private const val FRESH_SUGGESTION_WINDOW_MS = 120_000L
    }
}
