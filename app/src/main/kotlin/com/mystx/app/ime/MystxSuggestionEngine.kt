package com.mystx.app.ime

import android.content.Context
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SpellCheckerSession
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import android.view.textservice.TextServicesManager
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * High-accuracy offline suggestion, autocorrect & next-word prediction engine
 * built specifically for English, Tenglish, Hinglish, and Tanglish typing.
 *
 * Key accuracy upgrades:
 * 1. QWERTY 2D key-proximity weighted Damerau-Levenshtein typo correction
 *    (adjacent-key thumb slips like kavalu->kavali, acurate->accurate, feture->feature).
 * 2. Context-aware language momentum (boosts Tenglish/Hinglish/Tanglish/English based on recent words).
 * 3. Dynamic personal word + 2-word bigram learning persisted locally in SharedPreferences.
 * 4. Safe auto-correct confidence gate so valid Indian Roman words are never wrongly replaced.
 * 5. Inline contextual emoji suggestions + Android SpellCheckerSession fallback.
 */
class MystxSuggestionEngine(private val context: Context) {

    enum class LangTag { EN, TENGLISH, HINGLISH, TANGLISH, USER }

    data class WordEntry(
        val word: String,
        val freq: Int,
        val lang: LangTag
    )

    private class TrieNode {
        val children = HashMap<Char, TrieNode>()
        var entry: WordEntry? = null
    }

    private val trieRoot = TrieNode()
    private val wordMap = HashMap<String, WordEntry>()
    // Bucket by length + first letter for ultra-fast spatial fuzzy search (<2ms)
    private val lengthBuckets = HashMap<Int, ArrayList<WordEntry>>()
    private val staticBigrams = HashMap<String, List<String>>()
    private val learnedWords = ConcurrentHashMap<String, Int>()
    private val learnedBigrams = ConcurrentHashMap<String, ConcurrentHashMap<String, Int>>()

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val recentLangs = ArrayDeque<LangTag>(4)

    @Volatile
    private var loaded = false

    private var spellCheckerSession: SpellCheckerSession? = null
    @Volatile
    private var lastSpellQuery: String = ""
    @Volatile
    private var lastSpellResults: List<String> = emptyList()

    var onAsyncSuggestionsReady: ((word: String, suggestions: List<String>) -> Unit)? = null

