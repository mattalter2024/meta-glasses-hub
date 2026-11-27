package com.metaglasses.hub.applets.maps

import java.util.Locale

object MapsDirectionParser {

    const val GOOGLE_MAPS_PACKAGE = "com.google.android.apps.maps"

    private val NON_NAV_PREFIXES = listOf(
        "rate ", "review ", "how was ", "add photos", "share your experience",
        "timeline", "downloading offline", "offline map", "traffic nearby",
        "heavy traffic", "save parking", "explore nearby", "updates from places",
        "your contributions", "weather"
    )

    private val DISTANCE_REGEX = Regex(
        """(?i)^(\d+(?:\.\d+)?)\s*(ft|feet|foot|mi|miles?|yd|yards?|km|kilometers?|kilometres?|m|meters?|metres?)\b"""
    )

    private val INLINE_DISTANCE_REGEX = Regex(
        """(?i)\b(\d+(?:\.\d+)?)\s*(ft|feet|foot|mi|miles?|yd|yards?|km|kilometers?|kilometres?|m|meters?|metres?)\b"""
    )

    private val ETA_REGEX = Regex(
        """(?i)(\d+\s*(?:hr|hrs|hour|hours|min|mins|minute|minutes)|ETA|\d{1,2}:\d{2}\s*(?:AM|PM)?)"""
    )

    data class RawNotificationPayload(
        val packageName: String,
        val title: String? = null,
        val text: String? = null,
        val subText: String? = null,
        val bigText: String? = null,
        val infoText: String? = null,
        val isOngoing: Boolean = true,
        val category: String? = null
    )

    fun parse(payload: RawNotificationPayload, nowMs: Long = System.currentTimeMillis()): NavigationCue? {
        if (payload.packageName != GOOGLE_MAPS_PACKAGE) return null

        val title = payload.title?.trim().orEmpty()
        val text = payload.text?.trim().orEmpty()
        val subText = payload.subText?.trim().orEmpty()
        val bigText = payload.bigText?.trim().orEmpty()
        val infoText = payload.infoText?.trim().orEmpty()

        val combined = listOf(title, text, subText, bigText).filter { it.isNotBlank() }.joinToString(" ")
        if (combined.isBlank()) return null

        val lowerCombined = combined.lowercase(Locale.US)
        if (NON_NAV_PREFIXES.any { lowerCombined.contains(it) }) return null
        if (!payload.isOngoing && payload.category != "navigation") return null

        if (lowerCombined.contains("rerouting") || lowerCombined.contains("recalculating")) {
            return NavigationCue(
                instruction = "Rerouting",
                maneuver = ManeuverType.REROUTING,
                etaText = extractEta(subText, infoText, text),
                spokenText = "Rerouting",
                timestampMs = nowMs
            )
        }

        var distanceText: String? = null
        var instruction: String? = null
        var detailText: String? = null
        var etaText: String? = extractEta(subText, infoText)

        val titleParts = splitSegments(title)
        val textParts = splitSegments(text.ifBlank { bigText })

        when {
            isPureDistance(title) && text.isNotBlank() -> {
                distanceText = title
                instruction = textParts.firstOrNull { !isPureEta(it) } ?: text
                detailText = textParts.drop(1).firstOrNull { !isPureEta(it) }
                if (etaText == null) etaText = extractEta(text)
            }
            titleParts.size >= 2 && isPureDistance(titleParts[0]) -> {
                distanceText = titleParts[0]
                instruction = titleParts.drop(1).joinToString(" ")
                if (text.isNotBlank() && !isPureEta(text)) detailText = text
                else if (etaText == null) etaText = extractEta(text)
            }
            title.isNotBlank() -> {
                instruction = title
                if (textParts.isNotEmpty()) {
                    val firstText = textParts[0]
                    if (isPureDistance(firstText)) {
                        distanceText = firstText
                        val remaining = textParts.drop(1)
                        val nonEta = remaining.filterNot { isPureEta(it) }
                        if (nonEta.isNotEmpty()) detailText = nonEta.joinToString(" · ")
                        if (etaText == null) etaText = extractEta(remaining.joinToString(" · "))
                    } else if (isPureEta(text)) {
                        if (etaText == null) etaText = text
                    } else {
                        val match = DISTANCE_REGEX.find(text)
                        if (match != null) {
                            distanceText = match.value.trim()
                            val rest = text.removePrefix(match.value).trim(' ', '·', '-', '–', ',')
                            if (rest.isNotBlank() && !isPureEta(rest)) detailText = rest
                            else if (etaText == null) etaText = extractEta(rest)
                        } else {
                            detailText = text
                        }
                    }
                }
            }
            text.isNotBlank() -> instruction = text
        }

        val cleanInstruction = instruction?.trim().orEmpty()
        if (cleanInstruction.isBlank()) return null

        val distanceMeters = distanceText?.let { parseDistanceMeters(it) }
            ?: INLINE_DISTANCE_REGEX.find(cleanInstruction)?.let { parseDistanceMeters(it.value) }
        val maneuver = classifyManeuver(cleanInstruction)
        val spokenText = formatForGlassesSpeech(cleanInstruction, distanceText, detailText, maneuver)

        return NavigationCue(
            instruction = cleanInstruction,
            distanceText = distanceText,
            distanceMeters = distanceMeters,
            detailText = detailText,
            etaText = etaText,
            maneuver = maneuver,
            spokenText = spokenText,
            timestampMs = nowMs
        )
    }

