package com.metaglasses.hub.core.voice

import java.util.Locale

data class AppletVoiceSpec(
    val id: String,
    val displayName: String,
    val aliases: List<String>,
    val modes: List<String> = emptyList()
)

sealed interface HubCommand {
    /** User spoke only the wake word (e.g. "Hey glasses") -> open command prompt window. */
    data object WakeOnly : HubCommand

    /** Launch or switch to an applet (optionally in a specific mode or with an immediate query). */
    data class LaunchApplet(
        val appletId: String,
        val mode: String? = null,
        val initialQuery: String? = null
    ) : HubCommand

    /** Stop a specific applet (e.g. "stop maps") or the active exclusive applet ("close app" / "go home"). */
    data class StopApplet(val appletId: String? = null, val stopAll: Boolean = false) : HubCommand

    /** Speak available applets into the glasses. */
    data object ListApps : HubCommand

    /** Speak currently running apps + glasses battery & connection status. */
    data object SpeakStatus : HubCommand

    /** Check GitHub for newer published APKs across all tracked Meta glasses apps. */
    data object CheckUpdates : HubCommand

    /** Pull/download the latest published APK (optionally targeting a specific app name) to the phone. */
    data class PullUpdates(val targetAppHint: String? = null) : HubCommand

    /** Utterance wasn't a global Hub command (forward to active applet if one is running). */
    data class Unmatched(val cleanedUtterance: String) : HubCommand
}

/**
 * Pure-Kotlin voice launcher router for non-display Meta smart glasses.
 *
 * Works across all registered applets dynamically — any future applet added to [AppletRegistry]
 * is automatically launchable and switchable by voice via its [AppletVoiceSpec.aliases].
 */
object HubVoiceRouter {

    private val launchVerbs = listOf(
        "switch to ",
        "open ",
        "start ",
        "launch ",
        "run ",
        "activate ",
        "turn on ",
        "go to ",
        "ask "
    )

    private val stopAllPhrases = setOf(
        "stop everything",
        "close everything",
        "shut down",
        "stop all",
        "stop all apps",
        "sleep hub",
        "go to sleep"
    )

    private val closeActivePhrases = setOf(
        "go home",
        "home",
        "back to launcher",
        "return to launcher",
        "open launcher",
        "close app",
        "exit app",
        "exit",
        "quit app",
        "end live",
        "end live session",
        "stop live"
    )

    private val listAppPhrases = setOf(
        "list apps",
        "what apps do i have",
        "what apps",
        "show apps",
        "apps",
        "launcher help",
        "help"
    )

    private val statusPhrases = setOf(
        "hub status",
        "glasses status",
        "what's running",
        "whats running",
        "battery",
        "battery level",
        "glasses battery"
    )

    /**
     * Checks whether [utterance] starts with (or contains) one of the configured wake phrases.
     * Returns the remaining command text after the wake phrase, or `null` if the wake phrase wasn't heard.
     */
    fun extractAfterWakePhrase(utterance: String, primaryWakePhrase: String): String? {
        val norm = normalize(utterance)
        if (norm.isEmpty()) return null

        val wakeVariants = buildSet {
            add(normalize(primaryWakePhrase))
            add("hey glasses")
            add("ok glasses")
            add("okay glasses")
            add("glasses hub")
            add("hey hub")
            add("hey glass")
        }.filter { it.isNotEmpty() }

        for (wake in wakeVariants) {
            if (norm == wake) return ""
            if (norm.startsWith("$wake ")) {
                return norm.removePrefix(wake).trim()
            }
            val idx = norm.indexOf("$wake ")
            if (idx in 1..12) {
                return norm.substring(idx + wake.length).trim()
            }
        }
        return null
    }

