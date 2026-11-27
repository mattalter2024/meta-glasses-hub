package com.metaglasses.hub.applets.maps

enum class ManeuverType {
    TURN_LEFT,
    TURN_RIGHT,
    SLIGHT_LEFT,
    SLIGHT_RIGHT,
    SHARP_LEFT,
    SHARP_RIGHT,
    UTURN,
    ROUNDABOUT,
    MERGE,
    EXIT,
    STRAIGHT,
    ARRIVE,
    REROUTING,
    UNKNOWN
}

data class NavigationCue(
    val instruction: String,
    val distanceText: String? = null,
    val distanceMeters: Double? = null,
    val detailText: String? = null,
    val etaText: String? = null,
    val maneuver: ManeuverType = ManeuverType.UNKNOWN,
    val spokenText: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val isSimulated: Boolean = false
)

enum class CueDecisionReason {
    NEW_MANEUVER,
    APPROACHING_THRESHOLD,
    IMMINENT_THRESHOLD,
    ARRIVAL_OR_REROUTE,
    MANUAL_REPEAT,
    SKIPPED_DUPLICATE,
    SKIPPED_MUTED,
    SKIPPED_NOT_WEARING,
    SKIPPED_PAUSED
}