    fun parseDistanceMeters(rawDistance: String): Double? {
        val match = INLINE_DISTANCE_REGEX.find(rawDistance.trim()) ?: return null
        val value = match.groupValues[1].toDoubleOrNull() ?: return null
        val unit = match.groupValues[2].lowercase(Locale.US)
        return when {
            unit == "m" || unit.startsWith("meter") || unit.startsWith("metre") -> value
            unit == "km" || unit.startsWith("kilometer") || unit.startsWith("kilometre") -> value * 1000.0
            unit == "ft" || unit == "feet" || unit == "foot" -> value * 0.3048
            unit == "yd" || unit.startsWith("yard") -> value * 0.9144
            unit == "mi" || unit.startsWith("mile") -> value * 1609.344
            else -> null
        }
    }

    fun classifyManeuver(instruction: String): ManeuverType {
        val lower = instruction.lowercase(Locale.US)
        return when {
            lower.contains("rerout") || lower.contains("recalculat") -> ManeuverType.REROUTING
            lower.contains("arrived") || lower.contains("destination") -> ManeuverType.ARRIVE
            lower.contains("u-turn") || lower.contains("uturn") || lower.contains("make a u") -> ManeuverType.UTURN
            lower.contains("roundabout") || lower.contains("traffic circle") -> ManeuverType.ROUNDABOUT
            lower.contains("sharp left") -> ManeuverType.SHARP_LEFT
            lower.contains("sharp right") -> ManeuverType.SHARP_RIGHT
            lower.contains("slight left") || lower.contains("keep left") -> ManeuverType.SLIGHT_LEFT
            lower.contains("slight right") || lower.contains("keep right") -> ManeuverType.SLIGHT_RIGHT
            lower.contains("left") -> ManeuverType.TURN_LEFT
            lower.contains("right") -> ManeuverType.TURN_RIGHT
            lower.contains("exit") || lower.contains("ramp") -> ManeuverType.EXIT
            lower.contains("merge") -> ManeuverType.MERGE
            lower.contains("continue") || lower.contains("head ") || lower.contains("straight") -> ManeuverType.STRAIGHT
            else -> ManeuverType.UNKNOWN
        }
    }

