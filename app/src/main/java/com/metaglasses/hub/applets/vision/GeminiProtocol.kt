package com.metaglasses.hub.applets.vision

import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

data class QaInteractionResult(
    val interactionId: String?,
    val text: String
)

sealed interface LiveServerEvent {
    data object SetupComplete : LiveServerEvent
    data class AudioChunk(val pcm24kBytes: ByteArray, val mimeType: String) : LiveServerEvent
    data class ModelText(val text: String) : LiveServerEvent
    data class InputTranscript(val text: String) : LiveServerEvent
    data class OutputTranscript(val text: String) : LiveServerEvent
    data object TurnComplete : LiveServerEvent
    data object Interrupted : LiveServerEvent
    data class Error(val message: String) : LiveServerEvent
}

object GeminiProtocol {
    const val INTERACTIONS_URL = "https://generativelanguage.googleapis.com/v1/interactions"
    const val LIVE_WS_BASE_URL =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

    fun liveWebSocketUrl(apiKey: String): String = "$LIVE_WS_BASE_URL?key=${apiKey.trim()}"

    fun buildInteractionRequestJson(
        model: String,
        prompt: String,
        jpegBytes: ByteArray?,
        previousInteractionId: String?,
        systemInstruction: String
    ): String {
        val cleanModel = model.trim().removePrefix("models/")
        val root = JSONObject().put("model", cleanModel)
        if (systemInstruction.isNotBlank()) root.put("system_instruction", systemInstruction)
        if (!previousInteractionId.isNullOrBlank()) root.put("previous_interaction_id", previousInteractionId)

        val inputBlocks = JSONArray()
        if (jpegBytes != null && jpegBytes.isNotEmpty()) {
            inputBlocks.put(
                JSONObject()
                    .put("type", "image")
                    .put("data", Base64.getEncoder().encodeToString(jpegBytes))
                    .put("mime_type", "image/jpeg")
            )
        }
        inputBlocks.put(
            JSONObject()
                .put("type", "text")
                .put("text", prompt)
        )
        root.put("input", inputBlocks)
        return root.toString()
    }

    fun parseInteractionResponse(responseBody: String): Result<QaInteractionResult> = runCatching {
        val json = JSONObject(responseBody)
        if (json.has("error")) {
            val errObj = json.optJSONObject("error")
            val msg = errObj?.optString("message") ?: json.optString("error", "Unknown Gemini API error")
            throw IllegalStateException(msg)
        }
        val id = json.optString("id", "").ifBlank { null }
        val steps = json.optJSONArray("steps")
            ?: throw IllegalStateException("No steps returned by Gemini Interactions API.")

        val textParts = mutableListOf<String>()
        for (i in 0 until steps.length()) {
            val step = steps.optJSONObject(i) ?: continue
            if (step.optString("type") != "model_output") continue
            val content = step.optJSONArray("content") ?: continue
            for (j in 0 until content.length()) {
                val block = content.optJSONObject(j) ?: continue
                if (block.optString("type") == "text") {
                    val t = block.optString("text", "")
                    if (t.isNotEmpty()) textParts += t
                }
            }
        }
        val combined = textParts.joinToString("\n").trim()
        if (combined.isEmpty()) {
            val status = json.optString("status", "unknown")
            throw IllegalStateException("Gemini returned no text output (status=$status).")
        }
        QaInteractionResult(interactionId = id, text = combined)
    }

    fun buildLiveSetupJson(
        model: String,
        voiceName: String,
        systemInstruction: String
    ): String {
        val normalizedModel = if (model.startsWith("models/")) model.trim() else "models/${model.trim()}"
        val speechConfig = JSONObject().put(
            "voiceConfig",
            JSONObject().put(
                "prebuiltVoiceConfig",
                JSONObject().put("voiceName", voiceName.ifBlank { "Puck" })
            )
        )
        val generationConfig = JSONObject()
            .put("responseModalities", JSONArray().put("AUDIO"))
            .put("speechConfig", speechConfig)

        val setup = JSONObject()
            .put("model", normalizedModel)
            .put("generationConfig", generationConfig)
            .put("inputAudioTranscription", JSONObject())
            .put("outputAudioTranscription", JSONObject())

        if (systemInstruction.isNotBlank()) {
            setup.put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction)))
            )
        }
        return JSONObject().put("setup", setup).toString()
    }

    fun buildRealtimeAudioJson(pcm16kBytes: ByteArray): String {
        val blob = JSONObject()
            .put("mimeType", "audio/pcm;rate=16000")
            .put("data", Base64.getEncoder().encodeToString(pcm16kBytes))
        return JSONObject().put("realtimeInput", JSONObject().put("audio", blob)).toString()
    }

    fun buildRealtimeVideoJson(jpegBytes: ByteArray): String {
        val blob = JSONObject()
            .put("mimeType", "image/jpeg")
            .put("data", Base64.getEncoder().encodeToString(jpegBytes))
        return JSONObject().put("realtimeInput", JSONObject().put("video", blob)).toString()
    }

    fun buildRealtimeTextJson(text: String): String =
        JSONObject().put("realtimeInput", JSONObject().put("text", text)).toString()

    fun buildRealtimeAudioStreamEndJson(): String =
        JSONObject().put("realtimeInput", JSONObject().put("audioStreamEnd", true)).toString()

    fun parseLiveServerMessage(rawJson: String): List<LiveServerEvent> {
        val events = mutableListOf<LiveServerEvent>()
        val root = runCatching { JSONObject(rawJson) }.getOrElse { err ->
            return listOf(LiveServerEvent.Error("Malformed server frame: ${err.message}"))
        }
        if (root.has("error")) {
            val errObj = root.optJSONObject("error")
            val msg = errObj?.optString("message") ?: root.optString("error", "Live API error")
            events += LiveServerEvent.Error(msg)
            return events
        }
        if (root.has("setupComplete")) events += LiveServerEvent.SetupComplete
        val serverContent = root.optJSONObject("serverContent") ?: return events
        if (serverContent.optBoolean("interrupted", false)) events += LiveServerEvent.Interrupted

        val inputTrans = serverContent.optJSONObject("inputTranscription")
            ?: serverContent.optJSONObject("inputAudioTranscription")
        val inputText = inputTrans?.optString("text", "").orEmpty()
        if (inputText.isNotEmpty()) events += LiveServerEvent.InputTranscript(inputText)

        val outputTrans = serverContent.optJSONObject("outputTranscription")
            ?: serverContent.optJSONObject("outputAudioTranscription")
        val outputText = outputTrans?.optString("text", "").orEmpty()
        if (outputText.isNotEmpty()) events += LiveServerEvent.OutputTranscript(outputText)

        val parts = serverContent.optJSONObject("modelTurn")?.optJSONArray("parts")
        if (parts != null) {
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                val text = part.optString("text", "")
                if (text.isNotEmpty()) events += LiveServerEvent.ModelText(text)
                val inlineData = part.optJSONObject("inlineData")
                if (inlineData != null) {
                    val mimeType = inlineData.optString("mimeType", "")
                    val data = inlineData.optString("data", "")
                    if (mimeType.startsWith("audio/") && data.isNotEmpty()) {
                        runCatching { Base64.getDecoder().decode(data) }
                            .onSuccess { bytes -> events += LiveServerEvent.AudioChunk(bytes, mimeType) }
                    }
                }
            }
        }
        if (serverContent.optBoolean("turnComplete", false)) events += LiveServerEvent.TurnComplete
        return events
    }
}
