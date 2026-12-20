package com.mystx.app.model

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class MystxFlowStep(
    val id: String = UUID.randomUUID().toString(),
    val label: String,
    val commandTrigger: String? = null,
    val customPrompt: String = "",
    val modelOverride: String? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("label", label)
        if (!commandTrigger.isNullOrBlank()) put("commandTrigger", commandTrigger)
        put("customPrompt", customPrompt)
        if (!modelOverride.isNullOrBlank()) put("modelOverride", modelOverride)
    }

    companion object {
        fun fromJson(obj: JSONObject): MystxFlowStep = MystxFlowStep(
            id = obj.optString("id", UUID.randomUUID().toString()),
            label = obj.optString("label", "Step"),
            commandTrigger = obj.optString("commandTrigger", "").ifBlank { null },
            customPrompt = obj.optString("customPrompt", ""),
            modelOverride = obj.optString("modelOverride", "").ifBlank { null }
        )
    }
}

data class MystxFlow(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val trigger: String,
    val description: String = "",
    val steps: List<MystxFlowStep>,
    val enabled: Boolean = true,
    val updatedAt: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("trigger", trigger)
        put("description", description)
        put("enabled", enabled)
        put("updatedAt", updatedAt)
        put("steps", JSONArray().apply {
            steps.take(MAX_STEPS).forEach { put(it.toJson()) }
        })
    }

    companion object {
        const val MAX_STEPS = 8

        fun fromJson(obj: JSONObject): MystxFlow {
            val stepsArr = obj.optJSONArray("steps") ?: JSONArray()
            val list = ArrayList<MystxFlowStep>()
            for (i in 0 until minOf(stepsArr.length(), MAX_STEPS)) {
                stepsArr.optJSONObject(i)?.let { list.add(MystxFlowStep.fromJson(it)) }
            }
            return MystxFlow(
                id = obj.optString("id", UUID.randomUUID().toString()),
                name = obj.optString("name", "Untitled Flow"),
                trigger = obj.optString("trigger", ""),
                description = obj.optString("description", ""),
                steps = list,
                enabled = obj.optBoolean("enabled", true),
                updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
            )
        }
    }
}
