package com.amrish.jarvis

/**
 * Routine search goes to browser without AI.
 * Complex questions and device actions use the AI gateway.
 */
object HybridRouter {

    private val complexPatterns = listOf(
        Regex(
            "\\b(why|explain|compare|comparison|analyse|analyze|evaluate|investigate|deep research|pros and cons|step by step|in detail)\\b",
            RegexOption.IGNORE_CASE
        ),
        Regex("(क्यों|क्यूँ|समझाओ|विस्तार से|तुलना करो|विश्लेषण|फायदे और नुकसान)")
    )

    private val prefixes = listOf(
        Regex("^(please\\s+)?(search(\\s+for)?|google|find(\\s+me)?|look\\s+up)\\s+", RegexOption.IGNORE_CASE),
        Regex("^(सर्च करो|सर्च|खोजो|ढूंढो|ढूँढो|पता करो)\\s*")
    )

    private val suffixes = listOf(
        Regex("\\s+(please\\s+)?(search|search karo|search kar do|google it)$", RegexOption.IGNORE_CASE),
        Regex("\\s+(सर्च करो|खोजो)$")
    )

    private val factualStarts = Regex(
        "^(who|what|when|where|which|how many|how much|how old|how far|is there|are there|कौन|क्या|कब|कहाँ|कहां|कितने|कितनी|कितना|किसका|किसकी|किसके)",
        RegexOption.IGNORE_CASE
    )

    private val freshness = Regex(
        "\\b(latest|today|current|recent|news|price|weather|schedule|result|score|timing|distance|202[5-9])\\b",
        RegexOption.IGNORE_CASE
    )

    fun simpleSearchQuery(raw: String): String? {
        val input = raw.trim().replace(Regex("\\s+"), " ")
        if (input.length !in 3..1000) return null

        if (complexPatterns.any { it.containsMatchIn(input) }) {
            return null
        }

        var query = input
        prefixes.forEach { query = it.replaceFirst(query, "") }
        suffixes.forEach { query = it.replace(query, "") }
        query = query.trim().trimEnd('?', '।', '.', '!', ' ')

        val question =
            factualStarts.containsMatchIn(input) ||
            input.endsWith("?") ||
            input.contains("कब है") ||
            input.contains("क्या है") ||
            input.contains("कहाँ है")

        val explicit =
            prefixes.any { it.containsMatchIn(input) } ||
            suffixes.any { it.containsMatchIn(input) }

        val current = freshness.containsMatchIn(input)

        if (!explicit && !question && !current) return null

        return query.takeIf { it.length >= 2 }?.take(300)
    }
}
