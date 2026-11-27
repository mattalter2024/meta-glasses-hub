package com.metaglasses.hub.core.data

import android.content.Context
import com.metaglasses.hub.BuildConfig

enum class WakeTriggerMode(val label: String, val subtitle: String) {
    HEY_META_AND_TEMPLE(
        "Hey Meta + Temple Tap (Low Battery)",
        "Uses Meta DAT VoiceInvocations + temple tap. Keeps A2DP stereo & max glasses battery."
    ),
    ALWAYS_ON_WAKE_WORD(
        "Always-On Voice Wake Word",
        "Listens over Bluetooth mic for your custom wake phrase while glasses are worn (auto-pauses when doffed)."
    )
}

data class HubSettings(
    // Launcher & Wake
    val wakeMode: WakeTriggerMode = WakeTriggerMode.HEY_META_AND_TEMPLE,
    val wakePhrase: String = DEFAULT_WAKE_PHRASE,
    val autoSleepOnDoff: Boolean = true,
    val preferGlassesAudio: Boolean = true,
    val speechRate: Float = 1.06f,
    // Gemini Vision
    val geminiApiKey: String = "",
    val qaModel: String = DEFAULT_QA_MODEL,
    val liveModel: String = DEFAULT_LIVE_MODEL,
    val liveVoice: String = DEFAULT_LIVE_VOICE,
    val visionSystemPrompt: String = DEFAULT_VISION_SYSTEM_PROMPT,
    // Keep Groceries
    val keepServerUrl: String = DEFAULT_KEEP_SERVER_URL,
    val keepListTitle: String = DEFAULT_KEEP_LIST_TITLE,
    val keepAutoCheckScans: Boolean = true,
    val keepMinConfidence: Float = 0.70f,
    // Maps Bridge
    val mapsOnlySpeakWhenWearing: Boolean = false,
    val mapsAnnounceApproachThresholds: Boolean = true,
    val mapsPlayPreCueChime: Boolean = true,
    // Published App Updates (GitHub)
    val githubOwner: String = DEFAULT_GITHUB_OWNER,
    val githubToken: String = "",
    val autoDiscoverGitHubApps: Boolean = true,
    val autoCheckUpdatesOnLaunch: Boolean = true,
    val extraUpdateRepos: String = ""
) {
    companion object {
        const val DEFAULT_WAKE_PHRASE = "hey glasses"
        const val DEFAULT_GITHUB_OWNER = "mattalter2024"
        const val DEFAULT_QA_MODEL = "gemini-4-hydrogen"
        const val DEFAULT_LIVE_MODEL = "gemini-3.8-live"
        const val DEFAULT_LIVE_VOICE = "Puck"
        const val DEFAULT_VISION_SYSTEM_PROMPT =
            "You are a concise, natural hands-free AI assistant running through the user's non-display Meta smart glasses. " +
                "Describe what their glasses camera sees clearly and briefly as if speaking aloud. " +
                "Avoid markdown formatting, bullet lists, or long preambles unless asked."
        const val DEFAULT_KEEP_SERVER_URL = "http://10.0.2.2:8787"
        const val DEFAULT_KEEP_LIST_TITLE = "Grocery List"

        val QA_MODEL_PRESETS = listOf(
            "gemini-4-hydrogen",
            "gemini-4-argon",
            "gemini-4-neon",
            "gemini-4-carbon"
        )
        val LIVE_MODEL_PRESETS = listOf(
            "gemini-3.8-live",
            "gemini-3.8-live-extended-thinking"
        )
        val VOICE_PRESETS = listOf("Puck", "Charon", "Kore", "Fenrir", "Aoede")
        val WAKE_PHRASE_PRESETS = listOf("hey glasses", "ok glasses", "hey hub", "jarvis")
    }
}

class HubSettingsRepository(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): HubSettings {
        val savedKey = prefs.getString(KEY_GEMINI_API_KEY, null)?.trim().orEmpty()
        val effectiveKey = savedKey.ifEmpty { BuildConfig.GEMINI_API_KEY.trim() }
        val wakeModeName = prefs.getString(KEY_WAKE_MODE, WakeTriggerMode.HEY_META_AND_TEMPLE.name)
        val wakeMode = runCatching { WakeTriggerMode.valueOf(wakeModeName ?: "") }
            .getOrDefault(WakeTriggerMode.HEY_META_AND_TEMPLE)

