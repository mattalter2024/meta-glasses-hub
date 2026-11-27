package com.metaglasses.hub.core.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HubVoiceRouterTest {

    private val defaultApplets = listOf(
        AppletVoiceSpec(
            id = "vision",
            displayName = "Gemini Vision",
            aliases = listOf("gemini vision", "gemini live", "vision live", "vision", "gemini", "camera", "live"),
            modes = listOf("qa", "live")
        ),
        AppletVoiceSpec(
            id = "groceries",
            displayName = "Keep Groceries",
            aliases = listOf("keep groceries", "grocery list", "shopping list", "groceries", "shopping", "keep"),
            modes = listOf("default", "scan")
        ),
        AppletVoiceSpec(
            id = "maps",
            displayName = "Maps Bridge",
            aliases = listOf("maps bridge", "google maps", "maps", "navigation", "directions", "navigate"),
            modes = listOf("bridge", "navigate")
        )
    )

    @Test
    fun wakeWordOnlyTriggersPrompt() {
        val cmd = HubVoiceRouter.parseCommand("Hey glasses", defaultApplets)
        assertEquals(HubCommand.WakeOnly, cmd)
    }

    @Test
    fun oneBreathWakePhraseLaunchesGroceries() {
        val cmd = HubVoiceRouter.parseCommand("Hey glasses open groceries", defaultApplets)
        assertEquals(HubCommand.LaunchApplet("groceries", null, null), cmd)
    }

    @Test
    fun launchesGeminiLiveModeDirectly() {
        val cmd = HubVoiceRouter.parseCommand("Start Gemini Live", defaultApplets)
        assertEquals(HubCommand.LaunchApplet("vision", "live", null), cmd)
    }

    @Test
    fun launchesVisionQaWithOneShotQuery() {
        val cmd = HubVoiceRouter.parseCommand("Ask vision what brand of coffee is this", defaultApplets)
        assertEquals(
            HubCommand.LaunchApplet("vision", null, "what brand of coffee is this"),
            cmd
        )
    }

    @Test
    fun launchesMapsWithNavigationDestination() {
        val cmd = HubVoiceRouter.parseCommand("Navigate to Trader Joe's", defaultApplets)
        assertEquals(
            HubCommand.LaunchApplet("maps", "navigate", "Trader Joe's"),
            cmd
        )
    }

    @Test
    fun strictModeInsideActiveAppletDoesNotHijackNormalSpeech() {
        val cmd = HubVoiceRouter.parseCommand(
            utterance = "check off whole milk",
            applets = defaultApplets,
            requireExplicitVerbForApplet = true
        )
        assertTrue(cmd is HubCommand.Unmatched)
        assertEquals("check off whole milk", (cmd as HubCommand.Unmatched).cleanedUtterance)
    }

    @Test
    fun strictModeAllowsExplicitSwitchAndEscapeCommands() {
        val switchCmd = HubVoiceRouter.parseCommand(
            utterance = "switch to groceries",
            applets = defaultApplets,
            requireExplicitVerbForApplet = true
        )
        assertEquals(HubCommand.LaunchApplet("groceries", null, null), switchCmd)

        val closeCmd = HubVoiceRouter.parseCommand(
            utterance = "end live session",
            applets = defaultApplets,
            requireExplicitVerbForApplet = true
        )
        assertEquals(HubCommand.StopApplet(appletId = null, stopAll = false), closeCmd)

        val stopMaps = HubVoiceRouter.parseCommand(
            utterance = "stop maps",
            applets = defaultApplets,
            requireExplicitVerbForApplet = true
        )
        assertEquals(HubCommand.StopApplet(appletId = "maps", stopAll = false), stopMaps)
    }

    @Test
    fun futureAppletRegisteredDynamicallyIsRoutableByVoice() {
        val withFutureApplet = defaultApplets + AppletVoiceSpec(
            id = "notes",
            displayName = "Voice Notes",
            aliases = listOf("voice notes", "notes", "memo")
        )
        val cmd = HubVoiceRouter.parseCommand("Hey glasses open notes buy birthday card", withFutureApplet)
        assertEquals(HubCommand.LaunchApplet("notes", null, "buy birthday card"), cmd)
    }

    @Test
    fun extractAfterWakePhraseIgnoresUnrelatedSpeech() {
        assertNull(HubVoiceRouter.extractAfterWakePhrase("what time is dinner", "hey glasses"))
        assertEquals("open vision", HubVoiceRouter.extractAfterWakePhrase("jarvis open vision", "jarvis"))
    }

    @Test
    fun parsesVoiceUpdateCheckAndPullCommands() {
        assertEquals(
            HubCommand.CheckUpdates,
            HubVoiceRouter.parseCommand("Hey glasses check for updates", defaultApplets)
        )
        assertEquals(
            HubCommand.PullUpdates(null),
            HubVoiceRouter.parseCommand("Pull latest updates", defaultApplets)
        )
        assertEquals(
            HubCommand.PullUpdates("gemini vision"),
            HubVoiceRouter.parseCommand("Update Gemini Vision", defaultApplets)
        )
    }
}
