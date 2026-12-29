package m8.tw.noorkamal.tw.system

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.telecom.TelecomManager
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import m8.tw.noorkamal.tw.security.SecureKeyStore
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Shared hub for:
 * - Background voice announcements (Gemini TTS first, Android phone TTS fallback)
 * - Latest incoming message cache (drafts reply ONLY when user asks)
 * - Latest on-demand drafted message reply state (for voice or 1-tap send)
 * - Direct TelecomManager accept / reject ringing call actions
 */
object SmartVoiceHub {

    private const val TAG = "SmartVoiceHub"

    data class IncomingMessage(
        val notifKey: String,
        val appName: String,
        val sender: String,
        val incomingText: String,
        val canReply: Boolean,
        val timestamp: Long = System.currentTimeMillis()
    )

    data class DraftReply(
        val notifKey: String,
        val appName: String,
        val sender: String,
        val incomingText: String,
        val draftText: String,
        val timestamp: Long = System.currentTimeMillis()
    )

    @Volatile
    var lastIncomingMessage: IncomingMessage? = null

    @Volatile
    var latestDraft: DraftReply? = null

    @Volatile
    var isRinging: Boolean = false

    @Volatile
    var lastCallerLabel: String = ""

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    @Volatile private var activeTrack: AudioTrack? = null
    @Volatile private var stopRequested = false
    @Volatile private var isGeminiSpeaking = false
    private val main = Handler(Looper.getMainLooper())
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    fun isSpeaking(): Boolean = isGeminiSpeaking || (tts?.isSpeaking == true)

    fun stopSpeaking() {
        stopRequested = true
        isGeminiSpeaking = false
        try {
            activeTrack?.pause()
            activeTrack?.flush()
            activeTrack?.stop()
        } catch (_: Exception) {}
        try {
            tts?.stop()
        } catch (_: Exception) {}
    }

    /**
     * Speaks text using Gemini TTS first (matching configured Gemini API key & voice).
     * Automatically falls back to Android phone TextToSpeech if Gemini key is missing or fails.
     */
    fun speak(context: Context, text: String) {
        if (text.isBlank()) return
        stopRequested = false
        val appCtx = context.applicationContext
        val apiKey = SecureKeyStore.getGeminiApiKey(appCtx)?.trim()
        if (apiKey.isNullOrBlank()) {
            speakWithPhoneTts(appCtx, text)
            return
        }
        ioScope.launch {
            val ok = trySpeakWithGeminiTts(appCtx, apiKey, text)
            if (!ok) {
                Log.w(TAG, "Gemini TTS failed/unavailable — falling back to phone TTS")
                speakWithPhoneTts(appCtx, text)
            }
        }
    }