    /**
     * Parses a spoken command against the dynamic list of registered [applets].
     *
     * When [requireExplicitVerbForApplet] is `true` (used while an exclusive applet is ALREADY running),
     * bare words like "milk" or "what is this" won't accidentally hijack the active applet — the user
     * says an explicit verb like `"switch to groceries"`, `"open gemini live"`, `"go home"`, or
     * `"navigate to Trader Joe's"`.
     * When `false` (Launcher prompt / standby after wake word), bare applet names like `"groceries"`
     * or `"gemini live"` launch immediately!
     */
    fun parseCommand(
        utterance: String,
        applets: List<AppletVoiceSpec>,
        primaryWakePhrase: String = "hey glasses",
        requireExplicitVerbForApplet: Boolean = false
    ): HubCommand {
        val rawTrimmed = utterance.trim()
        val afterWake = extractAfterWakePhrase(rawTrimmed, primaryWakePhrase)
        val hasWakePrefix = afterWake != null
        val effectiveRaw = if (hasWakePrefix) afterWake!! else rawTrimmed
        val norm = normalize(effectiveRaw)

        if (hasWakePrefix && norm.isEmpty()) {
            return HubCommand.WakeOnly
        }
        if (norm.isEmpty()) {
            return HubCommand.Unmatched("")
        }

        // If the user explicitly said the wake word ("Hey glasses, ..."), allow bare applet names too!
        val strictMode = requireExplicitVerbForApplet && !hasWakePrefix

        // 1. Global stop / close commands
        if (norm in stopAllPhrases) {
            return HubCommand.StopApplet(appletId = null, stopAll = true)
        }
        if (norm in closeActivePhrases || (hasWakePrefix && norm in setOf("stop", "close", "quit", "sleep"))) {
            return HubCommand.StopApplet(appletId = null, stopAll = false)
        }

        // Specific "stop <applet>" / "close <applet>" / "turn off <applet>"
        val stopPrefixes = listOf("stop ", "close ", "exit ", "turn off ", "disable ", "mute ")
        for (prefix in stopPrefixes) {
            if (norm.startsWith(prefix)) {
                val target = norm.removePrefix(prefix).trim()
                val matched = findExactOrPrefixApplet(target, applets)
                if (matched != null) {
                    return HubCommand.StopApplet(appletId = matched.id, stopAll = false)
                }
            }
        }

        // 2. Global info & app-update commands
        if (norm in setOf("check for updates", "check updates", "check app updates", "any updates", "check for app updates")) {
            return HubCommand.CheckUpdates
        }
        val pullUpdateMatch = Regex("^(?:pull|download|install|get)\\s+(?:the\\s+)?(?:latest\\s+)?updates?(?:\\s+for\\s+(.+))?$").find(norm)
            ?: Regex("^update\\s+(?:my\\s+|the\\s+)?(.+)$").find(norm)
        if (pullUpdateMatch != null) {
            val rawTarget = pullUpdateMatch.groupValues.getOrNull(1)?.trim().orEmpty()
            val targetHint = rawTarget.takeIf { it.isNotEmpty() && it !in setOf("apps", "all apps", "everything", "all") }
            return HubCommand.PullUpdates(targetHint)
        }
        if (norm in listAppPhrases) {
            return HubCommand.ListApps
        }
        if (norm in statusPhrases || (!strictMode && norm == "status")) {
            return HubCommand.SpeakStatus
        }

        // 3. Natural navigation shortcut: "navigate to <place>" / "directions to <place>"
        val navMatch = Regex("^(?:navigate|directions|route|take me)\\s+to\\s+(.+)$").find(norm)
        if (navMatch != null && applets.any { it.id == "maps" }) {
            val destination = extractOriginalTail(effectiveRaw, navMatch.groupValues[1])
            return HubCommand.LaunchApplet(
                appletId = "maps",
                mode = "navigate",
                initialQuery = destination
            )
        }

        // 4. Direct "gemini live" / "live mode" shortcut (always explicit enough to switch or launch)
        if (applets.any { it.id == "vision" }) {
            val strippedVerb = stripLaunchVerb(norm)
            val candidate = strippedVerb ?: norm
            if (candidate in setOf("gemini live", "live", "live mode", "vision live", "live vision") ||
                (strippedVerb != null && (candidate.startsWith("gemini live") || candidate == "live"))
            ) {
                if (!strictMode || strippedVerb != null || candidate == "gemini live" || candidate == "vision live") {
                    return HubCommand.LaunchApplet(appletId = "vision", mode = "live")
                }
            }
        }

        // 5. Explicit launch verb + applet alias (+ optional one-shot query, e.g. "ask vision what is this")
        val afterVerb = stripLaunchVerb(norm)
        if (afterVerb != null) {
            val match = matchAppletWithRemainder(afterVerb, applets)
            if (match != null) {
                val (spec, mode, remainder) = match
                val query = remainder?.takeIf { it.isNotBlank() }?.let { extractOriginalTail(effectiveRaw, it) }
                return HubCommand.LaunchApplet(
                    appletId = spec.id,
                    mode = mode,
                    initialQuery = query
                )
            }
        }

        // 6. Bare applet launch (allowed in launcher prompt or when prefixed with wake word)
        if (!strictMode) {
            val match = matchAppletWithRemainder(norm, applets)
            if (match != null) {
                val (spec, mode, remainder) = match
                val query = remainder?.takeIf { it.isNotBlank() }?.let { extractOriginalTail(effectiveRaw, it) }
                return HubCommand.LaunchApplet(
                    appletId = spec.id,
                    mode = mode,
                    initialQuery = query
                )
            }
        }

        return HubCommand.Unmatched(effectiveRaw.trim())
    }

