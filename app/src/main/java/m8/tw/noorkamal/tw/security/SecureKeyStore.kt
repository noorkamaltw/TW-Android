package m8.tw.noorkamal.tw.security

import android.content.Context
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Secure storage for API keys and TW agent settings.
 * Supports: Gemini Live API, Groq, OpenRouter, Model & Voice configuration.
 */
object SecureKeyStore {

    private const val TAG = "SecureKeyStore"
    private const val PREFS_NAME = "tw_secure_keys"
    private const val LEGACY_PREFS_NAME = "wokitoki_secure_keys"

    // Engine Mode: "gemini_live" or "groq"
    const val ENGINE_GEMINI_LIVE = "gemini_live"
    const val ENGINE_GROQ = "groq"

    // Storage Keys
    private const val KEY_ENGINE_MODE = "agent_engine_mode"
    private const val KEY_GEMINI_API_KEY = "gemini_api_key"
    private const val KEY_GEMINI_LIVE_MODEL = "gemini_live_model"
    private const val KEY_GEMINI_VOICE = "gemini_voice"
    private const val KEY_GROQ_API_KEY = "groq_api_key"
    private const val KEY_OPENROUTER_API_KEY = "openrouter_api_key"
    private const val KEY_AI_LANGUAGE = "ai_default_language"
    private const val KEY_AGENT_ENABLED = "agent_enabled"
    private const val KEY_API_PROVIDER = "api_provider"        // "groq", "openrouter", "gemini"
    private const val KEY_PRIMARY_MODEL = "primary_model"
    private const val KEY_FALLBACK_MODEL = "fallback_model"
    private const val KEY_REQUEST_DELAY_MS = "request_delay_ms"
    private const val KEY_WAKE_WORD_ENABLED = "wake_word_enabled"
    private const val KEY_SOUND_EFFECTS_ENABLED = "sound_effects_enabled"
    private const val KEY_AUTO_READ_DRAFT = "auto_read_draft_enabled"
    private const val KEY_CALL_ANNOUNCER = "incoming_call_announcer_enabled"
    private const val KEY_SMS_LOCK_FALLBACK = "sms_lock_fallback_enabled"
    private const val KEY_AUTO_RUN_ON_UNLOCK = "auto_run_on_unlock_enabled"
    private const val KEY_APP_LANGUAGE = "app_ui_language"
    private const val KEY_SPOKEN_LANGUAGE = "spoken_voice_language"
    private const val KEY_MESSAGE_LANGUAGE = "message_reply_language"
    private const val KEY_PERSONALITY = "tw_personality_id"
    private const val KEY_CUSTOM_PERSONALITY = "tw_custom_personality"
    private const val KEY_ASSISTANT_MODE = "tw_assistant_mode"
    private const val KEY_EXTERNAL_MEMORY = "tw_external_memory"
    private const val KEY_BUBBLE_HIDE_CAPTION = "bubble_hide_caption"

    @Volatile
    private var cachedPrefs: android.content.SharedPreferences? = null
    @Volatile
    private var cachedLegacyPrefs: android.content.SharedPreferences? = null
    private val prefsLock = Any()

    private fun getEncryptedPrefs(context: Context): android.content.SharedPreferences {
        cachedPrefs?.let { return it }
        synchronized(prefsLock) {
            cachedPrefs?.let { return it }
            val appCtx = context.applicationContext
            val created = try {
                val masterKey = MasterKey.Builder(appCtx)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()

                EncryptedSharedPreferences.create(
                    appCtx,
                    PREFS_NAME,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                )
            } catch (e: Exception) {
                Log.e(TAG, "Failed to create EncryptedSharedPreferences", e)
                appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            }
            cachedPrefs = created
            return created
        }
    }

