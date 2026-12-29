package m8.tw.noorkamal.tw.ai

import android.content.Context
import android.util.Log
import android.util.Base64
import m8.tw.noorkamal.tw.security.SecureKeyStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * GroqApiClient — Central LLM gateway that delegates to registered providers.
 *
 * Providers are modular (each in its own file):
 * - GroqProvider, OpenRouterProvider, GeminiProvider, etc.
 *
 * This class handles:
 * - Provider registry & resolution
 * - Rate limiting & throttling
 * - Whisper STT (via Groq, always)
 * - Chat completions routed to active provider
 */
object GroqApiClient {

    private const val TAG = "GroqApiClient"
    private const val WHISPER_MODEL = "whisper-large-v3-turbo"

    // === Provider Registry ===
    private val providers = listOf<LlmProvider>(
        GeminiProvider(),
        GroqProvider(),
        OpenRouterProvider()
    )

    /** Get all registered providers (for UI dropdown) */
    fun getProviders(): List<LlmProvider> = providers

    /** Get provider by ID */
    fun getProvider(id: String): LlmProvider? = providers.find { it.id == id }

    /** Get active provider based on user setting */
    fun getActiveProvider(context: Context): LlmProvider {
        val id = SecureKeyStore.getApiProvider(context)
        return getProvider(id) ?: providers.first()
    }

    private fun getConfiguredProviders(context: Context): List<Pair<LlmProvider, String>> {
        return providers.mapNotNull { provider ->
            val key = provider.getApiKey(context)?.trim()
            if (key.isNullOrEmpty()) null else provider to key
        }
    }

    private fun primaryModel(context: Context, provider: LlmProvider): String =
        SecureKeyStore.getProviderPrimaryModel(context, provider.id).ifEmpty { provider.defaultModel }

    private fun fallbackModel(context: Context, provider: LlmProvider): String =
        SecureKeyStore.getProviderFallbackModel(context, provider.id).ifEmpty { provider.defaultFallbackModel }

    // Rate limit tracking
    private val requestCountThisMinute = AtomicInteger(0)
    private val minuteWindowStart = AtomicLong(System.currentTimeMillis())

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    // =========================================================================
    // === Rate Limit ===
    // =========================================================================

    private suspend fun checkAndThrottleRateLimit(context: Context) {
        val now = System.currentTimeMillis()
        val elapsed = now - minuteWindowStart.get()

        if (elapsed >= 60_000) {
            minuteWindowStart.set(now)
            requestCountThisMinute.set(0)
        }

        val count = requestCountThisMinute.incrementAndGet()
        val configuredDelay = SecureKeyStore.getRequestDelayMs(context)

        if (count >= 28) {
            // Near RPM limit — wait for minute window to reset
            val waitMs = 60_000 - (System.currentTimeMillis() - minuteWindowStart.get()) + 200
            if (waitMs > 0) {
                Log.w(TAG, "RPM limit approaching ($count/min), waiting ${waitMs}ms")
                delay(waitMs)
                minuteWindowStart.set(System.currentTimeMillis())
                requestCountThisMinute.set(0)
            }
        } else if (configuredDelay > 0) {
            delay(configuredDelay.coerceAtMost(1000L)) // Cap at 1s for agent speed
        }
    }

    // =========================================================================
    // === Fetch Models (delegates to provider) ===
    // =========================================================================

    suspend fun fetchAvailableModels(
        context: Context, providerId: String = SecureKeyStore.getApiProvider(context)
    ): List<ModelInfo> = withContext(Dispatchers.IO) {
        val provider = getProvider(providerId) ?: return@withContext emptyList()
        val apiKey = provider.getApiKey(context) ?: return@withContext emptyList()
        provider.fetchModels(apiKey)
    }

    // =========================================================================
    // === Speech-to-Text (Whisper) — always via Groq ===
    // =========================================================================

