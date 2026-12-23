package com.mystx.app.manager

import androidx.core.content.edit
import android.content.Context
import android.content.SharedPreferences
import com.mystx.app.model.MystxFlow
import com.mystx.app.model.MystxFlowStep
import org.json.JSONArray
import java.util.Locale

/**
 * Persistence and lookup store for Mystx Flow (chained multi-step AI workflows).
 * Supports up to [MystxFlow.MAX_STEPS] (8) sequential steps per flow, custom inline triggers,
 * reordering, enable/disable, and starter flows on first launch.
 */
class MystxFlowStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    companion object {
        private const val PREFS_NAME = "mystx_flows_v1"
        private const val KEY_FLOWS_JSON = "flows_json"
        private const val KEY_SEEDED = "flows_seeded_v1"

        private fun defaultStarterFlows(): List<MystxFlow> = listOf(
            MystxFlow(
                id = "starter_polish_teng",
                name = "Fix & Tenglish",
                trigger = "/fteng",
                description = "Clean up grammar first, then rewrite in natural Tenglish.",
                steps = listOf(
                    MystxFlowStep(
                        id = "s1",
                        label = "Fix Grammar & Clarity",
                        customPrompt = "Fix grammar, spelling, and clarity while preserving meaning. Output only the improved text."
                    ),
                    MystxFlowStep(
                        id = "s2",
                        label = "Convert to Tenglish",
                        customPrompt = "Rewrite the following in natural conversational Tenglish (Telugu in English script). Output only the result."
                    )
                )
            ),
            MystxFlow(
                id = "starter_brief_mail",
                name = "Notes → Crisp Email",
                trigger = "/fmail",
                description = "Distill rough notes into key points, then draft a concise professional email.",
                steps = listOf(
                    MystxFlowStep(
                        id = "s1",
                        label = "Extract Key Points",
                        customPrompt = "Extract the essential facts and action items from the text as brief bullet points."
                    ),
                    MystxFlowStep(
                        id = "s2",
                        label = "Draft Professional Email",
                        customPrompt = "Turn these key points into a clear, polite, ready-to-send email with a concise subject line."
                    )
                )
            )
        )
    }

    private fun ensureSeeded() {
        if (!prefs.getBoolean(KEY_SEEDED, false)) {
            saveAll(defaultStarterFlows())
            prefs.edit { putBoolean(KEY_SEEDED, true) }
        }
    }

    fun getFlows(): List<MystxFlow> {
        ensureSeeded()
        val raw = prefs.getString(KEY_FLOWS_JSON, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<MystxFlow>(arr.length())
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { list.add(MystxFlow.fromJson(it)) }
            }
            list.sortedByDescending { it.updatedAt }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun getFlowById(id: String): MystxFlow? = getFlows().firstOrNull { it.id == id }

    fun saveFlow(flow: MystxFlow) {
        ensureSeeded()
        val normalized = flow.copy(
            name = flow.name.trim().ifBlank { "Untitled Flow" },
            trigger = flow.trigger.trim().lowercase(Locale.ROOT),
            steps = flow.steps.take(MystxFlow.MAX_STEPS),
            updatedAt = System.currentTimeMillis()
        )
        val current = getFlows().toMutableList()
        val idx = current.indexOfFirst { it.id == normalized.id }
        if (idx >= 0) current[idx] = normalized else current.add(0, normalized)
        saveAll(current)
    }

    fun deleteFlow(id: String) {
        ensureSeeded()
        val updated = getFlows().filterNot { it.id == id }
        saveAll(updated)
    }

    fun setFlowEnabled(id: String, enabled: Boolean) {
        val target = getFlowById(id) ?: return
        saveFlow(target.copy(enabled = enabled))
    }

    /**
     * Matches an enabled flow whose custom inline trigger appears at the end of [text]
     * (e.g., `"meeting tomorrow 5pm /fmail"`). Returns `(flow, precedingInputText)` or null.
     */
    fun findMatchingInlineFlow(text: String): Pair<MystxFlow, String>? {
        val trimmedEnd = text.trimEnd()
        if (trimmedEnd.isEmpty()) return null
        val enabledFlows = getFlows()
            .filter { it.enabled && it.trigger.isNotBlank() && it.steps.isNotEmpty() }
            .sortedByDescending { it.trigger.length }

        for (flow in enabledFlows) {
            val trig = flow.trigger
            if (trimmedEnd.endsWith(trig, ignoreCase = true)) {
                val startIdx = trimmedEnd.length - trig.length
                val validBoundary = startIdx == 0 || trimmedEnd[startIdx - 1].isWhitespace()
                if (validBoundary) {
                    val input = trimmedEnd.substring(0, startIdx).trim()
                    return flow to input
                }
            }
        }
        return null
    }

    private fun saveAll(flows: List<MystxFlow>) {
        val arr = JSONArray()
        flows.forEach { arr.put(it.toJson()) }
        prefs.edit { putString(KEY_FLOWS_JSON, arr.toString()) }
    }
}