    private fun getLegacyPrefs(context: Context): android.content.SharedPreferences {
        cachedLegacyPrefs?.let { return it }
        synchronized(prefsLock) {
            cachedLegacyPrefs?.let { return it }
            val appCtx = context.applicationContext
            val created = try {
                val masterKey = MasterKey.Builder(appCtx)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()

                EncryptedSharedPreferences.create(
                    appCtx,
                    LEGACY_PREFS_NAME,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                )
            } catch (_: Exception) {
                appCtx.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
            }
            cachedLegacyPrefs = created
            return created
        }
    }

    // =========================================================================
    // === Engine Mode (Gemini Live vs Groq) ===
    // =========================================================================

    fun getEngineMode(context: Context): String {
        return getEncryptedPrefs(context).getString(KEY_ENGINE_MODE, ENGINE_GEMINI_LIVE) ?: ENGINE_GEMINI_LIVE
    }

    fun setEngineMode(context: Context, mode: String) {
        getEncryptedPrefs(context).edit().putString(KEY_ENGINE_MODE, mode).apply()
    }

    // =========================================================================
    // === Gemini Live API Settings ===
    // =========================================================================

    fun saveGeminiApiKey(context: Context, apiKey: String) {
        getEncryptedPrefs(context).edit().putString(KEY_GEMINI_API_KEY, apiKey).apply()
        getEncryptedPrefs(context).edit().putString("provider_key_gemini", apiKey).apply()
    }

    fun getGeminiApiKey(context: Context): String? {
        val key = getEncryptedPrefs(context).getString(KEY_GEMINI_API_KEY, null)
        if (!key.isNullOrEmpty()) return key
        val generic = getEncryptedPrefs(context).getString("provider_key_gemini", null)
        if (!generic.isNullOrEmpty()) return generic
        return getLegacyPrefs(context).getString(KEY_GEMINI_API_KEY, null)
    }

    fun hasGeminiApiKey(context: Context): Boolean = !getGeminiApiKey(context).isNullOrEmpty()

    fun getGeminiLiveModel(context: Context): String {
        return getEncryptedPrefs(context).getString(KEY_GEMINI_LIVE_MODEL, "gemini-3.8-live") ?: "gemini-3.8-live"
    }

    fun setGeminiLiveModel(context: Context, model: String) {
        getEncryptedPrefs(context).edit().putString(KEY_GEMINI_LIVE_MODEL, model).apply()
    }

    fun getGeminiVoice(context: Context): String {
        return getEncryptedPrefs(context).getString(KEY_GEMINI_VOICE, "Puck") ?: "Puck"
    }

    fun setGeminiVoice(context: Context, voice: String) {
        getEncryptedPrefs(context).edit().putString(KEY_GEMINI_VOICE, voice).apply()
    }

    // =========================================================================
    // === Groq API Key ===
    // =========================================================================

    fun saveGroqApiKey(context: Context, apiKey: String) {
        getEncryptedPrefs(context).edit().putString(KEY_GROQ_API_KEY, apiKey).apply()
    }

    fun getGroqApiKey(context: Context): String? {
        val key = getEncryptedPrefs(context).getString(KEY_GROQ_API_KEY, null)
        if (!key.isNullOrEmpty()) return key
        return getLegacyPrefs(context).getString(KEY_GROQ_API_KEY, null)
    }

    fun hasGroqApiKey(context: Context): Boolean = !getGroqApiKey(context).isNullOrEmpty()

    fun clearGroqApiKey(context: Context) {
        getEncryptedPrefs(context).edit().remove(KEY_GROQ_API_KEY).apply()
    }

    // =========================================================================
    // === OpenRouter API Key ===
    // =========================================================================

    fun saveOpenRouterApiKey(context: Context, apiKey: String) {
        getEncryptedPrefs(context).edit().putString(KEY_OPENROUTER_API_KEY, apiKey).apply()
    }

    fun getOpenRouterApiKey(context: Context): String? {
        val key = getEncryptedPrefs(context).getString(KEY_OPENROUTER_API_KEY, null)
        if (!key.isNullOrEmpty()) return key
        return getLegacyPrefs(context).getString(KEY_OPENROUTER_API_KEY, null)
    }

