package com.metaglasses.hub.core.applet

import com.metaglasses.hub.core.voice.AppletVoiceSpec

/**
 * Central registry of all installed Meta Glasses Hub applets.
 *
 * To add ANY future non-display Meta glasses app:
 *  1. Implement [GlassesApplet]
 *  2. Pass it into [AppletRegistry] in [HubCoordinator]
 *
 * Voice launch aliases, mode switching, status readouts, and launcher UI cards update automatically.
 */
class AppletRegistry(
    private val applets: List<GlassesApplet>
) {
    fun all(): List<GlassesApplet> = applets

    fun findById(id: String): GlassesApplet? = applets.firstOrNull { it.id == id }

    fun voiceSpecs(): List<AppletVoiceSpec> = applets.map { applet ->
        AppletVoiceSpec(
            id = applet.id,
            displayName = applet.displayName,
            aliases = applet.voiceAliases,
            modes = applet.modes
        )
    }

    fun summaries(): List<AppletSummary> = applets.map { it.snapshot() }
}
