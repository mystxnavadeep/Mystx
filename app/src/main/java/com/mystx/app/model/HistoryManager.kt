package com.mystx.app.model

import android.content.Context
import com.mystx.app.manager.AndroidKeystoreCipher
import com.mystx.app.api.MystxCloudClient
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object HistoryManager {
    private const val MAX_HISTORY = 100
    private const val FILE_NAME = "history.json"

    data class HistoryItem(
        val originalText: String,
        val commandTrigger: String,
        val response: String,
        val timestamp: Long,
        val isSelection: Boolean,
        val cacheKey: String? = null
    ) {
        fun toJson(): JSONObject {
            return JSONObject().apply {
                put("originalText", originalText)
                put("commandTrigger", commandTrigger)
                put("response", response)
                put("timestamp", timestamp)
                put("isSelection", isSelection)
                put("cacheKey", cacheKey)
            }
        }

        companion object {
            fun fromJson(json: JSONObject): HistoryItem {
                return HistoryItem(
                    originalText = json.optString("originalText", ""),
                    commandTrigger = json.optString("commandTrigger", ""),
                    response = json.optString("response", ""),
                    timestamp = json.optLong("timestamp", 0L),
                    isSelection = json.optBoolean("isSelection", false),
                    cacheKey = json.optString("cacheKey", "").ifBlank { null }
                )
            }
        }
    }

    private val cipher by lazy { AndroidKeystoreCipher() }
    private var cachedHistory = mutableListOf<HistoryItem>()
    private var isLoaded = false

    @Synchronized
    private fun loadHistory(context: Context) {
        if (isLoaded) return
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) {
            isLoaded = true
            return
        }
        try {
            val raw = file.readText()
            val isPlaintext = raw.trimStart().startsWith("[")
            val content = if (isPlaintext) {
                raw
            } else {
                cipher.decrypt(raw) ?: return
            }
            val array = JSONArray(content)
            for (i in 0 until array.length()) {
                cachedHistory.add(HistoryItem.fromJson(array.getJSONObject(i)))
            }
            // Sort descending by timestamp
            cachedHistory.sortByDescending { it.timestamp }
            isLoaded = true
            if (isPlaintext && cipher.available) {
                saveHistory(context)
            }
        } catch (_: Exception) {
            isLoaded = true
        }
    }

    @Synchronized
    private fun saveHistory(context: Context) {
        val file = File(context.filesDir, FILE_NAME)
        val tmpFile = File(context.filesDir, "$FILE_NAME.tmp")
        try {
            val array = JSONArray()
            cachedHistory.forEach { array.put(it.toJson()) }
            val encrypted = cipher.encrypt(array.toString())
            tmpFile.writeText(encrypted)
            if (!tmpFile.renameTo(file)) {
                tmpFile.copyTo(file, overwrite = true)
                tmpFile.delete()
            }
        } catch (_: Exception) {
            try { tmpFile.delete() } catch (_: Exception) {}
        }
    }

    /** Prevent a stale answer after editing a command, changing language, or switching model. */
    fun cacheKey(context: Context, instruction: String, model: String? = null, temperature: Float? = null): String {
        val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val settings = listOf(
            PrefKeys.PROVIDER_TYPE, PrefKeys.GEMINI_MODEL, PrefKeys.GROQ_MODEL, PrefKeys.CUSTOM_MODEL,
            PrefKeys.SARVAM_MODEL, PrefKeys.OPENCODE_MODEL, PrefKeys.BAI_MODEL, PrefKeys.CUSTOM_ENDPOINT,
            PrefKeys.FAILOVER_ORDER
        )
        val config = JSONArray().put(instruction).put(model).put(temperature?.toDouble())
            .put(prefs.getFloat(PrefKeys.TEMPERATURE, 0.5f).toDouble())
            .put(prefs.getBoolean(PrefKeys.FAILOVER_ENABLED, false))
            .put(prefs.getBoolean(PrefKeys.SMART_ROUTER_ENABLED, true))
            .put(MystxCloudClient.hasActivePaidCloudAi(context))
        settings.forEach { config.put(prefs.getString(it, null)) }
        val bytes = MessageDigest.getInstance("SHA-256").digest(config.toString().toByteArray(Charsets.UTF_8))
        return android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
    }

    private fun enabled(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        .getBoolean(PrefKeys.SAVE_HISTORY, true)

    @Synchronized
    fun clear(context: Context): Boolean {
        val files = listOf(File(context.filesDir, FILE_NAME), File(context.filesDir, "$FILE_NAME.tmp"))
        if (!files.all { !it.exists() || it.delete() }) return false
        cachedHistory.clear()
        isLoaded = true
        return true
    }

    @Synchronized
    fun addEntry(
        context: Context, originalText: String, commandTrigger: String, response: String,
        isSelection: Boolean, cacheKey: String?
    ) {
        if (!enabled(context)) return
        loadHistory(context)
        if (!isLoaded) return
        val newItem = HistoryItem(originalText, commandTrigger, response, System.currentTimeMillis(), isSelection, cacheKey)
        // Remove exact duplicate if exists
        cachedHistory.removeAll { it.originalText == originalText && it.commandTrigger == commandTrigger && it.isSelection == isSelection }
        cachedHistory.add(0, newItem)
        if (cachedHistory.size > MAX_HISTORY) {
            cachedHistory = cachedHistory.take(MAX_HISTORY).toMutableList()
        }
        saveHistory(context)
    }

    @Synchronized
    fun getHistory(context: Context): List<HistoryItem> {
        loadHistory(context)
        return cachedHistory.toList()
    }

    @Synchronized
    fun findCachedResponse(
        context: Context,
        originalText: String,
        commandTrigger: String,
        isSelection: Boolean = false,
        cacheKey: String
    ): String? {
        if (!enabled(context)) return null
        loadHistory(context)
        val now = System.currentTimeMillis()
        return cachedHistory.find {
            it.originalText == originalText &&
                it.commandTrigger == commandTrigger &&
                it.isSelection == isSelection && it.cacheKey == cacheKey &&
                now - it.timestamp in 0L..3_600_000L
        }?.response
    }
}