    fun hasOpenRouterApiKey(context: Context): Boolean = !getOpenRouterApiKey(context).isNullOrEmpty()

    // =========================================================================
    // === Generic Provider API Key ===
    // =========================================================================

    fun saveProviderApiKey(context: Context, providerId: String, apiKey: String) {
        getEncryptedPrefs(context).edit().putString("provider_key_$providerId", apiKey).apply()
        when (providerId) {
            "gemini" -> getEncryptedPrefs(context).edit().putString(KEY_GEMINI_API_KEY, apiKey).apply()
            "groq" -> saveGroqApiKey(context, apiKey)
            "openrouter" -> saveOpenRouterApiKey(context, apiKey)
        }
    }

    fun getProviderApiKey(context: Context, providerId: String): String? {
        val generic = getEncryptedPrefs(context).getString("provider_key_$providerId", null)
        if (!generic.isNullOrEmpty()) return generic
        return when (providerId) {
            "gemini" -> getGeminiApiKey(context)
            "groq" -> getGroqApiKey(context)
            "openrouter" -> getOpenRouterApiKey(context)
            else -> null
        }
    }

    // =========================================================================
    // === API Provider (for REST fallback / Groq mode) ===
    // =========================================================================

    fun setApiProvider(context: Context, provider: String) {
        getEncryptedPrefs(context).edit().putString(KEY_API_PROVIDER, provider).apply()
    }

    fun getApiProvider(context: Context): String {
        return getEncryptedPrefs(context).getString(KEY_API_PROVIDER, "groq") ?: "groq"
    }

    // =========================================================================
    // === Model Selection ===
    // =========================================================================

    fun setProviderPrimaryModel(context: Context, providerId: String, model: String) {
        getEncryptedPrefs(context).edit().putString("primary_model_$providerId", model).apply()
    }

    fun getProviderPrimaryModel(context: Context, providerId: String): String {
        val stored = getEncryptedPrefs(context).getString("primary_model_$providerId", null)
        if (stored != null) return stored
        return if (getApiProvider(context) == providerId) getPrimaryModel(context) else ""
    }

    fun setProviderFallbackModel(context: Context, providerId: String, model: String) {
        getEncryptedPrefs(context).edit().putString("fallback_model_$providerId", model).apply()
    }

    fun getProviderFallbackModel(context: Context, providerId: String): String {
        val stored = getEncryptedPrefs(context).getString("fallback_model_$providerId", null)
        if (stored != null) return stored
        return if (getApiProvider(context) == providerId) getFallbackModel(context) else ""
    }

    fun setPrimaryModel(context: Context, model: String) {
        getEncryptedPrefs(context).edit().putString(KEY_PRIMARY_MODEL, model).apply()
    }

    fun getPrimaryModel(context: Context): String {
        return getEncryptedPrefs(context).getString(KEY_PRIMARY_MODEL, "") ?: ""
    }

    fun setFallbackModel(context: Context, model: String) {
        getEncryptedPrefs(context).edit().putString(KEY_FALLBACK_MODEL, model).apply()
    }

    fun getFallbackModel(context: Context): String {
        return getEncryptedPrefs(context).getString(KEY_FALLBACK_MODEL, "") ?: ""
    }

    // =========================================================================
    // === Request Delay (ms between API calls) ===
    // =========================================================================

    fun setRequestDelayMs(context: Context, delayMs: Long) {
        getEncryptedPrefs(context).edit().putLong(KEY_REQUEST_DELAY_MS, delayMs).apply()
    }

    fun getRequestDelayMs(context: Context): Long {
        return getEncryptedPrefs(context).getLong(KEY_REQUEST_DELAY_MS, 500L)
    }

    // =========================================================================
    // === Language & Agent Settings ===
    // =========================================================================

    fun setDefaultLanguage(context: Context, languageCode: String) {
        getEncryptedPrefs(context).edit().putString(KEY_AI_LANGUAGE, languageCode).apply()
    }

