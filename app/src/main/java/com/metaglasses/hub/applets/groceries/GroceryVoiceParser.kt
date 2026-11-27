package com.metaglasses.hub.applets.groceries

sealed interface GroceryVoiceIntent {
    data object ReadNextAisle : GroceryVoiceIntent
    data object AdvanceAisle : GroceryVoiceIntent
    data class ReadSpecificAisle(val aisleQuery: String) : GroceryVoiceIntent
    data class CheckOffItem(val itemQuery: String) : GroceryVoiceIntent
    data class UncheckItem(val itemQuery: String) : GroceryVoiceIntent
    data class AddItem(val itemText: String) : GroceryVoiceIntent
    data class ScanPovCamera(val hint: String? = null) : GroceryVoiceIntent
    data object UndoLastCheck : GroceryVoiceIntent
    data object ReadProgress : GroceryVoiceIntent
    data object SyncKeep : GroceryVoiceIntent
    data object StopAssistant : GroceryVoiceIntent
    data class Unknown(val rawText: String) : GroceryVoiceIntent
}

object GroceryVoiceParser {
    private val addPrefixes = listOf("add ", "put ", "i need ", "we need ", "remember to buy ", "buy ")
    private val checkPrefixes = listOf(
        "check off ", "cross off ", "mark off ", "got the ", "got ",
        "grabbed ", "picked up ", "found ", "check "
    )
    private val uncheckPrefixes = listOf("uncheck ", "put back ", "restore ")
    private val scanTriggers = listOf(
        "scan", "look at", "what am i holding", "what is this", "check this", "take a photo", "camera"
    )

    fun parse(utterance: String): GroceryVoiceIntent {
        val raw = utterance.trim()
        val lower = raw.lowercase()
            .replace(Regex("[^a-z0-9\\s']"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (lower.isEmpty()) return GroceryVoiceIntent.Unknown(raw)

        if (lower in setOf("stop", "stop listening", "pause", "goodbye", "done shopping", "cancel")) {
            return GroceryVoiceIntent.StopAssistant
        }
        if (lower == "undo" || lower.startsWith("undo ")) return GroceryVoiceIntent.UndoLastCheck
        if (lower.contains("sync") || lower.contains("refresh")) return GroceryVoiceIntent.SyncKeep
        if (lower.contains("how many") || lower.contains("progress") || lower == "status") {
            return GroceryVoiceIntent.ReadProgress
        }
        if (lower.contains("next aisle") || lower.contains("skip aisle") || lower == "skip") {
            return GroceryVoiceIntent.AdvanceAisle
        }
        if (scanTriggers.any { lower.contains(it) }) {
            val hint = lower
                .replace(Regex("(scan this|scan|look at this|look at|check this item|check this|take a photo of|take a photo)"), "")
                .trim()
                .ifEmpty { null }
            return GroceryVoiceIntent.ScanPovCamera(hint)
        }
        for (prefix in uncheckPrefixes) {
            if (lower.startsWith(prefix)) {
                val target = cleanItemPhrase(lower.removePrefix(prefix))
                if (target.isNotEmpty()) return GroceryVoiceIntent.UncheckItem(target)
            }
        }
        for (prefix in checkPrefixes) {
            if (lower.startsWith(prefix)) {
                val target = cleanItemPhrase(lower.removePrefix(prefix))
                if (target.isNotEmpty()) return GroceryVoiceIntent.CheckOffItem(target)
            }
        }
        for (prefix in addPrefixes) {
            if (lower.startsWith(prefix)) {
                val item = raw.substring(prefix.length)
                    .replace(Regex("\\s+to (the |my )?(grocery |shopping |keep )?list$", RegexOption.IGNORE_CASE), "")
                    .replace(Regex("\\s+on (the |my )?(grocery |shopping |keep )?list$", RegexOption.IGNORE_CASE), "")
                    .trim()
                if (item.isNotEmpty()) return GroceryVoiceIntent.AddItem(item)
            }
        }
        val aisleMatch = Regex("(?:what(?:'s| is) in|read|check)\\s+(?:the\\s+)?([a-z\\s]+?)(?:\\s+aisle)?$").find(lower)
        if (aisleMatch != null) {
            val aisleName = aisleMatch.groupValues[1].trim()
            if (aisleName !in setOf("my list", "the list", "list", "next")) {
                return GroceryVoiceIntent.ReadSpecificAisle(aisleName)
            }
        }
        if (lower.contains("what's next") || lower.contains("whats next") || lower.contains("read") ||
            lower.contains("next item") || lower == "next" || lower == "list"
        ) {
            return GroceryVoiceIntent.ReadNextAisle
        }
        return GroceryVoiceIntent.Unknown(raw)
    }

    fun findBestMatchingItem(query: String, candidates: List<GroceryItem>): GroceryItem? {
        val normQuery = normalize(query)
        if (normQuery.isEmpty() || candidates.isEmpty()) return null
        val queryTokens = normQuery.split(" ").filter { it.length >= 2 }.toSet()

        var bestItem: GroceryItem? = null
        var bestScore = 0.0
        for (item in candidates) {
            val normItem = normalize(item.text)
            val score = when {
                normItem == normQuery -> 1.0
                normItem.contains(normQuery) -> 0.92
                normQuery.contains(normItem) -> 0.88
                else -> {
                    val itemTokens = normItem.split(" ").filter { it.length >= 2 }.toSet()
                    if (itemTokens.isEmpty() || queryTokens.isEmpty()) 0.0
                    else {
                        val overlap = queryTokens.count { qt ->
                            itemTokens.any { it == qt || it.startsWith(qt) || qt.startsWith(it) }
                        }
                        overlap.toDouble() / queryTokens.size.toDouble()
                    }
                }
            }
            if (score > bestScore) {
                bestScore = score
                bestItem = item
            }
        }
        return if (bestScore >= 0.50) bestItem else null
    }

    fun formatAisleForGlassesSpeech(aisle: AisleGroup, maxItemsToRead: Int = 5): String {
        val remaining = aisle.items.filter { !it.checked }
        if (remaining.isEmpty()) return "${aisle.name} is completely done."
        val spokenList = remaining.take(maxItemsToRead).joinToString(", ") { it.text }
        val extra = remaining.size - maxItemsToRead
        return if (extra > 0) {
            "${aisle.name}, ${remaining.size} items: $spokenList, plus $extra more."
        } else {
            "${aisle.name}, ${remaining.size} ${if (remaining.size == 1) "item" else "items"}: $spokenList."
        }
    }

    private fun cleanItemPhrase(phrase: String): String = phrase
        .replace(Regex("^(the|some|a|an)\\s+"), "")
        .replace(Regex("\\s+(off|from) (the |my )?(list|keep)$"), "")
        .trim()

    private fun normalize(text: String): String = text.lowercase()
        .replace(Regex("[^a-z0-9\\s]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
}