    fun formatForGlassesSpeech(
        instruction: String,
        distanceText: String?,
        detailText: String?,
        maneuver: ManeuverType
    ): String {
        val expandedInstruction = expandRoadAbbreviations(instruction)
        val expandedDistance = distanceText?.let { expandDistanceUnit(it) }
        val expandedDetail = detailText
            ?.takeIf { it.isNotBlank() && !expandedInstruction.contains(it, ignoreCase = true) }
            ?.let { expandRoadAbbreviations(it) }

        val prefix = when {
            maneuver == ManeuverType.REROUTING -> return "Rerouting"
            maneuver == ManeuverType.ARRIVE && expandedDistance == null -> return expandedInstruction
            !expandedDistance.isNullOrBlank() && !expandedInstruction.lowercase(Locale.US).startsWith("in ") ->
                "In $expandedDistance, "
            else -> ""
        }
        val normalizedInstruction = if (prefix.isNotEmpty() && expandedInstruction.isNotEmpty()) {
            expandedInstruction.replaceFirstChar { it.lowercase(Locale.US) }
        } else {
            expandedInstruction
        }

        return buildString {
            append(prefix)
            append(normalizedInstruction)
            if (!expandedDetail.isNullOrBlank() && expandedDetail.length <= 48) {
                append(", ")
                append(expandedDetail)
            }
        }.replace(Regex("\\s+"), " ").trim()
    }

    private fun expandDistanceUnit(raw: String): String {
        val match = DISTANCE_REGEX.find(raw.trim()) ?: return raw.trim()
        val numberStr = match.groupValues[1]
        val singular = (numberStr.toDoubleOrNull() ?: 0.0) == 1.0
        val unit = match.groupValues[2].lowercase(Locale.US)
        val spokenUnit = when {
            unit == "ft" || unit == "feet" || unit == "foot" -> if (singular) "foot" else "feet"
            unit == "mi" || unit.startsWith("mile") -> if (singular) "mile" else "miles"
            unit == "yd" || unit.startsWith("yard") -> if (singular) "yard" else "yards"
            unit == "km" || unit.startsWith("kilometer") || unit.startsWith("kilometre") ->
                if (singular) "kilometer" else "kilometers"
            unit == "m" || unit.startsWith("meter") || unit.startsWith("metre") ->
                if (singular) "meter" else "meters"
            else -> unit
        }
        return "$numberStr $spokenUnit"
    }

    private fun expandRoadAbbreviations(text: String): String = text
        .replace("·", ", ")
        .replace(Regex("""\bSt\b\.?"""), "Street")
        .replace(Regex("""\bAve\b\.?"""), "Avenue")
        .replace(Regex("""\bBlvd\b\.?"""), "Boulevard")
        .replace(Regex("""\bRd\b\.?"""), "Road")
        .replace(Regex("""\bDr\b\.?"""), "Drive")
        .replace(Regex("""\bLn\b\.?"""), "Lane")
        .replace(Regex("""\bCt\b\.?"""), "Court")
        .replace(Regex("""\bPkwy\b\.?"""), "Parkway")
        .replace(Regex("""\bHwy\b\.?"""), "Highway")
        .replace(Regex("""\bPl\b\.?"""), "Place")
        .replace(Regex("""\s+"""), " ")
        .trim()

    private fun splitSegments(value: String): List<String> =
        if (value.isBlank()) emptyList()
        else value.split("·", "•", "|", "\n").map { it.trim() }.filter { it.isNotBlank() }

    private fun isPureDistance(value: String): Boolean {
        val trimmed = value.trim()
        val match = DISTANCE_REGEX.find(trimmed) ?: return false
        return match.value.length == trimmed.length
    }

    private fun isPureEta(value: String): Boolean {
        val trimmed = value.trim()
        if (trimmed.isBlank()) return false
        return ETA_REGEX.containsMatchIn(trimmed) &&
            !trimmed.contains("turn", ignoreCase = true) &&
            !trimmed.contains("head", ignoreCase = true) &&
            !trimmed.contains("exit", ignoreCase = true) &&
            !trimmed.contains("merge", ignoreCase = true) &&
            !trimmed.contains("keep", ignoreCase = true) &&
            !trimmed.contains("toward", ignoreCase = true)
    }

    private fun extractEta(vararg candidates: String): String? =
        candidates.firstOrNull { it.isNotBlank() && ETA_REGEX.containsMatchIn(it) }?.trim()
}