    fun getDefaultLanguage(context: Context): String {
        return getEncryptedPrefs(context).getString(KEY_AI_LANGUAGE, "en") ?: "en"
    }

    fun getAppLanguage(context: Context): String =
        getEncryptedPrefs(context).getString(KEY_APP_LANGUAGE, "en") ?: "en"

    fun setAppLanguage(context: Context, lang: String) {
        getEncryptedPrefs(context).edit().putString(KEY_APP_LANGUAGE, lang).apply()
    }

    fun getSpokenLanguage(context: Context): String =
        getEncryptedPrefs(context).getString(KEY_SPOKEN_LANGUAGE, "en") ?: "en"

    fun setSpokenLanguage(context: Context, lang: String) {
        getEncryptedPrefs(context).edit()
            .putString(KEY_SPOKEN_LANGUAGE, lang)
            .putString(KEY_AI_LANGUAGE, lang)
            .apply()
    }

    fun getMessageLanguage(context: Context): String =
        getEncryptedPrefs(context).getString(KEY_MESSAGE_LANGUAGE, "en") ?: "en"

    fun setMessageLanguage(context: Context, lang: String) {
        getEncryptedPrefs(context).edit().putString(KEY_MESSAGE_LANGUAGE, lang).apply()
    }

    fun setAgentEnabled(context: Context, enabled: Boolean) {
        getEncryptedPrefs(context).edit().putBoolean(KEY_AGENT_ENABLED, enabled).apply()
    }

    fun isAgentEnabled(context: Context): Boolean {
        return getEncryptedPrefs(context).getBoolean(KEY_AGENT_ENABLED, false)
    }

    // =========================================================================
    // === Iron Man Wake Word & Sci-Fi SFX Settings ===
    // =========================================================================

    fun isWakeWordEnabled(context: Context): Boolean {
        return getEncryptedPrefs(context).getBoolean(KEY_WAKE_WORD_ENABLED, true)
    }

    fun setWakeWordEnabled(context: Context, enabled: Boolean) {
        getEncryptedPrefs(context).edit().putBoolean(KEY_WAKE_WORD_ENABLED, enabled).apply()
    }

    fun isSoundEffectsEnabled(context: Context): Boolean {
        return getEncryptedPrefs(context).getBoolean(KEY_SOUND_EFFECTS_ENABLED, true)
    }

    fun setSoundEffectsEnabled(context: Context, enabled: Boolean) {
        getEncryptedPrefs(context).edit().putBoolean(KEY_SOUND_EFFECTS_ENABLED, enabled).apply()
    }

    fun isAutoReadDraftEnabled(context: Context): Boolean =
        getEncryptedPrefs(context).getBoolean(KEY_AUTO_READ_DRAFT, true)

    fun setAutoReadDraftEnabled(context: Context, enabled: Boolean) {
        getEncryptedPrefs(context).edit().putBoolean(KEY_AUTO_READ_DRAFT, enabled).apply()
    }

    fun isIncomingCallAnnouncerEnabled(context: Context): Boolean =
        getEncryptedPrefs(context).getBoolean(KEY_CALL_ANNOUNCER, true)

    fun setIncomingCallAnnouncerEnabled(context: Context, enabled: Boolean) {
        getEncryptedPrefs(context).edit().putBoolean(KEY_CALL_ANNOUNCER, enabled).apply()
    }

    fun isSmsFallbackWhenLockedEnabled(context: Context): Boolean =
        getEncryptedPrefs(context).getBoolean(KEY_SMS_LOCK_FALLBACK, true)

    fun setSmsFallbackWhenLockedEnabled(context: Context, enabled: Boolean) {
        getEncryptedPrefs(context).edit().putBoolean(KEY_SMS_LOCK_FALLBACK, enabled).apply()
    }

    fun isAutoRunOnUnlockEnabled(context: Context): Boolean =
        getEncryptedPrefs(context).getBoolean(KEY_AUTO_RUN_ON_UNLOCK, true)

