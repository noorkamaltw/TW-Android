package m8.tw.noorkamal.tw.audio

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import m8.tw.noorkamal.tw.security.SecureKeyStore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * WakeWordDetector — Background hands-free continuous wake-word listener.
 *
 * Listens for: "TW", "Hey TW", "Ok TW", "Hi TW", "Hello TW"
 * Automatically pauses when Gemini Live or mic recording is active, and resumes when idle.
 */
class WakeWordDetector(
    private val context: Context,
    private val onWakeWordDetected: (matchedPhrase: String) -> Unit
) {

    companion object {
        private const val TAG = "WakeWordDetector"

        // Matches "Hey TW", "Hello TW", "Hi TW", "Ok TW", "TW", plus common Indian/Bangla STT variants
        // ("hey tv", "hello tv", "t w", "tea w", "tee w", "hey two", "hello two", "tiwi").
        // Word boundaries prevent false triggers on words like "between", "network", "twist".
        private val WAKE_REGEX = Regex(
            "\\b((hey|hello|hi|ok|okay)\\s+(tw|t\\s*w|t\\.w\\.?|tv|t\\s*v|two|tea\\s*w|tee\\s*w|tiwi|t\\s*u)|tw|t\\.w\\.?|t\\s+w|tiwi|tea\\s*w|tee\\s*w)\\b",
            RegexOption.IGNORE_CASE
        )
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private var speechRecognizer: SpeechRecognizer? = null
    private val isListeningActive = AtomicBoolean(false)
    private val isPaused = AtomicBoolean(false)
    private val generation = AtomicInteger(0)
    private var useOnDevice = false
    private var consecutiveErrors = 0

    private var restartRunnable: Runnable? = null

    private fun runOnMainSyncOrPost(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action()
        else mainHandler.post(action)
    }

    fun start() {
        if (!SecureKeyStore.isWakeWordEnabled(context)) {
            Log.d(TAG, "Wake word is disabled in settings")
            return
        }

        if (isListeningActive.getAndSet(true) && !isPaused.get()) return
        isPaused.set(false)
        consecutiveErrors = 0
        useOnDevice = false
        val gen = generation.incrementAndGet()

        runOnMainSyncOrPost {
            if (gen == generation.get() && isListeningActive.get() && !isPaused.get()) {
                initRecognizerAndListen()
            }
        }
    }

    fun pause() {
        isPaused.set(true)
        val gen = generation.incrementAndGet()
        cancelPendingRestart()
        runOnMainSyncOrPost {
            if (gen != generation.get()) return@runOnMainSyncOrPost
            try {
                // Fully destroy recognizer so Android releases the mic & audio focus immediately
                // (prevents music/video playback from pausing on OEM ROMs).
                speechRecognizer?.stopListening()
                speechRecognizer?.cancel()
                speechRecognizer?.destroy()
            } catch (_: Exception) {}
            speechRecognizer = null
            restoreBeepStreams()
        }
    }

    fun resume(delayMs: Long = 0L) {
        if (!SecureKeyStore.isWakeWordEnabled(context)) return
        isPaused.set(false)
        isListeningActive.set(true)
        consecutiveErrors = 0
        useOnDevice = false
        val gen = generation.incrementAndGet()
        cancelPendingRestart()
        val r = Runnable {
            if (gen == generation.get() && isListeningActive.get() && !isPaused.get()) {
                initRecognizerAndListen()
            }
        }
        restartRunnable = r
        if (delayMs <= 0L) runOnMainSyncOrPost { r.run() }
        else mainHandler.postDelayed(r, delayMs)
    }

    fun stop() {
        isListeningActive.set(false)
        isPaused.set(true)
        val gen = generation.incrementAndGet()
        cancelPendingRestart()
        runOnMainSyncOrPost {
            if (gen != generation.get()) return@runOnMainSyncOrPost
            try {
                speechRecognizer?.stopListening()
                speechRecognizer?.cancel()
                speechRecognizer?.destroy()
            } catch (_: Exception) {}
            speechRecognizer = null
            restoreBeepStreams()
        }
    }

    private fun cancelPendingRestart() {
        restartRunnable?.let { mainHandler.removeCallbacks(it) }
        restartRunnable = null
    }

    private fun scheduleRestart(delayMs: Long) {
        cancelPendingRestart()
        if (!isListeningActive.get() || isPaused.get()) return

        val runnable = Runnable {
            if (isListeningActive.get() && !isPaused.get()) {
                startListeningInternal()
            }
        }
        restartRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun initRecognizerAndListen() {
        try {
            speechRecognizer?.destroy()

            // Prefer standard SpeechRecognizer first (most accurate for English/Hindi/Bangla "TW").
            // Only switch to on-device if explicitly toggled after errors.
            val recognizer = if (useOnDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
            ) {
                Log.d(TAG, "Creating On-Device SpeechRecognizer")
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            } else {
                Log.d(TAG, "Creating Standard SpeechRecognizer")
                SpeechRecognizer.createSpeechRecognizer(context)
            }

            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    consecutiveErrors = 0
                    restoreBeepStreams()
                }

                override fun onBeginningOfSpeech() {
                    restoreBeepStreams()
                }

                override fun onRmsChanged(rmsdB: Float) {}

                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    restoreBeepStreams()
                }

                override fun onError(error: Int) {
                    restoreBeepStreams()
                    consecutiveErrors++
                    val recreate = error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                        error == SpeechRecognizer.ERROR_CLIENT ||
                        error == SpeechRecognizer.ERROR_AUDIO ||
                        consecutiveErrors >= 4

                    if (error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
                            useOnDevice = true
                        }
                    } else if (useOnDevice && (error == 10 || error == 11 || error == 12 || error == 13)) {
                        useOnDevice = false
                    }

                    val delay = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH -> 180L
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 220L
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 900L
                        SpeechRecognizer.ERROR_AUDIO -> 900L
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> 3000L
                        else -> 500L
                    }
                    Log.d(TAG, "Recognition error ($error, recreate=$recreate), restarting in ${delay}ms")
                    cancelPendingRestart()
                    if (!isListeningActive.get() || isPaused.get()) return
                    val r = Runnable {
                        if (isListeningActive.get() && !isPaused.get()) {
                            if (recreate) initRecognizerAndListen() else startListeningInternal()
                        }
                    }
                    restartRunnable = r
                    mainHandler.postDelayed(r, delay)
                }

                override fun onResults(results: Bundle?) {
                    restoreBeepStreams()
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    if (!checkAndTriggerMatches(matches)) {
                        scheduleRestart(250L)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    checkAndTriggerMatches(matches)
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            speechRecognizer = recognizer
            startListeningInternal()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize SpeechRecognizer", e)
            scheduleRestart(2000L)
        }
    }

    private fun startListeningInternal() {
        if (!isListeningActive.get() || isPaused.get()) return
        // NEVER hijack mic / audio focus while music or media playback is active on the phone!
        if (audioManager?.isMusicActive == true) {
            try {
                speechRecognizer?.cancel()
                speechRecognizer?.destroy()
            } catch (_: Exception) {}
            speechRecognizer = null
            restoreBeepStreams()
            scheduleRestart(3000L)
            return
        }
        val recognizer = speechRecognizer ?: run {
            initRecognizerAndListen()
            return
        }

        try {
            silenceBeepStreams()

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                // Do NOT force EXTRA_PREFER_OFFLINE — devices without offline packs silently fail.
            }

            recognizer.startListening(intent)
            Log.d(TAG, "WakeWord listening started...")
        } catch (e: Exception) {
            Log.e(TAG, "Error starting speech recognition", e)
            restoreBeepStreams()
            scheduleRestart(1000L)
        }
    }

    private fun checkAndTriggerMatches(matches: ArrayList<String>?): Boolean {
        if (matches.isNullOrEmpty()) return false
        if (isPaused.get()) return false

        for (phrase in matches) {
            val clean = phrase.trim()
            val m = WAKE_REGEX.find(clean)
            if (m != null) {
                Log.d(TAG, "⚡ WAKE WORD DETECTED: \"${m.value}\" inside \"$clean\"")
                pause()
                onWakeWordDetected(clean)
                return true
            }
        }
        return false
    }

    private fun silenceBeepStreams() {
        try {
            audioManager?.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_MUTE, 0)
        } catch (_: Exception) {}
    }

    private fun restoreBeepStreams() {
        try {
            audioManager?.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_UNMUTE, 0)
        } catch (_: Exception) {}
    }
}