        return HubSettings(
            wakeMode = wakeMode,
            wakePhrase = prefs.getString(KEY_WAKE_PHRASE, HubSettings.DEFAULT_WAKE_PHRASE)
                ?.trim().orEmpty().ifEmpty { HubSettings.DEFAULT_WAKE_PHRASE },
            autoSleepOnDoff = prefs.getBoolean(KEY_AUTO_SLEEP_DOFF, true),
            preferGlassesAudio = prefs.getBoolean(KEY_PREFER_GLASSES_AUDIO, true),
            speechRate = prefs.getFloat(KEY_SPEECH_RATE, 1.06f).coerceIn(0.8f, 1.5f),
            geminiApiKey = effectiveKey,
            qaModel = prefs.getString(KEY_QA_MODEL, HubSettings.DEFAULT_QA_MODEL)
                ?.trim().orEmpty().ifEmpty { HubSettings.DEFAULT_QA_MODEL },
            liveModel = prefs.getString(KEY_LIVE_MODEL, HubSettings.DEFAULT_LIVE_MODEL)
                ?.trim().orEmpty().ifEmpty { HubSettings.DEFAULT_LIVE_MODEL },
            liveVoice = prefs.getString(KEY_LIVE_VOICE, HubSettings.DEFAULT_LIVE_VOICE)
                ?.trim().orEmpty().ifEmpty { HubSettings.DEFAULT_LIVE_VOICE },
            visionSystemPrompt = prefs.getString(KEY_VISION_PROMPT, HubSettings.DEFAULT_VISION_SYSTEM_PROMPT)
                ?.trim().orEmpty().ifEmpty { HubSettings.DEFAULT_VISION_SYSTEM_PROMPT },
            keepServerUrl = prefs.getString(KEY_KEEP_URL, HubSettings.DEFAULT_KEEP_SERVER_URL)
                ?.trim()?.trimEnd('/').orEmpty().ifEmpty { HubSettings.DEFAULT_KEEP_SERVER_URL },
            keepListTitle = prefs.getString(KEY_KEEP_TITLE, HubSettings.DEFAULT_KEEP_LIST_TITLE)
                ?.trim().orEmpty().ifEmpty { HubSettings.DEFAULT_KEEP_LIST_TITLE },
            keepAutoCheckScans = prefs.getBoolean(KEY_KEEP_AUTO_CHECK, true),
            keepMinConfidence = prefs.getFloat(KEY_KEEP_MIN_CONF, 0.70f).coerceIn(0.5f, 0.95f),
            mapsOnlySpeakWhenWearing = prefs.getBoolean(KEY_MAPS_WEARING_ONLY, false),
            mapsAnnounceApproachThresholds = prefs.getBoolean(KEY_MAPS_THRESHOLDS, true),
            mapsPlayPreCueChime = prefs.getBoolean(KEY_MAPS_CHIME, true),
            githubOwner = prefs.getString(KEY_GITHUB_OWNER, HubSettings.DEFAULT_GITHUB_OWNER)
                ?.trim().orEmpty().ifEmpty { HubSettings.DEFAULT_GITHUB_OWNER },
            githubToken = prefs.getString(KEY_GITHUB_TOKEN, "")?.trim().orEmpty(),
            autoDiscoverGitHubApps = prefs.getBoolean(KEY_AUTO_DISCOVER_REPOS, true),
            autoCheckUpdatesOnLaunch = prefs.getBoolean(KEY_AUTO_CHECK_UPDATES, true),
            extraUpdateRepos = prefs.getString(KEY_EXTRA_UPDATE_REPOS, "")?.trim().orEmpty()
        )
    }

    fun save(settings: HubSettings) {
        prefs.edit()
            .putString(KEY_WAKE_MODE, settings.wakeMode.name)
            .putString(KEY_WAKE_PHRASE, settings.wakePhrase.trim().lowercase().ifEmpty { HubSettings.DEFAULT_WAKE_PHRASE })
            .putBoolean(KEY_AUTO_SLEEP_DOFF, settings.autoSleepOnDoff)
            .putBoolean(KEY_PREFER_GLASSES_AUDIO, settings.preferGlassesAudio)
            .putFloat(KEY_SPEECH_RATE, settings.speechRate.coerceIn(0.8f, 1.5f))
            .putString(KEY_GEMINI_API_KEY, settings.geminiApiKey.trim())
            .putString(KEY_QA_MODEL, settings.qaModel.trim().ifEmpty { HubSettings.DEFAULT_QA_MODEL })
            .putString(KEY_LIVE_MODEL, settings.liveModel.trim().ifEmpty { HubSettings.DEFAULT_LIVE_MODEL })
            .putString(KEY_LIVE_VOICE, settings.liveVoice.trim().ifEmpty { HubSettings.DEFAULT_LIVE_VOICE })
            .putString(KEY_VISION_PROMPT, settings.visionSystemPrompt.trim().ifEmpty { HubSettings.DEFAULT_VISION_SYSTEM_PROMPT })
            .putString(KEY_KEEP_URL, settings.keepServerUrl.trim().trimEnd('/').ifEmpty { HubSettings.DEFAULT_KEEP_SERVER_URL })
            .putString(KEY_KEEP_TITLE, settings.keepListTitle.trim().ifEmpty { HubSettings.DEFAULT_KEEP_LIST_TITLE })
            .putBoolean(KEY_KEEP_AUTO_CHECK, settings.keepAutoCheckScans)
            .putFloat(KEY_KEEP_MIN_CONF, settings.keepMinConfidence.coerceIn(0.5f, 0.95f))
            .putBoolean(KEY_MAPS_WEARING_ONLY, settings.mapsOnlySpeakWhenWearing)
            .putBoolean(KEY_MAPS_THRESHOLDS, settings.mapsAnnounceApproachThresholds)
            .putBoolean(KEY_MAPS_CHIME, settings.mapsPlayPreCueChime)
            .putString(KEY_GITHUB_OWNER, settings.githubOwner.trim().ifEmpty { HubSettings.DEFAULT_GITHUB_OWNER })
            .putString(KEY_GITHUB_TOKEN, settings.githubToken.trim())
            .putBoolean(KEY_AUTO_DISCOVER_REPOS, settings.autoDiscoverGitHubApps)
            .putBoolean(KEY_AUTO_CHECK_UPDATES, settings.autoCheckUpdatesOnLaunch)
            .putString(KEY_EXTRA_UPDATE_REPOS, settings.extraUpdateRepos.trim())
            .apply()
    }

    private companion object {
        const val PREFS_NAME = "meta_glasses_hub_settings"
        const val KEY_WAKE_MODE = "wake_mode"
        const val KEY_WAKE_PHRASE = "wake_phrase"
        const val KEY_AUTO_SLEEP_DOFF = "auto_sleep_doff"
        const val KEY_PREFER_GLASSES_AUDIO = "prefer_glasses_audio"
        const val KEY_SPEECH_RATE = "speech_rate"
        const val KEY_GEMINI_API_KEY = "gemini_api_key"
        const val KEY_QA_MODEL = "qa_model"
        const val KEY_LIVE_MODEL = "live_model"
        const val KEY_LIVE_VOICE = "live_voice"
        const val KEY_VISION_PROMPT = "vision_prompt"
        const val KEY_KEEP_URL = "keep_url"
        const val KEY_KEEP_TITLE = "keep_title"
        const val KEY_KEEP_AUTO_CHECK = "keep_auto_check"
        const val KEY_KEEP_MIN_CONF = "keep_min_conf"
        const val KEY_MAPS_WEARING_ONLY = "maps_wearing_only"
        const val KEY_MAPS_THRESHOLDS = "maps_thresholds"
        const val KEY_MAPS_CHIME = "maps_chime"
        const val KEY_GITHUB_OWNER = "github_owner"
        const val KEY_GITHUB_TOKEN = "github_token"
        const val KEY_AUTO_DISCOVER_REPOS = "auto_discover_repos"
        const val KEY_AUTO_CHECK_UPDATES = "auto_check_updates"
        const val KEY_EXTRA_UPDATE_REPOS = "extra_update_repos"
    }
}
