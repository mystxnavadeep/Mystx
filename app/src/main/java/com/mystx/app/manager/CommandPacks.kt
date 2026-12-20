package com.mystx.app.manager

import com.mystx.app.api.AiPrompts
import com.mystx.app.api.CommunityCommandPack
import com.mystx.app.model.Command
import com.mystx.app.model.CommandType
import org.json.JSONArray
import org.json.JSONObject

/** Bundled packs are available even when community browsing is offline. */
internal object CommandPacks {
    private fun pack(title: String, category: String, vararg tasks: Pair<String, String>): CommunityCommandPack {
        val items = JSONArray()
        tasks.forEach { (trigger, prompt) ->
            items.put(JSONObject().put("trigger", trigger).put("prompt", prompt))
        }
        return CommunityCommandPack("local-$category", "Mystx", title, category, items.toString(), 0)
    }

    val bundled by lazy {
        listOf(
            pack("Client messages", "Business",
                "client" to "Rewrite the draft in clear professional English, including mixed or romanized input. " +
                    "Keep the request, dates, amounts, names and level of certainty. Return only the message.",
                "support" to "Draft one courteous customer support reply in the customer's language. " +
                    "Acknowledge the specific issue and suggest one next step. Never promise a refund, timeline or action " +
                    "that is not confirmed. Do not ask for bank details or passwords. Return only the reply.",
                "remind" to "Turn these details into one short, polite follow-up. Keep names, dates and amounts exact. " +
                    "Ask for an update without adding deadlines or claiming a prior agreement. Return only the message."
            ),
            pack("Study and explain", "Study",
                "summary" to AiPrompts.SUMMARY,
                "solve" to AiPrompts.SOLVE,
                "study" to "Explain the main idea in plain language, then give a small illustrative example and a practice question. " +
                    "Respect the original language. Separate examples from source facts."
            ),
            pack("Multilingual replies", "Translation",
                "sayte" to "Draft one natural reply in Telugu script to the incoming message. Avoid invented plans, facts or promises.",
                "sayhi" to "Draft one natural reply in Hindi (Devanagari) to the incoming message. Avoid invented plans, facts or promises.",
                "sayen" to "Draft one short English reply to this incoming message, including mixed-language input. " +
                    "Avoid invented facts or commitments. Ask for details when necessary."
            )
        )
    }

    fun parse(json: String, prefix: String): List<Command> {
        if (json.length > 600_000) return emptyList()
        val items = try {
            if (json.trimStart().startsWith("[")) JSONArray(json)
            else JSONObject(json).getJSONArray("commands")
        } catch (_: Exception) { return emptyList() }
        return buildList {
            for (i in 0 until minOf(items.length(), CommandManager.MAX_CUSTOM_COMMANDS)) {
                val item = items.optJSONObject(i) ?: continue
                val raw = (item.opt("trigger") as? String)?.trim().orEmpty()
                if (raw.isBlank()) continue
                val trigger = prefix + if (raw.first().isLetterOrDigit()) raw else raw.drop(1)
                val prompt = (item.opt("promptTemplate") ?: item.opt("prompt")) as? String ?: continue
                if (!CommandManager.isValidCommand(trigger, prompt, prefix) || trigger.any { it.isWhitespace() }) continue
                val type = when (item.optString("type", "AI")) {
                    "AI" -> CommandType.AI
                    "TEXT_REPLACER" -> CommandType.TEXT_REPLACER
                    else -> continue
                }
                add(Command(trigger, prompt, type = type))
            }
        }.distinctBy { it.trigger.lowercase() }
    }
}