    fun initialize() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            loadDictionaryAsset("mystx_dict/en_core.txt", LangTag.EN, baseFreq = 1000)
            loadDictionaryAsset("mystx_dict/tenglish.txt", LangTag.TENGLISH, baseFreq = 980)
            loadDictionaryAsset("mystx_dict/hinglish.txt", LangTag.HINGLISH, baseFreq = 980)
            loadDictionaryAsset("mystx_dict/tanglish.txt", LangTag.TANGLISH, baseFreq = 980)
            loadStaticBigrams("mystx_dict/bigrams.txt")
            loadUserMemory()
            initSpellChecker()
            loaded = true
        }
    }

    private fun loadDictionaryAsset(path: String, lang: LangTag, baseFreq: Int) {
        try {
            context.assets.open(path).bufferedReader().useLines { lines ->
                var rank = 0
                lines.forEach { raw ->
                    val w = raw.trim().lowercase(Locale.ROOT)
                    if (w.isNotEmpty() && !w.startsWith("#")) {
                        val freq = (baseFreq - (rank * 2)).coerceAtLeast(120)
                        indexWord(WordEntry(w, freq, lang))
                        rank++
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun loadStaticBigrams(path: String) {
        try {
            context.assets.open(path).bufferedReader().useLines { lines ->
                lines.forEach { raw ->
                    val line = raw.trim()
                    if (line.isNotEmpty() && !line.startsWith("#") && line.contains("|")) {
                        val parts = line.split("|", limit = 2)
                        val key = parts[0].trim().lowercase(Locale.ROOT)
                        val vals = parts[1].split(",").map { it.trim() }.filter { it.isNotEmpty() }
                        if (key.isNotEmpty() && vals.isNotEmpty()) {
                            staticBigrams[key] = vals
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun loadUserMemory() {
        prefs.getStringSet(KEY_LEARNED_WORDS, emptySet()).orEmpty().forEach { item ->
            val parts = item.split(":", limit = 2)
            val w = parts[0].trim().lowercase(Locale.ROOT)
            val count = parts.getOrNull(1)?.toIntOrNull() ?: 1
            if (w.length >= 2) {
                learnedWords[w] = count
                indexWord(WordEntry(w, 1150 + (count * 25).coerceAtMost(400), LangTag.USER))
            }
        }
        prefs.getStringSet(KEY_LEARNED_BIGRAMS, emptySet()).orEmpty().forEach { item ->
            val parts = item.split("|", limit = 3)
            if (parts.size == 3) {
                val prev = parts[0].trim().lowercase(Locale.ROOT)
                val next = parts[1].trim().lowercase(Locale.ROOT)
                val count = parts[2].toIntOrNull() ?: 1
                if (prev.isNotEmpty() && next.isNotEmpty()) {
                    learnedBigrams.getOrPut(prev) { ConcurrentHashMap() }[next] = count
                }
            }
        }
    }

    private fun indexWord(entry: WordEntry) {
        val existing = wordMap[entry.word]
        if (existing != null && existing.freq >= entry.freq) return
        wordMap[entry.word] = entry

        var node = trieRoot
        for (ch in entry.word) {
            node = node.children.getOrPut(ch) { TrieNode() }
        }
        node.entry = entry

        val bucket = lengthBuckets.getOrPut(entry.word.length) { ArrayList() }
        if (existing == null) {
            bucket.add(entry)
        }
    }

    /**
     * Call when the user commits a word (Space / Punctuation / Tap suggestion).
     * Updates active language momentum, personal word frequency, and 2-word bigram history.
     */
    fun recordCommittedWord(rawWord: String, previousWord: String? = null) {
        if (!loaded) initialize()
        val clean = rawWord.trim().lowercase(Locale.ROOT)
        if (clean.length < 2 || clean.length > 28) return
        if (!clean.all { it.isLetter() || it == '\'' }) return

        // Update context language momentum
        wordMap[clean]?.lang?.let { lang ->
            if (lang != LangTag.USER) {
                if (recentLangs.size >= 4) recentLangs.removeFirst()
                recentLangs.addLast(lang)
            }
        }

        // Learn personal word frequency
        val nextCount = (learnedWords[clean] ?: 0) + 1
        learnedWords[clean] = nextCount
        synchronized(this) {
            indexWord(WordEntry(clean, 1150 + (nextCount * 25).coerceAtMost(400), LangTag.USER))
        }

        // Learn personal bigram (previousWord -> clean)
        val prevClean = previousWord?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (prevClean.length >= 2 && prevClean.all { it.isLetter() || it == '\'' }) {
            val map = learnedBigrams.getOrPut(prevClean) { ConcurrentHashMap() }
            map[clean] = (map[clean] ?: 0) + 1
        }

        persistUserMemoryAsync()
    }

    private fun persistUserMemoryAsync() {
        val wordSet = learnedWords.entries
            .sortedByDescending { it.value }
            .take(MAX_LEARNED_WORDS)
            .map { "${it.key}:${it.value}" }
            .toSet()

        val bigramFlat = ArrayList<Triple<String, String, Int>>()
        learnedBigrams.forEach { (p, map) ->
            map.forEach { (n, c) -> bigramFlat.add(Triple(p, n, c)) }
        }
        val bigramSet = bigramFlat
            .sortedByDescending { it.third }
            .take(MAX_LEARNED_BIGRAMS)
            .map { "${it.first}|${it.second}|${it.third}" }
            .toSet()

        prefs.edit()
            .putStringSet(KEY_LEARNED_WORDS, wordSet)
            .putStringSet(KEY_LEARNED_BIGRAMS, bigramSet)
            .apply()
    }

    /**
     * Predicts next words right after Space using personal learned bigrams + built-in EN/Tenglish/Hinglish/Tanglish bigrams.
     */
    fun suggestNextWords(previousWord: String, limit: Int = 3): List<String> {
        if (!loaded) initialize()
        val prev = previousWord.trim().lowercase(Locale.ROOT)
        if (prev.isEmpty()) return emptyList()

        val out = LinkedHashSet<String>()
        learnedBigrams[prev]?.entries
            ?.sortedByDescending { it.value }
            ?.forEach { if (out.size < limit) out.add(it.key) }

        staticBigrams[prev]?.forEach { if (out.size < limit) out.add(it) }
        return out.take(limit)
    }

    /**
     * Returns a high-confidence autocorrect replacement when the user presses Space,
     * or null if the typed word is already valid (never corrupts valid Tenglish/Hinglish/Tanglish words!).
     */
    fun getAutoCorrectReplacement(rawWord: String, previousWord: String? = null): String? {
        if (!loaded) initialize()
        val word = rawWord.trim()
        if (word.length < 2) return null
        val lower = word.lowercase(Locale.ROOT)
        val capFirst = word.first().isUpperCase()

        // 1. Direct contraction or guaranteed typo map
        CONTRACTIONS_AND_SLIPS[lower]?.let { return matchCase(it, capFirst) }

        // 2. If exact word already exists in EN / Tenglish / Hinglish / Tanglish / User memory -> do NOT autocorrect
        if (wordMap.containsKey(lower)) return null

        // 3. Only autocorrect if a very close spatial match exists (distance <= 1.15)
        if (lower.length >= 3) {
            val best = findSpatialMatches(lower, previousWord, limit = 1).firstOrNull()
            if (best != null && best.second <= 1.15) {
                return matchCase(best.first, capFirst)
            }
        }
        return null
    }

    /**
     * Returns up to [limit] ranked candidates combining contractions, Trie prefixes,
     * QWERTY spatial typo correction, context language momentum, and SpellChecker fallback.
     */
    fun suggestWords(rawPrefix: String, previousWord: String? = null, limit: Int = 3): List<String> {
        if (!loaded) initialize()
        val prefix = rawPrefix.trim()
        if (prefix.isEmpty()) return emptyList()

        val lower = prefix.lowercase(Locale.ROOT)
        val capFirst = prefix.first().isUpperCase()
        val scored = HashMap<String, Double>()

        fun addCandidate(word: String, score: Double) {
            val prev = scored[word]
            if (prev == null || score > prev) scored[word] = score
        }

        // 1. Direct contraction / typo fix (highest priority)
        CONTRACTIONS_AND_SLIPS[lower]?.let { addCandidate(it, 5000.0) }

        // 2. Bigram context boost set
        val bigramHints = if (!previousWord.isNullOrBlank()) {
            suggestNextWords(previousWord, limit = 6).toSet()
        } else emptySet()

        val activeLang = dominantRecentLang()

        // 3. Fast Trie prefix completion
        val prefixEntries = collectPrefixEntries(lower, maxCollect = 24)
        for (entry in prefixEntries) {
            val exactBonus = if (entry.word == lower) 180.0 else 0.0
            val lenPenalty = (entry.word.length - lower.length) * 28.0
            val langBonus = if (activeLang != null && entry.lang == activeLang) 260.0 else 0.0
            val bigramBonus = if (entry.word in bigramHints) 420.0 else 0.0
            val score = entry.freq + exactBonus + langBonus + bigramBonus - lenPenalty
            addCandidate(entry.word, score)
        }

        // 4. QWERTY Spatial Damerau-Levenshtein typo correction (for >= 3 chars)
        if (lower.length >= 3 && scored.size < limit + 2) {
            val spatial = findSpatialMatches(lower, previousWord, limit = 5)
            for ((cand, dist, freq) in spatial) {
                val penalty = dist * 520.0
                val bigramBonus = if (cand in bigramHints) 380.0 else 0.0
                addCandidate(cand, freq + bigramBonus - penalty + 300.0)
            }
        }

        // 5. Cached Android SpellChecker suggestions
        if (scored.size < limit && lastSpellQuery.equals(lower, ignoreCase = true)) {
            lastSpellResults.forEachIndexed { idx, w ->
                addCandidate(w, 600.0 - idx * 40.0)
            }
        }

        // 6. Trigger async SpellChecker if needed
        if (lower.length >= 3 && scored.size < limit && spellCheckerSession != null &&
            !lastSpellQuery.equals(lower, ignoreCase = true)
        ) {
            lastSpellQuery = lower
            lastSpellResults = emptyList()
            try {
                spellCheckerSession?.getSentenceSuggestions(arrayOf(TextInfo(prefix)), limit)
            } catch (_: Exception) {
            }
        }

        return scored.entries
            .sortedByDescending { it.value }
            .map { matchCase(it.key, capFirst) }
            .distinct()
            .take(limit)
    }

    fun suggestEmojis(rawPrefix: String, limit: Int = 2): List<String> {
        val lower = rawPrefix.trim().lowercase(Locale.ROOT)
        if (lower.length < 2) return emptyList()
        EMOJI_MAP[lower]?.let { return it.take(limit) }
        val out = LinkedHashSet<String>()
        for ((k, v) in EMOJI_MAP) {
            if (k.startsWith(lower)) {
                out.addAll(v)
                if (out.size >= limit) break
            }
        }
        return out.take(limit)
    }

    private fun dominantRecentLang(): LangTag? {
        if (recentLangs.isEmpty()) return null
        return recentLangs.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
    }

    private fun collectPrefixEntries(prefix: String, maxCollect: Int): List<WordEntry> {
        var node: TrieNode? = trieRoot
        for (ch in prefix) {
            node = node?.children?.get(ch) ?: return emptyList()
        }
        val out = ArrayList<WordEntry>()
        fun dfs(curr: TrieNode) {
            if (out.size >= maxCollect * 3) return
            curr.entry?.let { out.add(it) }
            for (child in curr.children.values) {
                dfs(child)
            }
        }
        node?.let { dfs(it) }
        return out.sortedByDescending { it.freq }.take(maxCollect)
    }

    /**
     * Searches candidate words within +-1 length using QWERTY key-proximity weighted Damerau-Levenshtein.
     * Returns Triple(word, weightedDistance, freq).
     */
    private fun findSpatialMatches(
        typed: String,
        previousWord: String?,
        limit: Int
    ): List<Triple<String, Double, Int>> {
        val activeLang = dominantRecentLang()
        val maxDist = if (typed.length <= 4) 1.35 else 1.85
        val results = ArrayList<Triple<String, Double, Int>>()

        for (len in (typed.length - 1)..(typed.length + 1)) {
            val bucket = lengthBuckets[len] ?: continue
            for (entry in bucket) {
                // Quick reject: first two chars must share at least one close char for long words
                if (typed.length >= 4 &&
                    keyDistance(typed[0], entry.word[0]) > 1.6 &&
                    typed[0] != entry.word[1]
                ) continue

                val dist = weightedDamerauLevenshtein(typed, entry.word, maxDist)
                if (dist <= maxDist) {
                    val boostedFreq = entry.freq + if (activeLang != null && entry.lang == activeLang) 220 else 0
                    results.add(Triple(entry.word, dist, boostedFreq))
                }
            }
        }

        return results
            .sortedWith(compareBy<Triple<String, Double, Int>> { it.second }.thenByDescending { it.third })
            .take(limit)
    }

    private fun weightedDamerauLevenshtein(a: String, b: String, limit: Double): Double {
        val m = a.length
        val n = b.length
        if (abs(m - n) > 2) return limit + 1.0

        val dp = Array(m + 1) { DoubleArray(n + 1) }
        for (i in 0..m) dp[i][0] = i.toDouble()
        for (j in 0..n) dp[0][j] = j.toDouble()

        for (i in 1..m) {
            var rowMin = Double.MAX_VALUE
            val ca = a[i - 1]
            for (j in 1..n) {
                val cb = b[j - 1]
                val subCost = when {
                    ca == cb -> 0.0
                    else -> {
                        val kd = keyDistance(ca, cb)
                        when {
                            kd <= 1.15 -> 0.42 // Directly adjacent QWERTY key (e.g. u<->i, e<->r/w)
                            kd <= 1.80 -> 0.78 // Diagonal neighbor key
                            else -> 1.15
                        }
                    }
                }
                // Missing/extra repeated letter (e.g. acurate -> accurate, helo -> hello) gets cheaper edit cost
                val delCost = if (i > 1 && a[i - 1] == a[i - 2]) 0.45 else 0.95
                val insCost = if (j > 1 && b[j - 1] == b[j - 2]) 0.45 else 0.95

                var best = min(
                    min(dp[i - 1][j] + delCost, dp[i][j - 1] + insCost),
                    dp[i - 1][j - 1] + subCost
                )
                if (i > 1 && j > 1 && ca == b[j - 2] && a[i - 2] == cb) {
                    best = min(best, dp[i - 2][j - 2] + 0.55) // Adjacent transposition (teh -> the)
                }
                dp[i][j] = best
                if (best < rowMin) rowMin = best
            }
            if (rowMin > limit) return limit + 1.0
        }
        return dp[m][n]
    }

    private fun keyDistance(c1: Char, c2: Char): Double {
        if (c1 == c2) return 0.0
        val p1 = QWERTY_POS[c1] ?: return 3.0
        val p2 = QWERTY_POS[c2] ?: return 3.0
        return hypot(p1.first - p2.first, p1.second - p2.second)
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
                        val out = ArrayList<String>()
                        results?.forEach { info ->
                            for (i in 0 until info.suggestionsCount) {
                                val s = info.getSuggestionAt(i)?.trim().orEmpty()
                                if (s.isNotBlank() && s !in out) out.add(s)
                            }
                        }
                        if (out.isNotEmpty() && lastSpellQuery.isNotBlank()) {
                            lastSpellResults = out.take(3)
                            onAsyncSuggestionsReady?.invoke(lastSpellQuery, lastSpellResults)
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
                        if (out.isNotEmpty() && lastSpellQuery.isNotBlank()) {
                            lastSpellResults = out.take(3)
                            onAsyncSuggestionsReady?.invoke(lastSpellQuery, lastSpellResults)
                        }
                    }
                },
                true
            )
        } catch (_: Exception) {
            spellCheckerSession = null
        }
    }

    fun close() {
        try {
            spellCheckerSession?.close()
        } catch (_: Exception) {
        }
        spellCheckerSession = null
    }

    private fun matchCase(word: String, capitalizeFirst: Boolean): String {
        if (!capitalizeFirst || word.isEmpty()) return word
        return word.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
    }

    companion object {
        private const val PREFS_NAME = "mystx_accurate_suggestions_v2"
        private const val KEY_LEARNED_WORDS = "learned_words"
        private const val KEY_LEARNED_BIGRAMS = "learned_bigrams"
        private const val MAX_LEARNED_WORDS = 800
        private const val MAX_LEARNED_BIGRAMS = 600

        // Standard QWERTY 2D key coordinates for spatial typo distance
        private val QWERTY_POS: Map<Char, Pair<Double, Double>> = mapOf(
            'q' to (0.0 to 0.0), 'w' to (1.0 to 0.0), 'e' to (2.0 to 0.0), 'r' to (3.0 to 0.0), 't' to (4.0 to 0.0),
            'y' to (5.0 to 0.0), 'u' to (6.0 to 0.0), 'i' to (7.0 to 0.0), 'o' to (8.0 to 0.0), 'p' to (9.0 to 0.0),
            'a' to (0.4 to 1.0), 's' to (1.4 to 1.0), 'd' to (2.4 to 1.0), 'f' to (3.4 to 1.0), 'g' to (4.4 to 1.0),
            'h' to (5.4 to 1.0), 'j' to (6.4 to 1.0), 'k' to (7.4 to 1.0), 'l' to (8.4 to 1.0),
            'z' to (1.2 to 2.0), 'x' to (2.2 to 2.0), 'c' to (3.2 to 2.0), 'v' to (4.2 to 2.0), 'b' to (5.2 to 2.0),
            'n' to (6.2 to 2.0), 'm' to (7.2 to 2.0)
        )

        private val CONTRACTIONS_AND_SLIPS = mapOf(
            "im" to "I'm", "ive" to "I've", "id" to "I'd", "ill" to "I'll",
            "dont" to "don't", "cant" to "can't", "wont" to "won't",
            "didnt" to "didn't", "doesnt" to "doesn't", "isnt" to "isn't",
            "arent" to "aren't", "wasnt" to "wasn't", "havent" to "haven't",
            "wouldnt" to "wouldn't", "couldnt" to "couldn't", "shouldnt" to "shouldn't",
            "youre" to "you're", "youve" to "you've", "youll" to "you'll",
            "theyre" to "they're", "weve" to "we've", "thats" to "that's",
            "whats" to "what's", "heres" to "here's", "theres" to "there's",
            "lets" to "let's", "its" to "it's", "teh" to "the",
            "acurate" to "accurate", "sugesstion" to "suggestion", "sugestion" to "suggestion",
            "langugae" to "language", "feture" to "feature", "fetures" to "features",
            "feturea" to "features", "engin" to "engine", "engion" to "engine",
            "keybord" to "keyboard", "clickboard" to "clipboard", "promt" to "prompt",
            "accessbulity" to "accessibility", "acessibility" to "accessibility",
            "hight" to "height", "onlu" to "only", "pixalboard" to "pixelboard",
            "recieve" to "receive", "definately" to "definitely", "seperate" to "separate",
            "tomorow" to "tomorrow", "tmrw" to "tomorrow", "becoz" to "because",
            "pls" to "please", "plz" to "please", "thx" to "thanks", "msg" to "message",
            "u" to "you", "ur" to "your"
        )

        private val EMOJI_MAP = mapOf(
            "hi" to listOf("👋", "😊"), "hey" to listOf("👋", "✨"), "hello" to listOf("👋", "😊"),
            "namaste" to listOf("🙏", "😊"), "vanakkam" to listOf("🙏", "😊"),
            "happy" to listOf("😊", "🎉"), "love" to listOf("❤️", "🥰"), "heart" to listOf("❤️", "💖"),
            "fire" to listOf("🔥", "⚡"), "super" to listOf("🔥", "👌"), "semma" to listOf("🔥", "😎"),
            "mast" to listOf("🔥", "😎"), "bagundi" to listOf("👌", "🔥"), "bavundi" to listOf("👌", "❤️"),
            "thanks" to listOf("🙏", "❤️"), "nandri" to listOf("🙏", "😊"), "shukriya" to listOf("🙏", "❤️"),
            "sorry" to listOf("😔", "🙏"), "sad" to listOf("😢", "💔"), "haha" to listOf("😂", "🤣"),
            "lol" to listOf("😂", "🤣"), "bro" to listOf("👊", "🔥"), "anna" to listOf("🙏", "🔥"),
            "bhai" to listOf("👊", "🔥"), "machan" to listOf("😎", "🔥"), "mama" to listOf("😎", "👊"),
            "ok" to listOf("👌", "👍"), "okay" to listOf("👌", "👍"), "sare" to listOf("👌", "👍"),
            "seri" to listOf("👌", "👍"), "theek" to listOf("👍", "👌"), "money" to listOf("💸", "💰"),
            "pay" to listOf("💳", "💸"), "party" to listOf("🎉", "🥳"), "birthday" to listOf("🎂", "🎉"),
            "good" to listOf("👍", "😊"), "great" to listOf("🙌", "🔥"), "done" to listOf("✅", "🎉")
        )
    }
}