    private fun stripLaunchVerb(norm: String): String? {
        for (verb in launchVerbs) {
            if (norm.startsWith(verb)) {
                return norm.removePrefix(verb)
                    .removePrefix("my ")
                    .removePrefix("the ")
                    .trim()
            }
        }
        return null
    }

    private fun findExactOrPrefixApplet(target: String, applets: List<AppletVoiceSpec>): AppletVoiceSpec? {
        val clean = target.removePrefix("my ").removePrefix("the ").trim()
        if (clean.isEmpty()) return null
        return applets.firstOrNull { spec ->
            val allAliases = (spec.aliases + spec.displayName + spec.id).map { normalize(it) }
            allAliases.any { alias -> clean == alias || clean.startsWith("$alias ") }
        }
    }

    private fun matchAppletWithRemainder(
        phrase: String,
        applets: List<AppletVoiceSpec>
    ): Triple<AppletVoiceSpec, String?, String?>? {
        val clean = phrase.removePrefix("my ").removePrefix("the ").trim()
        if (clean.isEmpty()) return null

        // Build (spec, normalizedAlias) sorted longest-alias-first so "gemini live" beats "gemini"
        val pairs = applets.flatMap { spec ->
            (spec.aliases + spec.displayName + spec.id)
                .map { normalize(it) }
                .filter { it.isNotEmpty() }
                .distinct()
                .map { spec to it }
        }.sortedByDescending { it.second.length }

        for ((spec, alias) in pairs) {
            val matchedRemainder = when {
                clean == alias -> ""
                clean.startsWith("$alias ") -> clean.removePrefix(alias).trim()
                else -> null
            }
            if (matchedRemainder != null) {
                val detectedMode = detectMode(spec, alias, matchedRemainder)
                val finalRemainder = if (detectedMode != null && matchedRemainder.startsWith(detectedMode)) {
                    matchedRemainder.removePrefix(detectedMode).trim()
                } else {
                    matchedRemainder
                }.ifBlank { null }
                return Triple(spec, detectedMode, finalRemainder)
            }
        }
        return null
    }

    private fun detectMode(spec: AppletVoiceSpec, matchedAlias: String, remainder: String): String? {
        if (spec.modes.isEmpty()) return null
        for (mode in spec.modes) {
            val m = normalize(mode)
            if (matchedAlias.contains(m) || remainder == m || remainder.startsWith("$m ")) {
                return mode
            }
        }
        if (spec.id == "vision" && (matchedAlias.contains("live") || remainder.startsWith("in live"))) {
            return "live"
        }
        return null
    }

    private fun extractOriginalTail(original: String, normalizedTail: String): String {
        val lowerOrig = original.lowercase(Locale.US)
        val idx = lowerOrig.lastIndexOf(normalizedTail)
        return if (idx >= 0) original.substring(idx).trim() else normalizedTail
    }

    fun normalize(text: String): String {
        return text.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9\\s']"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
