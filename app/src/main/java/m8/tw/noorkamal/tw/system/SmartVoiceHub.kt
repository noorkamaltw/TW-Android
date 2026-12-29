package m8.tw.noorkamal.tw.system

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.telecom.TelecomManager
import android.util.Log
import androidx.core.content.ContextCompat
import m8.tw.noorkamal.tw.security.SecureKeyStore
import java.util.Locale

/**
 * Shared hub for:
 * - Background voice announcements (incoming calls, incoming messages + drafted replies)
 * - Latest auto-drafted message reply state (for voice or 1-tap send)
 * - Direct TelecomManager accept / reject ringing call actions
 */
object SmartVoiceHub {

    private const val TAG = "SmartVoiceHub"

    data class DraftReply(
        val notifKey: String,
        val appName: String,
        val sender: String,
        val incomingText: String,
        val draftText: String,
        val timestamp: Long = System.currentTimeMillis()
    )

    @Volatile
    var latestDraft: DraftReply? = null

    @Volatile
    var isRinging: Boolean = false

    @Volatile
    var lastCallerLabel: String = ""

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val main = Handler(Looper.getMainLooper())

    fun speak(context: Context, text: String) {
        if (text.isBlank()) return
        val appCtx = context.applicationContext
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
