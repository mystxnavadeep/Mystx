package com.mystx.app.service

import java.util.Locale

/** Model-name heuristics, not a price list or measured latency benchmark. Unknown models
 * keep their original order when scores tie. Never discovers or adds a provider. */
object SmartRouter {
    const val PREF_ENABLED = "smart_router_enabled"
    enum class Task { FAST_TEXT, REASONING, GENERAL }

    fun classify(prompt: String, inputLength: Int): Task {
        val words = prompt.lowercase(Locale.ROOT)
        return when {
            Regex("\\b(solve|reason|debug|analy[sz]e|calculate|proof|coding|math)\\b").containsMatchIn(words) -> Task.REASONING
            inputLength <= 2500 && Regex("\\b(grammar|spelling|rewrite|translate|shorten|tone|punctuation|formal|casual)\\b").containsMatchIn(words) -> Task.FAST_TEXT
            else -> Task.GENERAL
        }
    }

    fun score(model: String, task: Task): Int {
        val name = model.lowercase(Locale.ROOT)
        val fast = listOf("flash", "mini", "lite", "instant", "haiku", "small").any { it in name }
        val reasoning = listOf("reason", "thinking", "deepseek-r1", "o3", "o4", "pro", "opus").any { it in name }
        return when (task) {
            Task.FAST_TEXT -> if (fast && !reasoning) 10 else 0
            Task.REASONING -> if (reasoning) 10 else 0
            Task.GENERAL -> 0
        }
    }
}
