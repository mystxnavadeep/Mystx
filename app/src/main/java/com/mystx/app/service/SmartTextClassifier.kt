package com.mystx.app.service

/** Local classification only. Suggestions never execute an action or send text. */
internal object SmartTextClassifier {
    private val phone = Regex("""(?<![\p{L}\p{N}+])\+?[0-9](?:[ -]?[0-9]){9,14}(?![\p{L}\p{N}])""")
    private val email = Regex("""[A-Za-z0-9.!#$%&'*+/=?^_{}|~-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,63}""")
    private val web = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
    private val arithmetic = Regex("""[0-9]+(?:\.[0-9]+)?(?:\s*[+\-*/×÷^]\s*[0-9]+(?:\.[0-9]+)?)+\s*=?""")

    data class Suggestions(val phones: List<String>, val emails: List<String>, val links: List<String>, val calculate: Boolean)

    fun normalizePhone(value: String): String? {
        val trimmed = value.trim()
        if (!trimmed.matches(Regex("""\+?[0-9][0-9 ()-]*"""))) return null
        val digits = trimmed.filter { it in '0'..'9' }
        if (digits.length !in 7..15 || digits.all { it == '0' }) return null
        return (if (trimmed.startsWith("+")) "+" else "") + digits
    }

    fun classify(value: String): Suggestions {
        if (value.length > 16_000) return Suggestions(emptyList(), emptyList(), emptyList(), false)
        val text = value.trim()
        val links = web.findAll(text).map { it.value.trimEnd('.', ',', ';', ')', ']', '!') }
            .filter { it.length <= 2_048 }.distinct().take(8).toList()
        val emails = email.findAll(text).map { it.value }.distinct().take(8).toList()
        // Don't turn numbers embedded in an email address, URL, or arithmetic expression into contacts.
        var phoneText = text
        for (link in links) phoneText = phoneText.replace(link, " ")
        for (address in emails) phoneText = phoneText.replace(address, " ")
        val calculate = text.length <= 200 && arithmetic.matches(text)
        val phones = if (calculate) emptyList() else phone.findAll(phoneText)
            .mapNotNull { normalizePhone(it.value) }.distinct().take(8).toList()
        return Suggestions(phones, emails, links, calculate)
    }

    fun proposedName(text: String, phone: String): String {
        val match = this.phone.findAll(text).singleOrNull { normalizePhone(it.value) == phone } ?: return ""
        val name = text.removeRange(match.range).trim().trim('-', ':', ',', '–', '—').trim()
        return name.takeIf { it.length in 2..60 && it.all { ch -> ch.isLetter() || ch.isWhitespace() || ch in ".'-" } &&
            !it.contains('\n') && !it.contains('\r') } ?: ""
    }
}