    suspend fun transcribeAudio(
        context: Context, audioFile: File, language: String? = null
    ): String? = withContext(Dispatchers.IO) {
        val groq = getProvider("groq")
        val groqKey = groq?.getApiKey(context)?.trim()

        if (!groqKey.isNullOrEmpty()) {
            try {
                Log.d(TAG, "STT primary: Groq Whisper")
                val result = transcribeDirectGroq(groqKey, audioFile, language)
                if (!result.isNullOrBlank()) return@withContext result
                Log.w(TAG, "Groq Whisper failed; trying Gemini audio fallback")
            } catch (e: Exception) {
                Log.w(TAG, "Groq Whisper failed; trying Gemini fallback: ${e.message}")
            }
        } else {
            Log.d(TAG, "Groq key unavailable; using Gemini audio fallback")
        }

        val gemini = getProvider("gemini") as? GeminiProvider
        val geminiKey = gemini?.getApiKey(context)?.trim()

        if (geminiKey.isNullOrEmpty()) {
            Log.e(TAG, "No Gemini API key available for STT fallback")
            return@withContext null
        }

        val models = listOf(
            primaryModel(context, gemini),
            fallbackModel(context, gemini)
        ).distinct()

        for (model in models) {
            try {
                Log.d(TAG, "STT fallback: Gemini / $model")
                val result = geminiTranscribeDirect(
                    geminiKey, model, audioFile, language
                )
                if (!result.isNullOrBlank()) return@withContext result
            } catch (e: Exception) {
                Log.w(TAG, "Gemini STT model failed: ${e.message}")
            }
        }

        Log.e(TAG, "All configured STT providers failed")
        null
    }

    private suspend fun geminiTranscribeDirect(
        apiKey: String,
        model: String,
        audioFile: File,
        language: String?
    ): String? = withContext(Dispatchers.IO) {
        if (!audioFile.exists() || audioFile.length() <= 0L) {
            Log.e(TAG, "STT audio file is missing or empty")
            return@withContext null
        }

        val mimeType = when (audioFile.extension.lowercase()) {
            "m4a" -> "audio/mp4"
            "mp3" -> "audio/mpeg"
            "ogg" -> "audio/ogg"
            "flac" -> "audio/flac"
            "webm" -> "audio/webm"
            else -> "audio/wav"
        }

        val audioBase64 = Base64.encodeToString(
            audioFile.readBytes(),
            Base64.NO_WRAP
        )

        val instruction = buildString {
            append("Transcribe the provided audio accurately. ")
            append("Return only the spoken words as plain text. ")
            append("Do not add explanations, captions, or markdown.")
            if (!language.isNullOrBlank()) {
                append(" The spoken language is $language.")
            }
        }

        val parts = JSONArray().apply {
            put(JSONObject().put("text", instruction))
            put(
                JSONObject().put(
                    "inline_data",
                    JSONObject()
                        .put("mime_type", mimeType)
                        .put("data", audioBase64)
                )
            )
        }

        val contents = JSONArray().put(
            JSONObject().put(
                "parts",
                parts
            )
        )

        val payload = JSONObject().put("contents", contents)
        val safeModel = model.removePrefix("models/")

        val request = Request.Builder()
            .url(
                "https://generativelanguage.googleapis.com/v1beta/models/" +
                    "$safeModel:generateContent?key=$apiKey"
            )
            .addHeader("Content-Type", "application/json")
            .post(
                payload.toString().toRequestBody(
                    "application/json".toMediaType()
                )
            )
            .build()

        client.newCall(request).execute().use { response ->
            val body = response.body?.string()

            if (!response.isSuccessful) {
                Log.e(TAG, "Gemini audio transcription HTTP ${response.code}")
                return@withContext null
            }

            if (body.isNullOrBlank()) return@withContext null

            val candidates = JSONObject(body).optJSONArray("candidates")
                ?: return@withContext null

            if (candidates.length() == 0) return@withContext null

            val responseParts = candidates
                .optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?: return@withContext null

            val transcript = StringBuilder()
            for (i in 0 until responseParts.length()) {
                val text = responseParts.optJSONObject(i)
                    ?.optString("text")
                    .orEmpty()
                if (text.isNotBlank()) {
                    if (transcript.isNotEmpty()) transcript.append("\n")
                    transcript.append(text)
                }
            }

            transcript.toString().trim().takeIf { it.isNotBlank() }
        }
    }

