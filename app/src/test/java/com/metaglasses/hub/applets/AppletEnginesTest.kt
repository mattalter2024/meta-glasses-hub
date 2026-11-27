package com.metaglasses.hub.applets

import com.metaglasses.hub.applets.groceries.GroceryItem
import com.metaglasses.hub.applets.groceries.GroceryVoiceIntent
import com.metaglasses.hub.applets.groceries.GroceryVoiceParser
import com.metaglasses.hub.applets.maps.DirectionDeduplicator
import com.metaglasses.hub.applets.maps.MapsDirectionParser
import com.metaglasses.hub.applets.vision.GeminiProtocol
import com.metaglasses.hub.applets.vision.LiveServerEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppletEnginesTest {

    @Test
    fun groceryParserHandlesCheckAddAndScan() {
        assertEquals(GroceryVoiceIntent.CheckOffItem("milk"), GroceryVoiceParser.parse("Check off the milk"))
        assertEquals(GroceryVoiceIntent.AddItem("oat milk"), GroceryVoiceParser.parse("Add oat milk to my grocery list"))
        assertTrue(GroceryVoiceParser.parse("Scan this") is GroceryVoiceIntent.ScanPovCamera)

        val candidates = listOf(
            GroceryItem(id = "1", text = "Organic Whole Milk", checked = false, aisle = "Dairy"),
            GroceryItem(id = "2", text = "Hass Avocados", checked = false, aisle = "Produce")
        )
        assertEquals("1", GroceryVoiceParser.findBestMatchingItem("milk", candidates)?.id)
    }

    @Test
    fun mapsParserAndDeduplicatorHandleTurnProgression() {
        val dedup = DirectionDeduplicator()
        val far = MapsDirectionParser.parse(
            MapsDirectionParser.RawNotificationPayload(
                packageName = MapsDirectionParser.GOOGLE_MAPS_PACKAGE,
                title = "850 ft · Turn right onto Market St",
                text = "toward 4th St",
                subText = "7 min · 0.6 mi"
            ),
            nowMs = 1_000L
        )
        assertNotNull(far)
        assertTrue(far!!.spokenText.contains("850 feet"))
        assertTrue(far.spokenText.contains("Market Street"))
        assertTrue(dedup.evaluate(far).shouldSpeak)

        val tick = MapsDirectionParser.parse(
            MapsDirectionParser.RawNotificationPayload(
                packageName = MapsDirectionParser.GOOGLE_MAPS_PACKAGE,
                title = "790 ft · Turn right onto Market St",
                text = "toward 4th St"
            ),
            nowMs = 3_000L
        )!!
        assertFalse(dedup.evaluate(tick).shouldSpeak)

        val imminent = MapsDirectionParser.parse(
            MapsDirectionParser.RawNotificationPayload(
                packageName = MapsDirectionParser.GOOGLE_MAPS_PACKAGE,
                title = "120 ft · Turn right onto Market St",
                text = "toward 4th St"
            ),
            nowMs = 10_000L
        )!!
        assertTrue(dedup.evaluate(imminent).shouldSpeak)
    }

    @Test
    fun geminiProtocolParsesInteractionAndLiveEvents() {
        val qaJson = """
            {
              "id": "int_123",
              "status": "completed",
              "steps": [
                {
                  "type": "model_output",
                  "content": [
                    {"type": "text", "text": "That is a bag of whole bean coffee."}
                  ]
                }
              ]
            }
        """.trimIndent()
        val parsed = GeminiProtocol.parseInteractionResponse(qaJson).getOrThrow()
        assertEquals("int_123", parsed.interactionId)
        assertEquals("That is a bag of whole bean coffee.", parsed.text)

        val liveJson = """
            {
              "serverContent": {
                "inputTranscription": {"text": "switch to groceries"},
                "turnComplete": true
              }
            }
        """.trimIndent()
        val events = GeminiProtocol.parseLiveServerMessage(liveJson)
        assertTrue(events.any { it is LiveServerEvent.InputTranscript && it.text == "switch to groceries" })
        assertTrue(events.any { it is LiveServerEvent.TurnComplete })
    }
}
