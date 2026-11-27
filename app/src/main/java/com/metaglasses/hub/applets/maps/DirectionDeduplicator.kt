package com.metaglasses.hub.applets.maps

import java.util.Locale

class DirectionDeduplicator(
    private val approachingMeters: Double = 200.0,
    private val imminentMeters: Double = 55.0,
    private val minSameBucketCooldownMs: Long = 20_000L
) {
    private enum class DistanceBucket { FAR, APPROACHING, IMMINENT, UNKNOWN }

    data class Decision(val shouldSpeak: Boolean, val reason: CueDecisionReason)

    private var lastNormalizedInstruction: String? = null
    private var lastSpokenBucket: DistanceBucket = DistanceBucket.UNKNOWN
    private var lastSpokenAtMs: Long = 0L

    fun evaluate(
        cue: NavigationCue,
        announceApproachThresholds: Boolean = true,
        nowMs: Long = cue.timestampMs
    ): Decision {
        val normalized = cue.instruction.lowercase(Locale.US).replace(Regex("""\s+"""), " ").trim()
        val currentBucket = when {
            cue.distanceMeters == null -> DistanceBucket.UNKNOWN
            cue.distanceMeters <= imminentMeters -> DistanceBucket.IMMINENT
            cue.distanceMeters <= approachingMeters -> DistanceBucket.APPROACHING
            else -> DistanceBucket.FAR
        }

        if (cue.maneuver == ManeuverType.REROUTING || cue.maneuver == ManeuverType.ARRIVE) {
            if (normalized == lastNormalizedInstruction && (nowMs - lastSpokenAtMs) < minSameBucketCooldownMs) {
                return Decision(false, CueDecisionReason.SKIPPED_DUPLICATE)
            }
            record(normalized, currentBucket, nowMs)
            return Decision(true, CueDecisionReason.ARRIVAL_OR_REROUTE)
        }

        if (normalized != lastNormalizedInstruction) {
            record(normalized, currentBucket, nowMs)
            return Decision(true, CueDecisionReason.NEW_MANEUVER)
        }

        if (announceApproachThresholds && currentBucket != DistanceBucket.UNKNOWN) {
            if (currentBucket == DistanceBucket.IMMINENT && lastSpokenBucket != DistanceBucket.IMMINENT) {
                record(normalized, currentBucket, nowMs)
                return Decision(true, CueDecisionReason.IMMINENT_THRESHOLD)
            }
            if (currentBucket == DistanceBucket.APPROACHING && lastSpokenBucket == DistanceBucket.FAR) {
                record(normalized, currentBucket, nowMs)
                return Decision(true, CueDecisionReason.APPROACHING_THRESHOLD)
            }
        }

        return Decision(false, CueDecisionReason.SKIPPED_DUPLICATE)
    }

    fun reset() {
        lastNormalizedInstruction = null
        lastSpokenBucket = DistanceBucket.UNKNOWN
        lastSpokenAtMs = 0L
    }

    private fun record(normalized: String, bucket: DistanceBucket, nowMs: Long) {
        lastNormalizedInstruction = normalized
        lastSpokenBucket = bucket
        lastSpokenAtMs = nowMs
    }
}