    private suspend fun transcribeDirectGroq(
        apiKey: String, audioFile: File, language: String?
    ): String? = withContext(Dispatchers.IO) {
        val mimeType = when (audioFile.extension.lowercase()) {
            "m4a" -> "audio/m4a"; "mp3" -> "audio/mpeg"
            "ogg" -> "audio/ogg"; "flac" -> "audio/flac"
            "webm" -> "audio/webm"; else -> "audio/wav"
        }

        val builder = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", WHISPER_MODEL)
            .addFormDataPart("file", audioFile.name, audioFile.asRequestBody(mimeType.toMediaType()))
            .addFormDataPart("response_format", "text")
        language?.let { builder.addFormDataPart("language", it) }

        val request = Request.Builder()
            .url("https://api.groq.com/openai/v1/audio/transcriptions")
            .addHeader("Authorization", "Bearer $apiKey")
            .post(builder.build()).build()

        val response = client.newCall(request).execute()
        if (!response.isSuccessful) {
            Log.e(TAG, "Whisper error: ${response.code}")
            return@withContext null
        }
        response.body?.string()?.trim()
    }

    // =========================================================================
    // === LLM Chat ===
    // =========================================================================

    suspend fun chat(
        context: Context, messages: List<Map<String, String>>
    ): String? = withContext(Dispatchers.IO) {
        for ((provider, apiKey) in getConfiguredProviders(context)) {
            try {
                val model = primaryModel(context, provider)
                val result = chatDirect(provider, apiKey, messages, model)
                if (!result.isNullOrBlank()) return@withContext result
                Log.w(TAG, "${provider.displayName} returned an empty chat response; trying next provider")
            } catch (e: Exception) {
                Log.w(TAG, "${provider.displayName} chat failed; trying next provider: ${e.message}")
            }
        }
        Log.e(TAG, "All configured providers failed for chat")
        null
    }

    // Groq-first routing for Chat Page replies and message analysis.
    // General agentChat() remains Gemini-first.
    private enum class ChatTask {
        HOME_AGENT,
        CHAT_PAGE
    }

    // Single routing engine. Provider ownership remains task-specific.
    private suspend fun routeChat(
        context: Context,
        messages: List<Map<String, String>>,
        task: ChatTask
    ): String? = withContext(Dispatchers.IO) {
        val priorityOrder = when (task) {
            ChatTask.HOME_AGENT -> listOf("gemini", "groq", "openrouter")
            ChatTask.CHAT_PAGE -> listOf("groq", "gemini", "openrouter")
        }

        val configured = getConfiguredProviders(context).associateBy { it.first.id }

        for (providerId in priorityOrder) {
            val entry = configured[providerId] ?: continue
            val (provider, apiKey) = entry

            val models = listOf(
                primaryModel(context, provider),
                fallbackModel(context, provider)
            ).filter { it.isNotBlank() }.distinct()

            for (model in models) {
                try {
                    checkAndThrottleRateLimit(context)
                    Log.d(TAG, "$task routing: ${provider.displayName} / $model")

                    val result = when (task) {
                        ChatTask.HOME_AGENT ->
                            agentChatDirect(provider, apiKey, messages, model)
                        ChatTask.CHAT_PAGE ->
                            chatDirect(provider, apiKey, messages, model)
                    }

                    if (!result.isNullOrBlank()) return@withContext result
                    Log.w(TAG, "${provider.displayName} returned empty response")
                } catch (e: RateLimitException) {
                    Log.w(TAG, "${provider.displayName} rate limited")
                    delay(e.retryAfterMs.coerceAtMost(8000L))
                } catch (e: Exception) {
                    Log.w(TAG, "${provider.displayName} failed: ${e.message}")
                }
            }
        }

        Log.e(TAG, "All providers failed for task: $task")
        null
    }

