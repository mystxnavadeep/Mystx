package com.mystx.app.service

import android.content.Context
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SpellCheckerSession
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import android.view.textservice.TextServicesManager
import java.util.Locale

/**
 * Fast on-device word suggestion & contraction engine for [MystxKeyboardService].
 * Combines:
 * 1. Instant contraction fixes (dont -> don't, im -> I'm, etc.)
 * 2. High-frequency English + conversational Tenglish/Hinglish dictionary
 * 3. User-learned words persisted in SharedPreferences
 * 4. Optional Android SpellCheckerSession fallback for out-of-vocabulary words
 */
class KeyboardWordEngine(private val context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val learnedWords = LinkedHashSet<String>()
    private var spellCheckerSession: SpellCheckerSession? = null
    private var lastSpellWord: String = ""
    private var lastSpellResults: List<String> = emptyList()

    var onAsyncSuggestionsReady: ((word: String, suggestions: List<String>) -> Unit)? = null

    init {
        val saved = prefs.getStringSet(KEY_LEARNED, emptySet()).orEmpty()
        learnedWords.addAll(saved)
        initSpellChecker()
    }

    private fun initSpellChecker() {
        try {
            val tsm = context.getSystemService(Context.TEXT_SERVICES_MANAGER_SERVICE) as? TextServicesManager
                ?: return
            spellCheckerSession = tsm.newSpellCheckerSession(
                null,
                Locale.getDefault(),
                object : SpellCheckerSession.SpellCheckerSessionListener {
                    override fun onGetSuggestions(results: Array<out SuggestionsInfo>?) {
                        val list = extractSuggestions(results)
                        if (list.isNotEmpty() && lastSpellWord.isNotBlank()) {
                            lastSpellResults = list
                            onAsyncSuggestionsReady?.invoke(lastSpellWord, list)
                        }
                    }

                    override fun onGetSentenceSuggestions(results: Array<out SentenceSuggestionsInfo>?) {
                        val out = ArrayList<String>()
                        results?.forEach { sentence ->
                            for (i in 0 until sentence.suggestionsCount) {
                                val info = sentence.getSuggestionsInfoAt(i) ?: continue
                                for (j in 0 until info.suggestionsCount) {
                                    val s = info.getSuggestionAt(j)?.trim().orEmpty()
                                    if (s.isNotBlank() && s !in out) out.add(s)
                                }
                            }
                        }
                        if (out.isNotEmpty() && lastSpellWord.isNotBlank()) {
                            lastSpellResults = out.take(3)
                            onAsyncSuggestionsReady?.invoke(lastSpellWord, lastSpellResults)
                        }
                    }
                },
                true
            )
        } catch (_: Exception) {
            spellCheckerSession = null
        }
    }

    private fun extractSuggestions(results: Array<out SuggestionsInfo>?): List<String> {
        val out = ArrayList<String>()
        results?.forEach { info ->
            for (i in 0 until info.suggestionsCount) {
                val s = info.getSuggestionAt(i)?.trim().orEmpty()
                if (s.isNotBlank() && s !in out) out.add(s)
            }
        }
        return out.take(3)
    }

    fun close() {
        try {
            spellCheckerSession?.close()
        } catch (_: Exception) {
        }
        spellCheckerSession = null
    }

    fun learnWord(word: String) {
        val clean = word.trim()
        if (clean.length < 3 || clean.length > 28) return
        if (!clean.all { it.isLetter() || it == '\'' }) return
        if (clean.lowercase(Locale.ROOT) in CORE_SET) return

        if (learnedWords.add(clean)) {
            if (learnedWords.size > MAX_LEARNED) {
                val first = learnedWords.firstOrNull()
                if (first != null) learnedWords.remove(first)
            }
            prefs.edit().putStringSet(KEY_LEARNED, HashSet(learnedWords)).apply()
        }
    }

    fun suggest(rawPrefix: String, limit: Int = 3): List<String> {
        val prefix = rawPrefix.trim()
        if (prefix.isEmpty()) return emptyList()

        val lower = prefix.lowercase(Locale.ROOT)
        val isCapitalized = prefix.first().isUpperCase()
        val results = LinkedHashSet<String>()

        // 1. Direct contraction / typo fix
        CONTRACTIONS[lower]?.let { results.add(matchCase(it, isCapitalized)) }

        // 2. User-learned words matching prefix
        for (w in learnedWords) {
            if (results.size >= limit) break
            if (w.startsWith(lower, ignoreCase = true) && !w.equals(prefix, ignoreCase = true)) {
                results.add(matchCase(w, isCapitalized))
            }
        }

        // 3. Built-in high-frequency dictionary
        for (w in CORE_WORDS) {
            if (results.size >= limit) break
            if (w.startsWith(lower, ignoreCase = true) && !w.equals(prefix, ignoreCase = true)) {
                results.add(matchCase(w, isCapitalized))
            }
        }

        // 4. Cached spell-checker results for this exact token
        if (results.size < limit && lastSpellWord.equals(prefix, ignoreCase = true)) {
            for (w in lastSpellResults) {
                if (results.size >= limit) break
                if (!w.equals(prefix, ignoreCase = true)) {
                    results.add(matchCase(w, isCapitalized))
                }
            }
        }

        // 5. Query system spell checker asynchronously if we want better matches
        if (prefix.length >= 2 && results.size < limit && spellCheckerSession != null &&
            !lastSpellWord.equals(prefix, ignoreCase = true)
        ) {
            lastSpellWord = prefix
            lastSpellResults = emptyList()
            try {
                spellCheckerSession?.getSentenceSuggestions(arrayOf(TextInfo(prefix)), limit)
            } catch (_: Exception) {
            }
        }

        return results.take(limit)
    }

    private fun matchCase(word: String, capitalizeFirst: Boolean): String {
        if (!capitalizeFirst || word.isEmpty()) return word
        return word.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
    }

    companion object {
        private const val PREFS_NAME = "mystx_ime_words"
        private const val KEY_LEARNED = "learned_words"
        private const val MAX_LEARNED = 300

        private val CONTRACTIONS = mapOf(
            "im" to "I'm",
            "ive" to "I've",
            "id" to "I'd",
            "ill" to "I'll",
            "dont" to "don't",
            "cant" to "can't",
            "wont" to "won't",
            "didnt" to "didn't",
            "doesnt" to "doesn't",
            "isnt" to "isn't",
            "arent" to "aren't",
            "wasnt" to "wasn't",
            "havent" to "haven't",
            "hasnt" to "hasn't",
            "wouldnt" to "wouldn't",
            "couldnt" to "couldn't",
            "shouldnt" to "shouldn't",
            "youre" to "you're",
            "youve" to "you've",
            "youll" to "you'll",
            "theyre" to "they're",
            "weve" to "we've",
            "thats" to "that's",
            "whats" to "what's",
            "heres" to "here's",
            "theres" to "there's",
            "lets" to "let's",
            "its" to "it's",
            "teh" to "the",
            "recieve" to "receive",
            "definately" to "definitely",
            "seperate" to "separate",
            "acessibility" to "accessibility",
            "accessbulity" to "accessibility",
            "clickboard" to "clipboard",
            "promt" to "prompt",
            "keybord" to "keyboard",
            "msg" to "message",
            "pls" to "please",
            "plz" to "please",
            "thx" to "thanks",
            "ty" to "thank you",
            "tmrw" to "tomorrow",
            "u" to "you",
            "ur" to "your",
            "r" to "are"
        )

        private val CORE_WORDS = listOf(
            // High-frequency English
            "the", "be", "to", "of", "and", "in", "that", "have", "it", "for",
            "not", "on", "with", "he", "as", "you", "do", "at", "this", "but",
            "his", "by", "from", "they", "we", "say", "her", "she", "or", "an",
            "will", "my", "one", "all", "would", "there", "their", "what", "so", "up",
            "out", "if", "about", "who", "get", "which", "go", "me", "when", "make",
            "can", "like", "time", "no", "just", "him", "know", "take", "people", "into",
            "year", "your", "good", "some", "could", "them", "see", "other", "than", "then",
            "now", "look", "only", "come", "its", "over", "think", "also", "back", "after",
            "use", "two", "how", "our", "work", "first", "well", "way", "even", "new",
            "want", "because", "any", "these", "give", "day", "most", "us", "hello", "hey",
            "thanks", "thank", "please", "sorry", "okay", "sure", "great", "awesome", "nice", "cool",
            "today", "tomorrow", "yesterday", "morning", "evening", "night", "soon", "later", "always", "never",
            "really", "actually", "probably", "maybe", "already", "almost", "enough", "around", "before", "between",
            "should", "might", "must", "need", "needs", "needed", "wanting", "working", "works", "worked",
            "going", "coming", "doing", "making", "getting", "taking", "looking", "trying", "using", "running",
            "calling", "sending", "waiting", "checking", "testing", "building", "update", "updated", "upload", "download",
            "message", "messages", "email", "phone", "number", "address", "meeting", "schedule", "calendar", "project",
            "keyboard", "clipboard", "emoji", "suggestions", "settings", "version", "beta", "release", "android", "screen",
            "button", "feature", "problem", "issue", "fixed", "change", "changes", "create", "delete", "share",
            "search", "result", "results", "question", "answer", "details", "summary", "report", "document", "folder",
            "friend", "friends", "family", "brother", "sister", "parents", "office", "college", "school", "class",
            "money", "payment", "payments", "order", "price", "total", "discount", "delivery", "confirm", "cancel",
            "happy", "excited", "tired", "busy", "free", "ready", "done", "start", "finish", "complete",
            "please", "welcome", "congratulations", "birthday", "weekend", "holiday", "travel", "flight", "hotel", "train",
            // Conversational Indian English / Tenglish / Hinglish
            "bro", "anna", "akka", "mama", "machaa", "rey", "ra", "nenu", "nuvvu", "meeru",
            "manam", "vadu", "adi", "idi", "em", "emi", "ela", "ekkada", "eppudu", "enduku",
            "undi", "unnayi", "ledu", "levu", "avunu", "kadu", "kaadu", "cheppu", "cheppandi", "cheyandi",
            "cheddam", "chesanu", "chala", "inka", "mari", "kuda", "tho", "lo", "ki", "ni",
            "pettu", "pettandi", "ivvu", "ivvandi", "raadu", "vastundi", "vachindi", "poyindi", "bagundi", "super",
            "bhai", "yaar", "haan", "nahi", "kya", "kaise", "kab", "kahan", "kyun", "theek",
            "accha", "chalo", "karo", "karna", "ho", "gaya", "hoga", "abhi", "kal", "aaj"
        )

        private val CORE_SET = CORE_WORDS.map { it.lowercase(Locale.ROOT) }.toHashSet()
    }
}