    fun setAutoRunOnUnlockEnabled(context: Context, enabled: Boolean) {
        getEncryptedPrefs(context).edit().putBoolean(KEY_AUTO_RUN_ON_UNLOCK, enabled).apply()
    }

    fun getPersonality(context: Context): String =
        getEncryptedPrefs(context).getString(KEY_PERSONALITY, "butler") ?: "butler"

    fun setPersonality(context: Context, id: String) {
        getEncryptedPrefs(context).edit().putString(KEY_PERSONALITY, id).apply()
    }

    fun getCustomPersonality(context: Context): String =
        getEncryptedPrefs(context).getString(KEY_CUSTOM_PERSONALITY, "") ?: ""

    fun setCustomPersonality(context: Context, text: String) {
        getEncryptedPrefs(context).edit().putString(KEY_CUSTOM_PERSONALITY, text.trim()).apply()
    }

    fun getAssistantMode(context: Context): String =
        getEncryptedPrefs(context).getString(KEY_ASSISTANT_MODE, "balanced") ?: "balanced"

    fun setAssistantMode(context: Context, mode: String) {
        getEncryptedPrefs(context).edit().putString(KEY_ASSISTANT_MODE, mode).apply()
    }

    fun getExternalMemory(context: Context): String =
        getEncryptedPrefs(context).getString(KEY_EXTERNAL_MEMORY, "") ?: ""

    fun setExternalMemory(context: Context, text: String) {
        getEncryptedPrefs(context).edit().putString(KEY_EXTERNAL_MEMORY, text.trim()).apply()
    }

    fun isBubbleCaptionHidden(context: Context): Boolean =
        getEncryptedPrefs(context).getBoolean(KEY_BUBBLE_HIDE_CAPTION, false)

    fun setBubbleCaptionHidden(context: Context, hidden: Boolean) {
        getEncryptedPrefs(context).edit().putBoolean(KEY_BUBBLE_HIDE_CAPTION, hidden).apply()
    }

    fun buildPersonalizationBlock(context: Context): String {
        val personalityId = getPersonality(context)
        val customPersona = getCustomPersonality(context)
        val modeId = getAssistantMode(context)
        val memory = getExternalMemory(context)

        val personalityDesc = when (personalityId) {
            "friendly" -> "Warm, friendly, cheerful, and supportive companion."
            "professional" -> "Calm, formal, crisp, and executive assistant tone."
            "concise" -> "Ultra-brief, direct, minimal words — zero fluff."
            "witty" -> "Sharp, clever, lightly humorous with confident charm."
            "caring" -> "Empathetic, patient, gentle, and reassuring."
            "custom" -> customPersona.ifBlank { "Helpful, smart, loyal personal AI assistant." }
            else -> "Refined, loyal, sharp, calm Iron-Man butler persona."
        }

        val modeDesc = when (modeId) {
            "fast" -> "Fast Direct Mode: prioritize speed, short direct replies, immediate execution."
            "deep" -> "Deep Thinking Mode: reason carefully step-by-step and give accurate, well-structured answers."
            "autonomous" -> "Hands-Free Autonomous Mode: handle multi-step phone tasks end-to-end with minimal chatter."
            "coding" -> "Coding Expert Mode: prioritize clean, production-ready code and architecture."
            "study" -> "Study / Tutor Mode: explain concepts clearly with simple examples."
            else -> "Balanced Mode: smart mix of speed, clarity, and helpfulness."
        }

        return buildString {
            appendLine("USER CUSTOMIZATION:")
            appendLine("- Personality: $personalityDesc")
            appendLine("- Active Mode: $modeDesc")
            if (personalityId == "custom" && customPersona.isNotBlank()) {
                appendLine("- Custom Persona Instructions: $customPersona")
            }
            if (memory.isNotBlank()) {
                appendLine()
                appendLine("IMPORTED MEMORY FROM OTHER PLATFORMS (user profile & preferences — remember this across chats):")
                appendLine(memory.take(4000))
            }
        }.trim()
    }
}