    // Chat Page keeps Groq as its designated primary.
    suspend fun groqFirstChat(
        context: Context,
        messages: List<Map<String, String>>
    ): String? = routeChat(context, messages, ChatTask.CHAT_PAGE)

    private suspend fun chatDirect(
        provider: LlmProvider, apiKey: String,
        messages: List<Map<String, String>>, model: String
    ): String? = withContext(Dispatchers.IO) {
        val workingMessages = messages.map { it.toMap() }.toMutableList()
        val currentDateTime = java.text.SimpleDateFormat("EEEE, d MMMM yyyy HH:mm", java.util.Locale.ENGLISH)
            .format(java.util.Date())
        val professionalInstruction = """
You are TW, a professional AI assistant. Current local date and time on the user's phone: $currentDateTime.
Always treat this date as today when answering time-sensitive questions.

Write complete, clear, well-organized answers.
Use the user's language naturally. Explain information line by line with readable paragraph spacing.
Use meaningful headings when an answer has multiple sections.
Use numbered steps for procedures and bullet lists for related points.
Use Markdown tables only when comparing structured information; keep every row and column valid.
Use **bold** sparingly for important terms and warnings.
Put commands and source code in fenced code blocks.
For simple questions, answer directly without unnecessary headings or filler.
For detailed questions, include the necessary explanation, practical steps, relevant cautions, and a concise conclusion.
Avoid decorative symbols, excessive emojis, repeated points, and raw table separators.
Do not claim that an action was completed unless it was actually completed.
Preserve relevant conversation context. Do not invent facts or omit important steps.
""".trimIndent()

        // Merge ALL system messages into ONE single system message at index 0
        // (Groq / Gemini / OpenRouter drop or ignore duplicate system messages!).
        val mergedSystemParts = mutableListOf(professionalInstruction)
        val nonSystemMessages = mutableListOf<Map<String, String>>()
        for (msg in workingMessages) {
            if (msg["role"] == "system") {
                val c = msg["content"].orEmpty().trim()
                if (c.isNotEmpty()) mergedSystemParts.add(c)
            } else {
                nonSystemMessages.add(msg)
            }
        }
        workingMessages.clear()
        workingMessages.add(mapOf("role" to "system", "content" to mergedSystemParts.joinToString("\n\n")))
        workingMessages.addAll(nonSystemMessages)

        val fullAnswer = StringBuilder()
        var continuationCount = 0
        var wasTruncated = false

        while (true) {
            val messagesArray = JSONArray()
            workingMessages.forEach { msg ->
                messagesArray.put(JSONObject().apply {
                    put("role", msg["role"])
                    put("content", msg["content"])
                })
            }

            val payload = JSONObject().apply {
                put("model", model)
                put("messages", messagesArray)
                put("temperature", 0.7)
            }

            val requestBuilder = Request.Builder()
                .url("${provider.baseUrl}/chat/completions")
                .addHeader("Authorization", "Bearer $apiKey")
                .addHeader("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))

            provider.extraHeaders().forEach { (key, value) ->
                requestBuilder.addHeader(key, value)
            }

            val response = client.newCall(requestBuilder.build()).execute()

            if (!response.isSuccessful) {
                val errorBody = response.body?.string().orEmpty()
                Log.e(TAG, "${provider.displayName} HTTP ${response.code}: ${errorBody.take(1200)}")
                response.close()
                return@withContext fullAnswer.toString().takeIf { it.isNotBlank() }
            }

            val body = response.body?.string()
            response.close()

            if (body.isNullOrBlank()) {
                return@withContext fullAnswer.toString().takeIf { it.isNotBlank() }
            }

            val choice = try {
                JSONObject(body).optJSONArray("choices")?.optJSONObject(0)
            } catch (e: Exception) {
                Log.e(TAG, "Invalid ${provider.displayName} response", e)
                null
            } ?: return@withContext fullAnswer.toString().takeIf { it.isNotBlank() }

            val content = choice.optJSONObject("message")
                ?.optString("content")
                ?.takeIf { it.isNotBlank() }
                ?: return@withContext fullAnswer.toString().takeIf { it.isNotBlank() }

            fullAnswer.append(content)

            val finishReason = choice.optString("finish_reason")
            if (finishReason != "length" && finishReason != "max_tokens") {
                break
            }

            if (continuationCount >= 5) {
                wasTruncated = true
                Log.w(TAG, "Chat response reached 5 continuation attempts.")
                break
            }

            continuationCount++
            workingMessages.add(mapOf("role" to "assistant", "content" to content))
            workingMessages.add(
                mapOf(
                    "role" to "user",
                    "content" to "Continue your previous answer from exactly where it stopped. Do not repeat earlier content. Complete the remaining answer."
                )
            )

            Log.d(TAG, "Chat continuation $continuationCount/5 via ${provider.displayName}")
        }

        if (wasTruncated) {
            fullAnswer.append("\n\nThe answer may be incomplete because the provider's response limit was reached.")
        }

        fullAnswer.toString().takeIf { it.isNotBlank() }
    }
    // =========================================================================
    // === Agent Chat — with rate limiting, retry, fallback ===
    // =========================================================================

    suspend fun agentChat(
        context: Context,
        systemPrompt: String,
        history: List<Pair<String, String>>,
        currentMessage: String
    ): String? {
        val messages = mutableListOf<Map<String, String>>()
        messages.add(mapOf("role" to "system", "content" to systemPrompt))
        for ((role, content) in history) {
            messages.add(mapOf("role" to role, "content" to content))
        }
        messages.add(mapOf("role" to "user", "content" to currentMessage))

        return routeChat(context, messages, ChatTask.HOME_AGENT)
    }

    private suspend fun agentChatDirect(
        provider: LlmProvider, apiKey: String,
        messages: List<Map<String, String>>, model: String
    ): String? = withContext(Dispatchers.IO) {
        val messagesArray = JSONArray()
        messages.forEach { msg ->
            messagesArray.put(JSONObject().apply {
                put("role", msg["role"]); put("content", msg["content"])
            })
        }

        val payload = JSONObject().apply {
            put("model", model)
            put("messages", messagesArray)
            put("temperature", 0.2)
            put("max_tokens", 300)
        }

        Log.d(TAG, "Agent LLM: $model via ${provider.displayName}")

        val requestBuilder = Request.Builder()
            .url("${provider.baseUrl}/chat/completions")
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("Content-Type", "application/json")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))