    private fun trySpeakWithGeminiTts(context: Context, apiKey: String, text: String): Boolean {
        return try {
            val voice = SecureKeyStore.getGeminiVoice(context).ifBlank { "Kore" }
            val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash-preview-tts:generateContent?key=$apiKey"
            val bodyJson = JSONObject().apply {
                put("contents", JSONArray().put(JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", text)))
                }))
                put("generationConfig", JSONObject().apply {
                    put("responseModalities", JSONArray().put("AUDIO"))
                    put("speechConfig", JSONObject().apply {
                        put("voiceConfig", JSONObject().apply {
                            put("prebuiltVoiceConfig", JSONObject().apply {
                                put("voiceName", voice)
                            })
                        })
                    })
                })
            }
            val request = Request.Builder()
                .url(url)
                .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
                .build()

            httpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "Gemini TTS HTTP ${resp.code}")
                    return false
                }
                val raw = resp.body?.string() ?: return false
                val json = JSONObject(raw)
                val part = json.optJSONArray("candidates")
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                    ?.optJSONObject(0)
                    ?.optJSONObject("inlineData") ?: return false
                val b64 = part.optString("data")
                if (b64.isBlank()) return false
                val mime = part.optString("mimeType", "audio/L16;codec=pcm;rate=24000")
                val sampleRate = Regex("rate=(\\d+)").find(mime)?.groupValues?.get(1)?.toIntOrNull() ?: 24000
                val pcmBytes = Base64.decode(b64, Base64.DEFAULT)
                playPcm24k(pcmBytes, sampleRate)
                true
            }
        } catch (e: Exception) {
            Log.w(TAG, "Gemini TTS exception: ${e.message}")
            false
        }
    }

    private fun playPcm24k(pcmData: ByteArray, sampleRate: Int) {
        if (pcmData.isEmpty()) return
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(pcmData.size)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()

        activeTrack = track
        isGeminiSpeaking = true
        try {
            track.write(pcmData, 0, pcmData.size)
            track.play()
            val durationMs = ((pcmData.size.toLong() * 1000L) / (sampleRate * 2L)).coerceIn(300L, 30_000L)
            val end = System.currentTimeMillis() + durationMs + 200L
            while (System.currentTimeMillis() < end && !stopRequested) {
                Thread.sleep(60L)
            }
        } finally {
            isGeminiSpeaking = false
            activeTrack = null
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    private fun speakWithPhoneTts(appCtx: Context, text: String) {
        main.post {
            try {
                if (tts == null) {
                    tts = TextToSpeech(appCtx) { status ->
                        if (status == TextToSpeech.SUCCESS) {
                            ttsReady = true
                            configureTts(appCtx)
                            doSpeak(text)
                        } else {
                            Log.w(TAG, "Background TTS init failed")
                        }
                    }
                } else if (ttsReady) {
                    configureTts(appCtx)
                    doSpeak(text)
                }
            } catch (e: Exception) {
                Log.w(TAG, "TTS speak error: ${e.message}")
            }
        }
    }

    private fun configureTts(ctx: Context) {
        try {
            val lang = SecureKeyStore.getSpokenLanguage(ctx)
            val region = when (lang) {
                "ms" -> "MY"
                "bn" -> "IN"
                "hi" -> "IN"
                else -> "US"
            }
            val locale = Locale.Builder().setLanguage(lang.ifBlank { "en" }).setRegion(region).build()
            tts?.setLanguage(locale)
            tts?.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
        } catch (_: Exception) {}
    }

    private fun doSpeak(text: String) {
        try {
            tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "smart_${System.currentTimeMillis()}")
        } catch (e: Exception) {
            Log.w(TAG, "doSpeak failed: ${e.message}")
        }
    }

    fun generateSmartDraft(sender: String, incomingText: String, msgLang: String = "en"): String {
        val low = incomingText.lowercase(Locale.ROOT)
        val name = sender.trim().take(24)
        return when (msgLang) {
            "hi_roman" -> when {
                Regex("(kahan ho|where are you|kidhar)").containsMatchIn(low) -> "Main abhi yahin hoon $name, thodi der me batata hoon."
                Regex("(call|phone|baat)").containsMatchIn(low) -> "Abhi busy hoon $name, free hoke call karta hoon."
                Regex("(milte|meet|aate|aa jao)").containsMatchIn(low) -> "Haan $name, confirm karke batata hoon."
                Regex("\\b(hi|hello|hey|namaste|salam|gm)\\b").containsMatchIn(low) -> "Hello $name! Bolo, kaise ho?"
                low.contains("?") -> "Haan $name, check karke reply deta hoon."
                else -> "Okay $name, maine message dekh liya."
            }
            "bn_roman" -> when {
                Regex("(kothay|kahan|where)").containsMatchIn(low) -> "Ami ekhon ekhanei achi $name, ektu por janacchi."
                Regex("(call|phone|kotha)").containsMatchIn(low) -> "Ekhon ektu busy achi $name, free hoye call korbo."
                Regex("(dekha|meet|ashbo)").containsMatchIn(low) -> "Hya $name, confirm kore janacchi."
                Regex("\\b(hi|hello|hey|salam|gm)\\b").containsMatchIn(low) -> "Hello $name! Kemon acho?"
                low.contains("?") -> "Hya $name, dekhe reply dicchi."
                else -> "Thik ache $name, message dekhechi."
            }
            else -> when {
                Regex("(where are you|kahan ho|kothay)").containsMatchIn(low) -> "I'm right here $name, I'll update you shortly."
                Regex("(call|phone)").containsMatchIn(low) -> "I'm a bit busy right now $name, I'll call you back soon."
                Regex("(meet|milte|dekha)").containsMatchIn(low) -> "Sounds good $name, let me confirm and get back to you."
                Regex("\\b(hi|hello|hey|gm|good morning)\\b").containsMatchIn(low) -> "Hello $name! How are you doing?"
                low.contains("?") -> "Got it $name, I'll check and reply shortly."
                else -> "Okay $name, I saw your message."
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun answerIncomingCall(context: Context): String {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED) {
            return "❌ Call answer karne ke liye ANSWER_PHONE_CALLS permission chahiye."
        }
        return try {
            val tm = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            @Suppress("DEPRECATION")
            tm.acceptRingingCall()
            isRinging = false
            "✅ Call utha liya hai."
        } catch (e: Exception) {
            Log.e(TAG, "answerIncomingCall failed", e)
            "❌ Call answer nahi hui: ${e.message}"
        }
    }

    @SuppressLint("MissingPermission")
    fun rejectIncomingCall(context: Context): String {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED) {
            return "❌ Call cut karne ke liye ANSWER_PHONE_CALLS permission chahiye."
        }
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val tm = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                @Suppress("DEPRECATION")
                val ended = tm.endCall()
                isRinging = false
                if (ended) "✅ Call cut kar diya hai." else "⚠️ Call cut dispatch hua, phone check karein."
            } else {
                "❌ Android 9+ chahiye call cut karne ke liye."
            }
        } catch (e: Exception) {
            Log.e(TAG, "rejectIncomingCall failed", e)
            "❌ Call cut nahi hui: ${e.message}"
        }
    }
}