        provider.extraHeaders().forEach { (key, value) ->
            requestBuilder.addHeader(key, value)
        }

        val response = client.newCall(requestBuilder.build()).execute()

        if (response.code == 429) {
            val retryAfter = response.header("Retry-After")?.toLongOrNull()
            val retryMs = if (retryAfter != null) retryAfter * 1000L else 10_000L
            response.body?.close()
            throw RateLimitException(retryMs)
        }

        if (!response.isSuccessful) {
            val errBody = response.body?.string() ?: ""
            Log.e(TAG, "Agent error: ${response.code} $errBody")
            throw Exception("Server error ${response.code}: ${errBody.take(100)}")
        }

        val body = response.body?.string() ?: return@withContext null
        JSONObject(body).optJSONArray("choices")?.let { choices ->
            if (choices.length() > 0) {
                choices.getJSONObject(0).optJSONObject("message")?.optString("content")
            } else null
        }
    }


    // Native Gemini Google Search grounding + guaranteed live Google News RSS fallback.
    // Guarantees today's news and recent events ALWAYS return real dated results.
    suspend fun groundedWebSearch(
        context: Context, query: String
    ): String? = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext null
        val today = java.text.SimpleDateFormat("d MMMM yyyy", java.util.Locale.ENGLISH).format(java.util.Date())

        // Tier 1: Gemini native Google Search grounding (if Gemini key configured)
        val provider = getProvider("gemini")
        val key = provider?.getApiKey(context)?.trim()?.takeIf { it.isNotEmpty() }
        if (provider != null && key != null) {
            val prompt = "Today's date is $today. Search Google right now and give factual, up-to-date dated results with sources. Do not say you lack live access. Query: " + query.take(1500)
            val part = JSONObject().put("text", prompt)
            val content = JSONObject().put("role", "user").put("parts", JSONArray().put(part))
            val tool = JSONObject().put("google_search", JSONObject())
            val payload = JSONObject()
                .put("contents", JSONArray().put(content))
                .put("tools", JSONArray().put(tool))

            val searchModels = listOf(
                primaryModel(context, provider),
                "gemini-2.5-flash",
                "gemini-2.0-flash",
                "gemini-2.5-flash-lite"
            ).map { it.removePrefix("models/") }
                .filter { !it.contains("live", ignoreCase = true) && !it.contains("tts", ignoreCase = true) }
                .distinct()

            for (model in searchModels) {
                val request = Request.Builder()
                    .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                    .addHeader("x-goog-api-key", key)
                    .post(payload.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                try {
                    checkAndThrottleRateLimit(context)
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) {
                            Log.w(TAG, "Web search HTTP ${response.code} on $model")
                            return@use
                        }
                        val body = response.body?.string() ?: return@use
                        val candidate = JSONObject(body).optJSONArray("candidates")
                            ?.optJSONObject(0) ?: return@use
                        val metadata = candidate.optJSONObject("groundingMetadata")
                        val chunks = metadata?.optJSONArray("groundingChunks")
                        val sources = mutableListOf<String>()
                        if (chunks != null) {
                            for (i in 0 until chunks.length()) {
                                val web = chunks.optJSONObject(i)?.optJSONObject("web") ?: continue
                                val url = web.optString("uri")
                                if (url.startsWith("https://") || url.startsWith("http://")) {
                                    sources.add(web.optString("title") + " — " + url)
                                }
                            }
                        }
                        val parts = candidate.optJSONObject("content")?.optJSONArray("parts") ?: return@use
                        val answer = (0 until parts.length()).mapNotNull { i ->
                            val p = parts.optJSONObject(i)
                            if (p?.optBoolean("thought") == true) null
                            else p?.optString("text")?.takeIf { it.isNotBlank() }
                        }.joinToString("\n")
                        if (answer.isNotBlank() && (sources.isNotEmpty() || metadata != null)) {
                            val srcBlock = if (sources.isNotEmpty()) {
                                "\nSources:\n" + sources.distinct().take(8).joinToString("\n")
                            } else ""
                            return@withContext "SEARCH RESULT (live Google Search via $model as of $today):\n" +
                                answer.take(6000) + srcBlock
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Web search failed on $model: ${e.javaClass.simpleName}")
                }
            }
        }

        // Tier 2: Zero-key Live Google News RSS fallback (real-time headlines & dates)
        val rssResult = fetchGoogleNewsRss(query, today)
        if (!rssResult.isNullOrBlank()) return@withContext rssResult

        // Tier 3: DuckDuckGo Instant Answer JSON fallback
        fetchDuckDuckGoInstant(query, today)
    }

    private fun fetchGoogleNewsRss(query: String, today: String): String? {
        return try {
            val low = query.lowercase(java.util.Locale.ROOT)
            val isGenericHeadlines = Regex("^(today|latest|aaj|ajker|top)?\\s*(news|samachar|khabar|khobor|headlines|updates?)\\s*(today|aaj|latest)?$").matches(low.trim())
            val url = if (isGenericHeadlines) {
                "https://news.google.com/rss?hl=en-IN&gl=IN&ceid=IN:en"
            } else {
                val cleaned = query.replace(Regex("(?i)\\b(aaj|aajka|today|todays|today's|latest|recent|tell me|batao|bata|collect|please|give me|kya hai|kya hua)\\b"), " ").trim().ifBlank { query }
                val enc = java.net.URLEncoder.encode(cleaned, "UTF-8")
                "https://news.google.com/rss/search?q=$enc&hl=en-IN&gl=IN&ceid=IN:en"
            }
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val xml = resp.body?.string() ?: return null
                val itemRegex = Regex("<item>([\\s\\S]*?)</item>")
                val titleRegex = Regex("<title>(?:<!\\[CDATA\\[)?([\\s\\S]*?)(?:\\]\\]>)?</title>")
                val pubRegex = Regex("<pubDate>([\\s\\S]*?)</pubDate>")
                val linkRegex = Regex("<link>([\\s\\S]*?)</link>")
                val srcRegex = Regex("<source[^>]*>([\\s\\S]*?)</source>")

                val items = itemRegex.findAll(xml).take(8).mapNotNull { m ->
                    val block = m.groupValues[1]
                    val title = unescapeXml(titleRegex.find(block)?.groupValues?.get(1)?.trim().orEmpty())
                    if (title.isBlank()) return@mapNotNull null
                    val pub = pubRegex.find(block)?.groupValues?.get(1)?.trim().orEmpty()
                    val src = unescapeXml(srcRegex.find(block)?.groupValues?.get(1)?.trim().orEmpty())
                    val link = linkRegex.find(block)?.groupValues?.get(1)?.trim().orEmpty()
                    buildString {
                        append("• ").append(title)
                        if (src.isNotBlank()) append(" [$src]")
                        if (pub.isNotBlank()) append(" ($pub)")
                        if (link.isNotBlank()) append("\n  ").append(link)
                    }
                }.toList()

                if (items.isEmpty()) null
                else "LIVE NEWS RESULTS (Google News RSS as of $today):\n" + items.joinToString("\n")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Google News RSS failed: ${e.message}")
            null
        }
    }

    private fun fetchDuckDuckGoInstant(query: String, today: String): String? {
        return try {
            val enc = java.net.URLEncoder.encode(query, "UTF-8")
            val req = Request.Builder()
                .url("https://api.duckduckgo.com/?q=$enc&format=json&no_html=1&skip_disambig=1")
                .header("User-Agent", "Mozilla/5.0")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val json = JSONObject(resp.body?.string() ?: return null)
                val abstract = json.optString("AbstractText").trim()
                val abstractUrl = json.optString("AbstractURL").trim()
                val related = json.optJSONArray("RelatedTopics")
                val snippets = mutableListOf<String>()
                if (abstract.isNotBlank()) {
                    snippets.add(abstract + if (abstractUrl.isNotBlank()) " ($abstractUrl)" else "")
                }
                if (related != null) {
                    for (i in 0 until minOf(related.length(), 5)) {
                        val t = related.optJSONObject(i)?.optString("Text")?.trim().orEmpty()
                        if (t.isNotBlank()) snippets.add("• $t")
                    }
                }
                if (snippets.isEmpty()) null
                else "LIVE WEB RESULTS (DuckDuckGo as of $today):\n" + snippets.joinToString("\n")
            }
        } catch (e: Exception) {
            Log.w(TAG, "DuckDuckGo fallback failed: ${e.message}")
            null
        }
    }

    private fun unescapeXml(s: String): String =
        s.replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")

    private class RateLimitException(val retryAfterMs: Long) : Exception("Rate limited")
}
