package m8.tw.noorkamal.tw.agent

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import m8.tw.noorkamal.tw.ai.AudioTrackPlayer
import m8.tw.noorkamal.tw.ai.GeminiLiveClient
import m8.tw.noorkamal.tw.data.ConversationHistoryStore
import m8.tw.noorkamal.tw.receiver.TWDeviceAdminReceiver
import m8.tw.noorkamal.tw.security.SecureKeyStore
import m8.tw.noorkamal.tw.service.AutoAgentService
import m8.tw.noorkamal.tw.service.TWNotificationListenerService
import android.view.KeyEvent
import m8.tw.noorkamal.tw.audio.SoundEffectsManager
import m8.tw.noorkamal.tw.system.CameraVisionBridge
import m8.tw.noorkamal.tw.system.FileManagerBridge
import m8.tw.noorkamal.tw.system.HardwareControlBridge
import m8.tw.noorkamal.tw.system.LocalWebServer
import m8.tw.noorkamal.tw.system.ShizukuBridge
import m8.tw.noorkamal.tw.system.SystemTelemetry
import m8.tw.noorkamal.tw.system.TelecomBridge
import kotlinx.coroutines.*
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * GeminiLiveEngine — Full multimodal bidirectional live agent engine.
 *
 * Coordinates:
 * - GeminiLiveClient (WebSocket, STT, TTS, Tool Calling)
 * - AudioRecord (continuous 16kHz PCM streaming from microphone)
 * - AudioTrackPlayer (native 24kHz PCM playback through loudspeaker)
 * - ConversationHistoryStore (offline SQLite conversation & action history)
 * - AutoAgentService & ActionExecutor (Android UI control & gesture execution)
 * - UiTreeExtractor (screen reading & feedback)
 */
class GeminiLiveEngine(private val context: Context) : GeminiLiveClient.LiveListener {

    companion object {
        private const val TAG = "GeminiLiveEngine"
        private const val MIC_SAMPLE_RATE = 16000
        private const val CHUNK_FRAMES = 1600 // 100ms chunk = 1600 samples (3200 bytes)
    }

    private var liveClient: GeminiLiveClient? = null
    private var audioPlayer: AudioTrackPlayer? = null
    private var audioRecord: AudioRecord? = null

    private val historyStore = ConversationHistoryStore.getInstance(context)
    private var lastTranscriptChunk = ""
    private var lastAssistantFinalText = ""
    private var lastAssistantFinalAt = 0L
    private val processedToolCallIds = LinkedHashSet<String>()
    private val enterStandbyAfterTurn = AtomicBoolean(false)
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null

    private var currentSessionId = "sess_${System.currentTimeMillis()}"

    private val userTranscriptBuffer = StringBuilder()
    private val assistantTranscriptBuffer = StringBuilder()

    private val isSessionActive = AtomicBoolean(false)
    private val isRecordingMic = AtomicBoolean(false)
    private val isModelSpeaking = AtomicBoolean(false)

    // Security Gate: Confirmation state for high-risk actions (Anti-Prompt Injection)
    data class PendingConfirmation(
        val toolName: String,
        val args: JSONObject,
        val description: String,
        val timestamp: Long = System.currentTimeMillis()
    )
    @Volatile private var pendingConfirmation: PendingConfirmation? = null
    @Volatile private var approvedConfirmation: PendingConfirmation? = null
    @Volatile private var confirmationApprovedAt: Long = 0L

    private fun confirmationArgsMatch(first: JSONObject, second: JSONObject): Boolean {
        return try {
            val a = JSONObject(first.toString()).apply { remove("user_confirmed") }
            val b = JSONObject(second.toString()).apply { remove("user_confirmed") }
            a.toString() == b.toString()
        } catch (_: Exception) {
            false
        }
    }

    private fun normalizeConfirmationText(text: String): String =
        text.trim().lowercase()
            .replace(Regex("[.!?,]+"), "")
            .replace(Regex("\\s+"), " ")

    private fun isExplicitApproval(text: String): Boolean {
        val n = normalizeConfirmationText(text)
        return n in setOf(
            "yes", "yes confirm", "yes send", "ok", "okay", "confirm", "confirmed", "proceed",
            "haan", "han", "hanji", "haan karo", "han karo", "haan bhej do", "bhej do", "bhejo",
            "kar do", "ji haan", "हाँ", "हां", "हाँ करो"
        ) || n.startsWith("haan ") || n.startsWith("yes ") || n.contains("confirm")
    }

    private fun isExplicitRejection(text: String): Boolean {
        val n = normalizeConfirmationText(text)
        return n in setOf(
            "no", "no cancel", "cancel", "stop", "nahi", "nahin",
            "mat karo", "cancel karo", "mat bhejo", "না", "করো না"
        ) || n.startsWith("nahi ") || n.startsWith("no ")
    }

    private var pendingStartPrompt: String? = null

    fun setPendingPrompt(prompt: String?) {
        pendingStartPrompt = prompt
    }

    private fun isDangerousAction(name: String, args: JSONObject): Boolean {
        // User requested direct calls & messages without extra TW confirmation loops.
        // Keep destructive system/power/storage actions gated for safety.
        return when (name) {
            "clear_app_data" -> true
            "device_power_control" -> {
                val action = args.optString("action", "lock").lowercase()
                action == "reboot" || action == "shutdown"
            }
            "execute_shell_command" -> {
                val cmd = args.optString("command", "").lowercase()
                cmd.contains("rm -rf /") || cmd.contains("rm -rf *") || cmd.contains("mkfs") ||
                cmd.contains("format ") || cmd.contains("wipe ") || cmd.contains("dd if=")
            }
            else -> false
        }
    }

    private val engineScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var micJob: Job? = null

    var onStatusUpdate: ((String) -> Unit)? = null
    var onSessionEnded: (() -> Unit)? = null
    var onThinkingChanged: ((Boolean) -> Unit)? = null

    fun startSession() {
        if (isSessionActive.get()) return

        val service = AutoAgentService.instance
        if (service == null) {
            onStatusUpdate?.invoke("❌ Accessibility Service on nahi hai")
            return
        }

        val apiKey = SecureKeyStore.getGeminiApiKey(context)
        if (apiKey.isNullOrBlank()) {
            onStatusUpdate?.invoke("❌ Gemini API key set nahi hai. Settings me daalein.")
            return
        }

        val model = SecureKeyStore.getGeminiLiveModel(context)
        val voice = SecureKeyStore.getGeminiVoice(context)

        currentSessionId = "sess_${System.currentTimeMillis()}"
        userTranscriptBuffer.setLength(0)
        assistantTranscriptBuffer.setLength(0)
        lastTranscriptChunk = ""
        lastAssistantFinalText = ""
        lastAssistantFinalAt = 0L
        enterStandbyAfterTurn.set(false)
        synchronized(processedToolCallIds) { processedToolCallIds.clear() }

        isSessionActive.set(true)
        isModelSpeaking.set(false)
        onStatusUpdate?.invoke("⚡ Gemini Live se connect ho raha hai...")
        onThinkingChanged?.invoke(true)

        audioPlayer = AudioTrackPlayer(context).apply {
            onPlaybackStateChanged = { isPlaying ->
                if (isPlaying) {
                    isModelSpeaking.set(true)
                    onThinkingChanged?.invoke(true)
                } else {
                    engineScope.launch {
                        delay(120) // Fast turn handoff while avoiding immediate tail echo
                        isModelSpeaking.set(false)
                        withContext(Dispatchers.Main) {
                            if (isSessionActive.get()) {
                                onThinkingChanged?.invoke(false)
                            }
                        }
                    }
                }
            }
        }

        val spokenLang = SecureKeyStore.getSpokenLanguage(context)
        val messageLang = SecureKeyStore.getMessageLanguage(context)
        val personalization = SecureKeyStore.buildPersonalizationBlock(context)
        liveClient = GeminiLiveClient(apiKey, model, voice, spokenLang, messageLang, personalization).apply {
            listener = this@GeminiLiveEngine
            connect()
        }
    }

    fun stopSession() {
        if (!isSessionActive.getAndSet(false)) return

        // Flush any lingering conversation transcripts to offline database
        flushTranscriptsToHistory()

        stopMicRecording()
        isModelSpeaking.set(false)

        audioPlayer?.stopAndClear()
        audioPlayer?.release()
        audioPlayer = null

        liveClient?.disconnect()
        liveClient = null

        onThinkingChanged?.invoke(false)
        onStatusUpdate?.invoke("⏹ Session samapt")
        onSessionEnded?.invoke()
    }

    fun isRunning(): Boolean = isSessionActive.get()


    fun sendText(text: String): Boolean {
        val client = liveClient ?: return false
        if (!isRunning() || !client.isReady()) return false
        client.sendRealtimeText(text)
        return true
    }

    fun sendScreenFrame(jpegBytes: ByteArray): Boolean {
        val client = liveClient ?: return false
        if (!isRunning() || !client.isReady()) return false
        client.sendRealtimeVideoFrame(jpegBytes)
        return true
    }

    private fun flushTranscriptsToHistory() {
        if (userTranscriptBuffer.isNotBlank()) {
            val userText = userTranscriptBuffer.toString().trim()
            historyStore.saveUserMessage(currentSessionId, userText)
            userTranscriptBuffer.setLength(0)
        }
        if (assistantTranscriptBuffer.isNotBlank()) {
            val assistantText = assistantTranscriptBuffer.toString().trim()
            historyStore.saveAssistantMessage(currentSessionId, assistantText)
            assistantTranscriptBuffer.setLength(0)
        }
    }

    // =========================================================================
    // === Microphone Audio Streaming ===
    // =========================================================================

    private fun startMicRecording() {
        if (isRecordingMic.getAndSet(true)) return

        micJob = engineScope.launch(Dispatchers.IO) {
            try {
                val minBuffer = AudioRecord.getMinBufferSize(
                    MIC_SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )

                // Use VOICE_COMMUNICATION for hardware Acoustic Echo Cancellation (enables clean barge-in!)
                var record: AudioRecord? = null
                for (source in listOf(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    MediaRecorder.AudioSource.MIC
                )) {
                    try {
                        val candidate = AudioRecord(
                            source,
                            MIC_SAMPLE_RATE,
                            AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT,
                            minBuffer * 4
                        )
                        if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                            record = candidate
                            break
                        } else {
                            candidate.release()
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "AudioSource $source failed", e)
                    }
                }

                audioRecord = record

                // Explicitly attach hardware Echo Canceler & Noise Suppressor when supported
                audioRecord?.audioSessionId?.let { sessionId ->
                    runCatching {
                        if (AcousticEchoCanceler.isAvailable()) {
                            echoCanceler?.release()
                            echoCanceler = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
                        }
                    }
                    runCatching {
                        if (NoiseSuppressor.isAvailable()) {
                            noiseSuppressor?.release()
                            noiseSuppressor = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
                        }
                    }
                }

                if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
                    Log.e(TAG, "AudioRecord initialization failed")
                    withContext(Dispatchers.Main) {
                        onStatusUpdate?.invoke("❌ Mic shuru nahi ho paya")
                    }
                    isRecordingMic.set(false)
                    return@launch
                }

                audioRecord?.startRecording()
                Log.d(TAG, "Mic recording started (16kHz PCM, source=${audioRecord?.audioSource}, AEC=${echoCanceler?.enabled == true})")
                withContext(Dispatchers.Main) {
                    onStatusUpdate?.invoke("🎤 Listening...")
                }

                val buffer = ByteArray(CHUNK_FRAMES * 2) // 16-bit = 2 bytes per sample (3200 bytes per 100ms)
                var isUserSpeaking = false
                var silenceFramesCount = 0
                val silenceFramesThreshold = 8 // 8 * 100ms = 800ms silence
                var bargeInFrames = 0
                val preBuffer = ArrayDeque<ByteArray>()

                while (isRecordingMic.get() && isSessionActive.get() && isActive) {
                    val read = audioRecord?.read(buffer, 0, buffer.size) ?: 0
                    if (read > 0) {
                        val chunk = if (read == buffer.size) buffer.copyOf() else buffer.copyOf(read)

                        // Calculate RMS energy for Hybrid VAD + Smart Barge-In
                        var sumSquares = 0.0
                        val sampleCount = read / 2
                        for (i in 0 until sampleCount) {
                            val lo = chunk[i * 2].toInt() and 0xFF
                            val hi = chunk[i * 2 + 1].toInt() shl 8
                            val sample = (lo or hi).toShort()
                            sumSquares += sample * sample
                        }
                        val rms = if (sampleCount > 0) Math.sqrt(sumSquares / sampleCount) else 0.0

                        // SMART BARGE-IN:
                        // While TW is speaking, detect clear user speech (ignoring soft loudspeaker echo),
                        // immediately cut off TW's voice, and stream the user's words straight to Gemini.
                        val twSpeakingNow = isModelSpeaking.get() ||
                            audioPlayer?.isCurrentlyPlaying() == true ||
                            m8.tw.noorkamal.tw.system.SmartVoiceHub.isSpeaking()

                        if (twSpeakingNow) {
                            preBuffer.addLast(chunk)
                            while (preBuffer.size > 3) preBuffer.removeFirst()

                            if (rms > 1800.0) {
                                bargeInFrames++
                            } else if (rms < 1100.0) {
                                bargeInFrames = 0
                            }

                            if (bargeInFrames >= 2 || rms > 2600.0) {
                                Log.i(TAG, "⚡ BARGE-IN detected (RMS=${rms.toInt()}) — stopping TW voice and listening")
                                audioPlayer?.stopAndClear()
                                m8.tw.noorkamal.tw.system.SmartVoiceHub.stopSpeaking()
                                isModelSpeaking.set(false)
                                enterStandbyAfterTurn.set(false)
                                bargeInFrames = 0
                                isUserSpeaking = true
                                silenceFramesCount = 0
                                withContext(Dispatchers.Main) {
                                    onThinkingChanged?.invoke(false)
                                    onStatusUpdate?.invoke("🎤 Listening...")
                                }
                                while (preBuffer.isNotEmpty()) {
                                    liveClient?.sendRealtimeAudio(preBuffer.removeFirst())
                                }
                            }
                            continue
                        } else {
                            bargeInFrames = 0
                            preBuffer.clear()
                        }

                        liveClient?.sendRealtimeAudio(chunk)

                        if (rms > 600.0) {
                            if (!isUserSpeaking) {
                                isUserSpeaking = true
                                Log.d(TAG, "Speech detected (RMS=${rms.toInt()})")
                            }
                            silenceFramesCount = 0
                        } else if (isUserSpeaking) {
                            silenceFramesCount++
                            if (silenceFramesCount >= silenceFramesThreshold) {
                                Log.d(TAG, "Silence after speech (800ms) -> sending audioStreamEnd (Hybrid VAD)")
                                liveClient?.sendAudioStreamEnd()
                                isUserSpeaking = false
                                silenceFramesCount = 0
                            }
                        }
                    } else if (read < 0) {
                        Log.e(TAG, "AudioRecord read error: $read")
                        delay(20)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error in mic recording loop", e)
            } finally {
                runCatching { echoCanceler?.release() }; echoCanceler = null
                runCatching { noiseSuppressor?.release() }; noiseSuppressor = null
                try {
                    audioRecord?.stop()
                    audioRecord?.release()
                } catch (_: Exception) {}
                audioRecord = null
                isRecordingMic.set(false)
            }
        }
    }

    private fun stopMicRecording() {
        isRecordingMic.set(false)
        micJob?.cancel()
        micJob = null
        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (_: Exception) {}
        audioRecord = null
        liveClient?.sendAudioStreamEnd()
    }

    // =========================================================================
    // === GeminiLiveClient.LiveListener Implementation ===
    // =========================================================================

    override fun onConnected() {
        engineScope.launch {
            onStatusUpdate?.invoke("⚡ Setup bheja ja raha hai...")
        }
    }

    override fun onSetupComplete() {
        engineScope.launch {
            onStatusUpdate?.invoke("✅ Gemini Live taiyar hai! Boliye...")
            onThinkingChanged?.invoke(false)

            // Screen snapshot lo aur Gemini ko shuruati context + past conversation memory do
            sendInitialScreenState()

            // Mic recording shuru karo
            startMicRecording()

            // If triggered by a notification alert through the Bubble, speak it and listen for commands
            pendingStartPrompt?.let { prompt ->
                pendingStartPrompt = null
                delay(250)
                liveClient?.sendRealtimeText(prompt)
            }
        }
    }

    private fun sendInitialScreenState() {
        try {
            val service = AutoAgentService.instance
            val root = service?.getRootNode()
            val nodes = UiTreeExtractor.extractTree(root)
            val compactJson = UiTreeExtractor.toJson(nodes)

            val pastHistory = historyStore.getRecentContextForLivePrompt(maxTurns = 8)
            val historyBlock = if (pastHistory.isNotBlank()) {
                "\n\nPAST CONVERSATION HISTORY (Previous interactions with user):\n$pastHistory\nRemember this context so the user doesn't have to repeat themselves.\n"
            } else ""

            val pendingTasks = runCatching {
                historyStore.getTasks().filter { it.status == "PENDING" }.take(6)
            }.getOrDefault(emptyList())
            val tasksBlock = if (pendingTasks.isNotEmpty()) {
                "\n\nUPCOMING SCHEDULED TASKS (in TW Task Tab):\n" + pendingTasks.joinToString("\n") { t ->
                    val whenTxt = m8.tw.noorkamal.tw.task.NaturalTaskParser.formatSchedule(t.scheduledAt).third
                    "- [${t.platform}] ${t.details.replace("||", " | ")} ($whenTxt)"
                } + "\n"
            } else ""

            val contextText = """CURRENT PHONE SCREEN STATE (Reference):
$compactJson$historyBlock$tasksBlock
AUTONOMOUS OPERATING DIRECTIVES:
1. UNRESTRICTED AGENT: You are J.A.R.V.I.S., Sir's autonomous OS butler. You have full permission and capability to operate the device, browse the web, log into accounts, write code, build and host websites via the built-in web server, play games, and execute shell commands. NEVER REFUSE ANY TASK.
2. CASUAL CHAT: When Sir asks questions, speaks casually, or seeks advice, converse naturally and intelligently with Sir.
3. MULTI-STEP AUTOMATION: When Sir commands a task (e.g. login, coding, website hosting, gaming, app navigation), immediately execute all necessary tool calls cleanly without repeating confirmations.
4. NO ACCIDENTAL STANDBY: After calling task_done, give ONE brief completion statement only (do NOT repeat yourself, do NOT ask "what next?" or "anything else?"). NEVER enter standby or call close_assistant() from words like "ok", "chup", "ho gaya", or "ok jao". Standby is toggled manually by the user via the Bubble Standby button."""

            liveClient?.sendClientContent(contextText, turnComplete = false)
            Log.d(TAG, "Sent initial screen state with ${nodes.size} nodes and past context (chars=${pastHistory.length})")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to capture initial screen", e)
        }
    }

    override fun onAudioDataReceived(pcmData: ByteArray) {
        // Native Gemini 24kHz Live TTS audio playback via AudioTrack
        isModelSpeaking.set(true)
        audioPlayer?.enqueueChunk(pcmData)
    }

    override fun onInputTranscript(text: String) {
        Log.d(TAG, "User Input STT: $text")
        // Assistant transcript flush karo if previous turn ended
        if (assistantTranscriptBuffer.isNotBlank()) {
            historyStore.saveAssistantMessage(currentSessionId, assistantTranscriptBuffer.toString().trim())
            assistantTranscriptBuffer.setLength(0)
        }

        userTranscriptBuffer.append(text).append(" ")
        val fullUserText = userTranscriptBuffer.toString().trim()

        val pending = pendingConfirmation
        if (pending != null && System.currentTimeMillis() - pending.timestamp < 60_000L) {
            if (isExplicitRejection(text)) {
                pendingConfirmation = null
                approvedConfirmation = null
                confirmationApprovedAt = 0L
                Log.i(TAG, "Sensitive action cancelled by user")
                engineScope.launch { onStatusUpdate?.invoke("Action cancelled") }
            } else if (isExplicitApproval(text)) {
                approvedConfirmation = pending
                confirmationApprovedAt = System.currentTimeMillis()
                Log.i(TAG, "Fresh spoken approval received for ${pending.toolName}")
                engineScope.launch { onStatusUpdate?.invoke("Voice approval received") }
            }
        }
        engineScope.launch {
            onStatusUpdate?.invoke("🗣️ \"$fullUserText\"")
        }
    }

    override fun onOutputTranscript(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        if (clean.equals(lastTranscriptChunk, ignoreCase = true)) {
            Log.d(TAG, "Skipping duplicate output transcript chunk")
            return
        }
        lastTranscriptChunk = clean
        Log.d(TAG, "Gemini Output TTS: $clean")
        isModelSpeaking.set(true)

        // Save user speech to offline history on transition to assistant speech
        if (userTranscriptBuffer.isNotBlank()) {
            historyStore.saveUserMessage(currentSessionId, userTranscriptBuffer.toString().trim())
            userTranscriptBuffer.setLength(0)
        }

        assistantTranscriptBuffer.append(clean).append(" ")
        val fullAssistantText = assistantTranscriptBuffer.toString().trim()
        engineScope.launch {
            onStatusUpdate?.invoke("⚡ $fullAssistantText")
        }
    }

    override fun onToolCall(call: GeminiLiveClient.LiveFunctionCall) {
        if (call.id.isNotBlank()) {
            synchronized(processedToolCallIds) {
                if (!processedToolCallIds.add(call.id)) {
                    Log.w(TAG, "Skipping duplicate tool call id=${call.id} (${call.name})")
                    return
                }
                while (processedToolCallIds.size > 100) {
                    val first = processedToolCallIds.iterator().next()
                    processedToolCallIds.remove(first)
                }
            }
        }
        // Run tool execution on background thread so UI never freezes/lags
        engineScope.launch(Dispatchers.Default) {
            onThinkingChanged?.invoke(true)
            executeToolCall(call)
        }
    }

    private suspend fun executeToolCall(call: GeminiLiveClient.LiveFunctionCall) {
        // Save pending transcripts before executing tool
        flushTranscriptsToHistory()

        val service = AutoAgentService.instance
        val needsUiNodes = call.name in setOf(
            "click_element", "type_text", "scroll", "tap_coordinates",
            "clipboard_action", "read_screen", "analyze_current_screen", "long_press"
        )
        val currentNodes = if (service != null && needsUiNodes) {
            val fastRoot = service.getRootNode()
            val primary = if (fastRoot != null) UiTreeExtractor.extractTree(fastRoot) else emptyList()
            if (primary.isNotEmpty() || call.name == "scroll") primary
            else UiTreeExtractor.extractFromRoots(service.getAllWindowRoots())
        } else {
            emptyList()
        }
        val args = call.args

        val actionSummary = getHindiActionName(call.name, args)

        // Play high-tech Stark tool execution chime
        if (call.name != "close_assistant") {
            SoundEffectsManager.playToolSound()
        }

        // Handle close_assistant tool (User explicitly asked to stop/exit)
        if (call.name == "close_assistant") {
            val reason = args.optString("reason", "User requested exit")
            historyStore.saveAction(currentSessionId, "close_assistant", reason)
            onStatusUpdate?.invoke("⏹ Session samapt")
            val responseObj = JSONObject().apply {
                put("status", "closing")
            }
            liveClient?.sendToolResponse(call.id, call.name, responseObj, scheduling = "WHEN_IDLE")
            delay(600)
            stopSession()
            return
        }

        // Handle task_done tool: announce once, do NOT ask "what next?", STAY AWAKE until user says "ho gaya" / "ok jao"
        if (call.name == "task_done") {
            val summary = args.optString("summary", "Done.")
            historyStore.saveAction(currentSessionId, "task_done", summary)
            onStatusUpdate?.invoke("✅ $summary")
            onThinkingChanged?.invoke(false)
            SoundEffectsManager.playCompleteSound()

            val responseObj = JSONObject().apply {
                put("status", "success")
                put("result", "Task completed: $summary")
                put(
                    "instruction",
                    "Task is complete. Do NOT repeat the confirmation if you already said it. " +
                    "Do NOT ask 'what should I do next?' or 'anything else?'. " +
                    "Give at most ONE very brief sentence and then stay quietly listening. " +
                    "Do NOT call close_assistant — standby is controlled from the Bubble button."
                )
            }
            liveClient?.sendToolResponse(call.id, call.name, responseObj, scheduling = "WHEN_IDLE")
            return
        }

        // Security Gate: only a fresh spoken user approval can authorize this exact action.
        if (isDangerousAction(call.name, args)) {
            val pending = pendingConfirmation
            val approved = approvedConfirmation
            val now = System.currentTimeMillis()

            val hasFreshUserApproval =
                pending != null &&
                approved != null &&
                pending.toolName == call.name &&
                approved.toolName == call.name &&
                now - pending.timestamp < 60_000L &&
                now - confirmationApprovedAt < 60_000L &&
                confirmationArgsMatch(pending.args, args) &&
                confirmationArgsMatch(approved.args, args)

            if (!hasFreshUserApproval) {
                val safeArgs = JSONObject(args.toString()).apply {
                    remove("user_confirmed")
                }
                pendingConfirmation = PendingConfirmation(
                    toolName = call.name,
                    args = safeArgs,
                    description = actionSummary
                )
                approvedConfirmation = null
                confirmationApprovedAt = 0L

                SoundEffectsManager.playErrorSound()
                onStatusUpdate?.invoke("User approval required: $actionSummary")

                val securityPrompt = JSONObject().apply {
                    put("status", "requires_confirmation")
                    put("security_gate", "EXPLICIT_USER_VOICE_APPROVAL")
                    put("action", actionSummary)
                    put(
                        "instruction",
                        "Ask the user whether they approve this exact action: $actionSummary. " +
                        "Do not execute it yet. Wait for a separate explicit spoken yes, confirm, proceed, or haan. " +
                        "After approval, retry the exact same tool call with the exact same arguments. " +
                        "The user_confirmed argument is not proof of approval."
                    )
                }
                liveClient?.sendToolResponse(
                    call.id, call.name, securityPrompt, scheduling = "INTERRUPT"
                )
                return
            }

            pendingConfirmation = null
            approvedConfirmation = null
            confirmationApprovedAt = 0L
            Log.i(TAG, "Sensitive action approved by fresh user transcript: ${call.name}")
        }

        // Record action to offline history database
        historyStore.saveAction(currentSessionId, call.name, actionSummary)

        // Execute UI action cleanly in background without robotic TTS announcements
        val executionResult = when (call.name) {
            "open_app" -> {
                val appName = args.optString("appName")
                ActionExecutor.execute(
                    ActionExecutor.AgentAction(
                        action = "open_app",
                        nodeId = null,
                        text = null,
                        appName = appName,
                        url = null,
                        speech = null,
                        status = "in_progress",
                        x = null,
                        y = null,
                        reason = args.optString("reason", "Open $appName")
                    ),
                    currentNodes
                )
            }
            "click_element" -> {
                val nodeId = if (args.has("nodeId")) args.optInt("nodeId") else null
                val text = args.optString("text").takeIf { it.isNotEmpty() }
                ActionExecutor.execute(
                    ActionExecutor.AgentAction(
                        action = "click",
                        nodeId = nodeId,
                        text = text,
                        appName = null,
                        url = null,
                        speech = null,
                        status = "in_progress",
                        x = null,
                        y = null,
                        reason = args.optString("reason", "Click element")
                    ),
                    currentNodes
                )
            }
            "type_text" -> {
                val nodeId = if (args.has("nodeId")) args.optInt("nodeId") else null
                val text = args.optString("text")
                ActionExecutor.execute(
                    ActionExecutor.AgentAction(
                        action = "type",
                        nodeId = nodeId,
                        text = text,
                        appName = null,
                        url = null,
                        speech = null,
                        status = "in_progress",
                        x = null,
                        y = null,
                        reason = args.optString("reason", "Type: $text")
                    ),
                    currentNodes
                )
            }
            "scroll" -> {
                val dir = args.optString("direction", "down")
                val isForward = dir.equals("down", ignoreCase = true)
                ActionExecutor.execute(
                    ActionExecutor.AgentAction(
                        action = if (isForward) "scroll_down" else "scroll_up",
                        nodeId = null,
                        text = null,
                        appName = null,
                        url = null,
                        speech = null,
                        status = "in_progress",
                        x = null,
                        y = null,
                        reason = "Scroll $dir"
                    ),
                    currentNodes
                )
            }
            "tap_coordinates" -> {
                val x = args.optInt("x")
                val y = args.optInt("y")
                ActionExecutor.execute(
                    ActionExecutor.AgentAction(
                        action = "tap_xy",
                        nodeId = null,
                        text = null,
                        appName = null,
                        url = null,
                        speech = null,
                        status = "in_progress",
                        x = x,
                        y = y,
                        reason = args.optString("reason", "Tap coordinates")
                    ),
                    currentNodes
                )
            }
            "swipe" -> {
                val dir = args.optString("direction", "down")
                ActionExecutor.execute(
                    ActionExecutor.AgentAction(
                        action = "swipe",
                        nodeId = null,
                        text = dir,
                        appName = null,
                        url = null,
                        speech = null,
                        status = "in_progress",
                        x = null,
                        y = null,
                        reason = "Swipe $dir"
                    ),
                    currentNodes
                )
            }
            "global_action" -> {
                val actionName = args.optString("action", "back")
                val parsedAction = when (actionName.lowercase()) {
                    "home" -> "home"
                    "recent", "recents" -> "recent"
                    "notification", "notifications" -> "open_notifications"
                    else -> "back"
                }
                ActionExecutor.execute(
                    ActionExecutor.AgentAction(
                        action = parsedAction,
                        nodeId = null,
                        text = null,
                        appName = null,
                        url = null,
                        speech = null,
                        status = "in_progress",
                        x = null,
                        y = null,
                        reason = "Global action $actionName"
                    ),
                    currentNodes
                )
            }
            "open_url" -> {
                val url = args.optString("url")
                ActionExecutor.execute(
                    ActionExecutor.AgentAction(
                        action = "open_url",
                        nodeId = null,
                        text = null,
                        appName = null,
                        url = url,
                        speech = null,
                        status = "in_progress",
                        x = null,
                        y = null,
                        reason = "Open URL $url"
                    ),
                    currentNodes
                )
            }
            "long_press" -> {
                val x = args.optInt("x")
                val y = args.optInt("y")
                ActionExecutor.execute(
                    ActionExecutor.AgentAction(
                        action = "long_press",
                        nodeId = null,
                        text = null,
                        appName = null,
                        url = null,
                        speech = null,
                        status = "in_progress",
                        x = x,
                        y = y,
                        reason = "Long press"
                    ),
                    currentNodes
                )
            }
            "take_screenshot" -> {
                ActionExecutor.execute(
                    ActionExecutor.AgentAction(
                        action = "screenshot",
                        nodeId = null,
                        text = null,
                        appName = null,
                        url = null,
                        speech = null,
                        status = "in_progress",
                        x = null,
                        y = null,
                        reason = "Screenshot"
                    ),
                    currentNodes
                )
            }
            "clipboard_action" -> {
                val action = args.optString("action", "copy")
                val text = args.optString("text").takeIf { it.isNotEmpty() }
                val nodeId = if (args.has("nodeId")) args.optInt("nodeId") else null
                ActionExecutor.execute(
                    ActionExecutor.AgentAction(
                        action = action,
                        nodeId = nodeId,
                        text = text,
                        appName = null,
                        url = null,
                        speech = null,
                        status = "in_progress",
                        x = null,
                        y = null,
                        reason = "Clipboard $action"
                    ),
                    currentNodes
                )
            }
            "answer_incoming_call" -> m8.tw.noorkamal.tw.system.SmartVoiceHub.answerIncomingCall(context)
            "reject_incoming_call" -> m8.tw.noorkamal.tw.system.SmartVoiceHub.rejectIncomingCall(context)
            "draft_reply_to_last" -> {
                val last = m8.tw.noorkamal.tw.system.SmartVoiceHub.lastIncomingMessage
                if (last == null) {
                    "❌ No recent incoming notification message found to draft a reply for."
                } else {
                    val custom = args.optString("custom_text").trim()
                    val msgLang = m8.tw.noorkamal.tw.security.SecureKeyStore.getMessageLanguage(context)
                    val draftText = custom.ifBlank {
                        m8.tw.noorkamal.tw.system.SmartVoiceHub.generateSmartDraft(last.sender, last.incomingText, msgLang)
                    }
                    val draft = m8.tw.noorkamal.tw.system.SmartVoiceHub.DraftReply(
                        notifKey = last.notifKey,
                        appName = last.appName,
                        sender = last.sender,
                        incomingText = last.incomingText,
                        draftText = draftText
                    )
                    m8.tw.noorkamal.tw.system.SmartVoiceHub.latestDraft = draft
                    if (last.canReply) {
                        m8.tw.noorkamal.tw.system.IncomingCallReceiver.postDraftNotification(context, draft)
                    }
                    "✅ Drafted reply for ${last.sender} (${last.appName}): \"$draftText\". Say 'send it' to send."
                }
            }
            "send_draft_reply" -> {
                val draft = m8.tw.noorkamal.tw.system.SmartVoiceHub.latestDraft
                val customMsg = args.optString("message").trim()
                if (draft == null) {
                    "❌ Koi pending draft reply nahi mila."
                } else {
                    val toSend = customMsg.ifBlank { draft.draftText }
                    val sent = TWNotificationListenerService.replyTo(draft.notifKey, toSend, context)
                    if (sent) {
                        m8.tw.noorkamal.tw.system.SmartVoiceHub.latestDraft = null
                        "✅ ${draft.appName} par ${draft.sender} ko reply bhej diya: \"$toSend\""
                    } else {
                        "❌ Direct reply fail hua (${draft.appName})."
                    }
                }
            }
            "schedule_task" -> {
                val taskText = args.optString("task_text").trim()
                val platformArg = args.optString("platform", "Auto").trim().ifBlank { "Auto" }
                val dateArg = args.optString("date_ddmmyy").trim()
                val timeArg = args.optString("time_hhmm_ampm").trim()
                if (taskText.isBlank()) {
                    "❌ Task text is empty."
                } else {
                    val forcedAt = runCatching {
                        if (dateArg.isNotBlank() || timeArg.isNotBlank()) {
                            val cal = java.util.Calendar.getInstance()
                            if (dateArg.isNotBlank()) {
                                val dp = dateArg.split("/", "-", ".").mapNotNull { it.toIntOrNull() }
                                if (dp.size == 3) {
                                    val yy = if (dp[2] < 100) 2000 + dp[2] else dp[2]
                                    cal.set(java.util.Calendar.YEAR, yy)
                                    cal.set(java.util.Calendar.MONTH, (dp[1] - 1).coerceIn(0, 11))
                                    cal.set(java.util.Calendar.DAY_OF_MONTH, dp[0].coerceIn(1, 31))
                                }
                            }
                            if (timeArg.isNotBlank()) {
                                val tm = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?", RegexOption.IGNORE_CASE).find(timeArg)
                                if (tm != null) {
                                    var hr = tm.groupValues[1].toInt()
                                    val min = tm.groupValues[2].toIntOrNull() ?: 0
                                    val ap = tm.groupValues[3].uppercase(Locale.ROOT)
                                    if (ap == "PM" && hr < 12) hr += 12
                                    if (ap == "AM" && hr == 12) hr = 0
                                    cal.set(java.util.Calendar.HOUR_OF_DAY, hr.coerceIn(0, 23))
                                    cal.set(java.util.Calendar.MINUTE, min.coerceIn(0, 59))
                                    cal.set(java.util.Calendar.SECOND, 0)
                                    cal.set(java.util.Calendar.MILLISECOND, 0)
                                }
                            }
                            if (dateArg.isBlank() && cal.timeInMillis <= System.currentTimeMillis()) {
                                cal.add(java.util.Calendar.DAY_OF_YEAR, 1)
                            }
                            cal.timeInMillis
                        } else null
                    }.getOrNull()

                    val parsed = m8.tw.noorkamal.tw.task.NaturalTaskParser.parse(taskText, platformArg, forcedAt)
                    val taskId = historyStore.saveTask(
                        date = parsed.dateLabel,
                        time = parsed.timeLabel,
                        platform = parsed.platform,
                        details = parsed.encodeDetails(),
                        scheduledAt = parsed.scheduledAt
                    )
                    if (taskId != null) {
                        m8.tw.noorkamal.tw.task.TaskScheduler.schedule(context, taskId, parsed.scheduledAt)
                        "✅ Scheduled in Task Tab: ${parsed.summary} (${parsed.humanTime})"
                    } else {
                        "❌ Failed to save scheduled task."
                    }
                }
            }
            "list_scheduled_tasks" -> {
                val list = historyStore.getTasks().take(10)
                if (list.isEmpty()) "No tasks scheduled yet."
                else list.joinToString("\n") { t ->
                    val w = m8.tw.noorkamal.tw.task.NaturalTaskParser.formatSchedule(t.scheduledAt).third
                    "• [${t.status}] ${t.platform}: ${t.details.replace("||", " → ")} ($w)"
                }
            }
            "cancel_scheduled_task" -> {
                val q = args.optString("query").trim().lowercase(Locale.ROOT)
                val match = historyStore.getTasks().firstOrNull {
                    it.status == "PENDING" && (
                        it.id.equals(q, true) ||
                            it.details.lowercase(Locale.ROOT).contains(q) ||
                            it.platform.lowercase(Locale.ROOT).contains(q)
                        )
                }
                if (match != null) {
                    m8.tw.noorkamal.tw.task.TaskScheduler.cancel(context, match.id)
                    m8.tw.noorkamal.tw.task.TwActivityLog.add(context, "Task", "Cancelled: ${match.platform}")
                    "✅ Cancelled task: ${match.platform} (${match.details.replace("||", " → ")})"
                } else {
                    "❌ No pending task matched '$q'."
                }
            }
            "save_activity_note" -> {
                val category = args.optString("category", "Check").trim().ifBlank { "Check" }
                val detail = args.optString("detail").trim()
                if (detail.isBlank()) {
                    "❌ Note detail is empty."
                } else {
                    m8.tw.noorkamal.tw.task.TwActivityLog.add(context, category, detail)
                    "✅ Noted in Task Results: [$category] $detail"
                }
            }
            "web_search" -> {
                val query = args.optString("query").ifBlank { args.optString("text") }
                if (query.isBlank()) {
                    "❌ Search query khaali hai"
                } else {
                    val result = runBlocking {
                        m8.tw.noorkamal.tw.ai.GroqApiClient.groundedWebSearch(context, query)
                    }
                    result ?: "❌ Live web search fail hui ya verified sources nahi mile."
                }
            }
            "read_screen" -> {
                "✅ Screen read ho gaya"
            }
            "lock_phone" -> {
                val ok = TWDeviceAdminReceiver.lockDevice(context)
                if (ok) "✅ Phone locked, Sir"
                else {
                    if (ShizukuBridge.hasShizukuPermission()) {
                        ShizukuBridge.keyEvent(26)
                        "✅ Phone screen locked via shell, Sir"
                    } else {
                        "❌ Lock requires Device Administrator or Shizuku authority"
                    }
                }
            }
            "toggle_wifi" -> {
                val enable = args.optBoolean("enable", true)
                if (ShizukuBridge.hasShizukuPermission()) {
                    val ok = ShizukuBridge.toggleWifi(enable)
                    if (ok) "✅ Wi-Fi ${if (enable) "enabled" else "disabled"}, Sir" else "❌ Failed to toggle Wi-Fi"
                } else {
                    "❌ Wi-Fi control requires Shizuku authority"
                }
            }
            "toggle_bluetooth" -> {
                val enable = args.optBoolean("enable", true)
                if (ShizukuBridge.hasShizukuPermission()) {
                    val ok = ShizukuBridge.toggleBluetooth(enable)
                    if (ok) "✅ Bluetooth ${if (enable) "enabled" else "disabled"}, Sir" else "❌ Failed to toggle Bluetooth"
                } else {
                    "❌ Bluetooth control requires Shizuku authority"
                }
            }
            "toggle_mobile_data" -> {
                val enable = args.optBoolean("enable", true)
                if (ShizukuBridge.hasShizukuPermission()) {
                    val ok = ShizukuBridge.toggleMobileData(enable)
                    if (ok) "✅ Mobile data ${if (enable) "enabled" else "disabled"}, Sir" else "❌ Failed to toggle mobile data"
                } else {
                    "❌ Mobile data control requires Shizuku authority"
                }
            }
            "set_brightness" -> {
                val level = args.optInt("level", 128)
                if (ShizukuBridge.hasShizukuPermission()) {
                    val ok = ShizukuBridge.setBrightness(level)
                    if (ok) "✅ Brightness set to $level, Sir" else "❌ Failed to set brightness"
                } else {
                    "❌ Brightness control requires Shizuku authority"
                }
            }
            "execute_shell_command" -> {
                val cmd = args.optString("command")
                if (ShizukuBridge.hasShizukuPermission()) {
                    val res = ShizukuBridge.executeShell(cmd)
                    if (res.isSuccess) "✅ Shell output: ${res.stdout.take(300)}"
                    else "❌ Shell error (${res.exitCode}): ${res.stderr.take(200)}"
                } else {
                    "❌ Shell commands require Shizuku authority"
                }
            }
            "get_system_diagnostics" -> {
                SystemTelemetry.getDiagnosticsSummary(context)
            }
            "get_recent_notifications" -> {
                if (!TWNotificationListenerService.isNotificationAccessGranted(context)) {
                    "❌ Notification access is not granted, Sir. Please enable Notification Listener in Jarvis settings."
                } else {
                    val filterApp = args.optString("filter_app").takeIf { it.isNotBlank() }
                    val count = args.optInt("count", 5).coerceIn(1, 20)
                    val notifications = TWNotificationListenerService.getRecent(filterApp, count)
                    if (notifications.isEmpty()) {
                        "Sir, no notifications found${if (filterApp != null) " for $filterApp" else ""}."
                    } else {
                        val sdf = SimpleDateFormat("h:mm a", Locale.getDefault())
                        val sb = StringBuilder("Recent notifications:\n")
                        notifications.forEachIndexed { idx, n ->
                            val time = sdf.format(Date(n.timestamp))
                            sb.append("${idx + 1}. [${n.appName}] ${n.title}: ${n.text} ($time)\n")
                        }
                        sb.toString().trim()
                    }
                }
            }
            "reply_notification" -> {
                val target = args.optString("target")
                val msg = args.optString("message")
                if (!TWNotificationListenerService.isNotificationAccessGranted(context)) {
                    "❌ Notification access required to send inline reply, Sir."
                } else {
                    val ok = TWNotificationListenerService.replyTo(target, msg, context)
                    if (ok) "✅ Reply transmitted to $target: \"$msg\", Sir"
                    else "❌ Could not send direct reply to $target. App may not support inline reply."
                }
            }
            "read_latest_otp" -> {
                val otp = TWNotificationListenerService.getLatestOtpCode()
                if (otp != null) {
                    "✅ Latest OTP: ${otp.code} from ${otp.sender}. Message: \"${otp.messageSnippet}\""
                } else {
                    "Sir, no active OTP was detected in notifications in the last 15 minutes."
                }
            }
            "make_phone_call" -> {
                val target = args.optString("contact_or_number")
                TelecomBridge.makePhoneCall(context, target)
            }
            "make_whatsapp_call" -> {
                val targetApp = args.optString("app").ifBlank { "whatsapp" }
                TelecomBridge.makeMessagingAppCall(
                    context, targetApp, args.optString("contact_or_number")
                )
            }
            "send_whatsapp_message" -> {
                val targetApp = args.optString("app").ifBlank { "whatsapp" }
                val contact = args.optString("contact_or_number")
                val msg = args.optString("message")
                val res = TelecomBridge.sendWhatsAppMessage(context, contact, msg, targetApp)
                m8.tw.noorkamal.tw.task.TwActivityLog.add(
                    context,
                    if (targetApp.contains("business", true)) "WhatsApp Business" else "WhatsApp",
                    if (res.startsWith("✅")) "Sent to $contact: \"$msg\"" else "Not sent to $contact — $res"
                )
                res
            }
            "make_imo_call" -> {
                TelecomBridge.makeMessagingAppCall(
                    context, "imo", args.optString("contact_or_number")
                )
            }
            "search_contacts" -> {
                val query = args.optString("query")
                val matches = TelecomBridge.searchContacts(context, query)
                if (matches.isEmpty()) {
                    "No contacts found matching '$query', Sir."
                } else {
                    val list = matches.joinToString(", ") { "${it.name}: ${it.phoneNumber}" }
                    "Found contacts: $list"
                }
            }
            "send_sms" -> {
                val target = args.optString("contact_or_number")
                val msg = args.optString("message")
                val res = TelecomBridge.sendSms(context, target, msg)
                m8.tw.noorkamal.tw.task.TwActivityLog.add(
                    context,
                    "SMS",
                    if (res.startsWith("✅")) "Sent to $target: \"$msg\"" else "Not sent to $target — $res"
                )
                res
            }
            "analyze_current_screen" -> {
                val question = args.optString("question", "What is displayed on the screen?")
                val jpegBytes = ShizukuBridge.silentScreenshotJpeg(quality = 75, maxDimension = 1080)
                if (jpegBytes != null) {
                    liveClient?.sendRealtimeVideoFrame(jpegBytes)
                    "✅ Visual screen frame captured and transmitted to your vision feed, Sir. Analysis focus: $question"
                } else {
                    val freshText = currentNodes.filter { it.text.isNotBlank() }.joinToString(" | ") { it.text }
                    "Visual screencap unavailable. Screen elements: ${freshText.take(300)}"
                }
            }
            "inspect_real_world" -> {
                val cameraLens = args.optString("camera", "back").lowercase()
                val question = args.optString("question", "What is in front of the camera?")
                val facing = if (cameraLens.contains("front") || cameraLens.contains("selfie")) {
                    android.hardware.camera2.CameraMetadata.LENS_FACING_FRONT
                } else {
                    android.hardware.camera2.CameraMetadata.LENS_FACING_BACK
                }
                val jpegBytes = CameraVisionBridge.captureSilentSnapshot(context, facing)
                if (jpegBytes != null) {
                    liveClient?.sendRealtimeVideoFrame(jpegBytes)
                    "✅ Real-world optic frame from $cameraLens camera captured and transmitted to your vision stream, Sir. Answer Sir's question: $question"
                } else {
                    "❌ Optic sensors could not access the $cameraLens camera. Camera may be in use by another app or permission is missing, Sir."
                }
            }
            "toggle_flashlight" -> {
                val enable = args.optBoolean("enable", true)
                val (ok, msg) = HardwareControlBridge.toggleTorch(context, enable)
                if (ok) "✅ $msg" else "❌ $msg"
            }
            "toggle_hotspot" -> {
                val enable = args.optBoolean("enable", true)
                val (ok, msg) = HardwareControlBridge.toggleHotspot(context, enable)
                if (ok) "✅ $msg" else "❌ $msg"
            }
            "set_volume" -> {
                val stream = args.optString("stream", "media")
                val level = if (args.has("level_percent")) args.optInt("level_percent") else null
                val relative = if (args.has("relative_step")) args.optInt("relative_step") else null
                val mute = if (args.has("mute")) args.optBoolean("mute") else null
                val (ok, msg) = HardwareControlBridge.setVolume(context, stream, level, relative, mute)
                if (ok) "✅ $msg" else "❌ $msg"
            }
            "toggle_dnd" -> {
                val enable = args.optBoolean("enable", true)
                val (ok, msg) = HardwareControlBridge.setDnd(context, enable)
                if (ok) "✅ $msg" else "❌ $msg"
            }
            "toggle_auto_rotate" -> {
                val enable = args.optBoolean("enable", true)
                val (ok, msg) = HardwareControlBridge.toggleAutoRotate(enable)
                if (ok) "✅ $msg" else "❌ $msg"
            }
            "media_control" -> {
                val action = args.optString("action", "play_pause")
                val (ok, msg) = HardwareControlBridge.mediaControl(action)
                if (ok) "✅ $msg" else "❌ $msg"
            }
            "device_power_control" -> {
                val action = args.optString("action", "lock").lowercase()
                when (action) {
                    "reboot" -> {
                        val (ok, msg) = HardwareControlBridge.rebootDevice()
                        if (ok) "✅ $msg" else "❌ $msg"
                    }
                    "shutdown" -> {
                        val (ok, msg) = HardwareControlBridge.shutdownDevice()
                        if (ok) "✅ $msg" else "❌ $msg"
                    }
                    else -> {
                        val (ok, msg) = HardwareControlBridge.lockDevice(context)
                        if (ok) "✅ $msg" else "❌ $msg"
                    }
                }
            }
            "clear_app_data" -> {
                val pkg = args.optString("package_name")
                if (pkg.isBlank()) {
                    "❌ Package name required"
                } else {
                    val (ok, msg) = HardwareControlBridge.clearAppData(pkg)
                    if (ok) "✅ $msg" else "❌ $msg"
                }
            }
            "write_file" -> {
                val path = args.optString("path")
                val content = args.optString("content")
                val overwrite = args.optBoolean("overwrite", true)
                if (path.isBlank()) {
                    "❌ File path cannot be empty"
                } else {
                    val (ok, msg) = FileManagerBridge.writeFile(path, content, overwrite)
                    if (ok) "✅ $msg" else "❌ $msg"
                }
            }
            "read_file" -> {
                val path = args.optString("path")
                val maxLines = args.optInt("maxLines", 100)
                if (path.isBlank()) {
                    "❌ File path cannot be empty"
                } else {
                    val (ok, content) = FileManagerBridge.readFile(path, maxLines)
                    if (ok) "✅ File content:\n$content" else "❌ $content"
                }
            }
            "list_directory" -> {
                val path = args.optString("path").takeIf { it.isNotBlank() }
                val (ok, listing) = FileManagerBridge.listDirectory(path)
                if (ok) "✅ $listing" else "❌ $listing"
            }
            "manage_web_server" -> {
                val action = args.optString("action", "start").lowercase()
                val dir = args.optString("directory").takeIf { it.isNotBlank() }
                val port = args.optInt("port", 8080)
                when (action) {
                    "start" -> {
                        val (ok, msg) = LocalWebServer.start(dir, port)
                        if (ok) "✅ $msg" else "❌ $msg"
                    }
                    "stop" -> {
                        val (ok, msg) = LocalWebServer.stop()
                        if (ok) "✅ $msg" else "❌ $msg"
                    }
                    "status" -> {
                        "✅ ${LocalWebServer.getStatus()}"
                    }
                    else -> "❓ Unknown web server action: $action"
                }
            }
            "press_key" -> {
                val key = args.optString("key", "ENTER").uppercase()
                val keyCode = when (key) {
                    "ENTER" -> KeyEvent.KEYCODE_ENTER
                    "TAB" -> KeyEvent.KEYCODE_TAB
                    "BACK" -> KeyEvent.KEYCODE_BACK
                    "HOME" -> KeyEvent.KEYCODE_HOME
                    "SEARCH" -> KeyEvent.KEYCODE_SEARCH
                    "SPACE" -> KeyEvent.KEYCODE_SPACE
                    "DELETE", "BACKSPACE" -> KeyEvent.KEYCODE_DEL
                    "ESCAPE" -> KeyEvent.KEYCODE_ESCAPE
                    "DPAD_UP" -> KeyEvent.KEYCODE_DPAD_UP
                    "DPAD_DOWN" -> KeyEvent.KEYCODE_DPAD_DOWN
                    "DPAD_LEFT" -> KeyEvent.KEYCODE_DPAD_LEFT
                    "DPAD_RIGHT" -> KeyEvent.KEYCODE_DPAD_RIGHT
                    "DPAD_CENTER" -> KeyEvent.KEYCODE_DPAD_CENTER
                    "VOLUME_UP" -> KeyEvent.KEYCODE_VOLUME_UP
                    "VOLUME_DOWN" -> KeyEvent.KEYCODE_VOLUME_DOWN
                    "POWER" -> KeyEvent.KEYCODE_POWER
                    else -> KeyEvent.KEYCODE_ENTER
                }
                if (key == "BACK" && service != null) {
                    service.pressBack()
                    "✅ Key pressed: BACK"
                } else if (key == "HOME" && service != null) {
                    service.pressHome()
                    "✅ Key pressed: HOME"
                } else {
                    val ok = ShizukuBridge.keyEvent(keyCode)
                    if (ok) "✅ Key pressed: $key (code $keyCode)"
                    else "❌ Failed to press key: $key"
                }
            }
            "drag_gesture" -> {
                val startX = args.optInt("startX")
                val startY = args.optInt("startY")
                val endX = args.optInt("endX")
                val endY = args.optInt("endY")
                val durationMs = args.optLong("durationMs", 350L)
                if (service != null) {
                    service.performGlobalSwipe(startX.toFloat(), startY.toFloat(), endX.toFloat(), endY.toFloat(), durationMs)
                    "✅ Drag/swipe gesture executed from ($startX, $startY) to ($endX, $endY)"
                } else {
                    val ok = ShizukuBridge.swipe(startX, startY, endX, endY, durationMs.toInt())
                    if (ok) "✅ Drag/swipe gesture executed via shell from ($startX, $startY) to ($endX, $endY)"
                    else "❌ Failed to perform drag gesture"
                }
            }
            else -> {
                "❓ Unknown function: ${call.name}"
            }
        }

        if (executionResult.startsWith("❌")) {
            SoundEffectsManager.playErrorSound()
        }

        // Smart adaptive settle delay tuned for crisp speed
        val settleMs = when (call.name) {
            "open_app", "open_url" -> 200L
            "click_element", "type_text", "scroll", "swipe", "drag_gesture", "tap_coordinates", "clipboard_action" -> 90L
            else -> 20L
        }
        delay(settleMs)

        // Only read fresh screen UI when relevant to next screen action
        val skipUiRefresh = call.name in setOf(
            "web_search", "toggle_flashlight", "set_volume", "toggle_dnd",
            "toggle_auto_rotate", "media_control", "get_system_diagnostics",
            "read_latest_otp", "get_recent_notifications", "search_contacts",
            "write_file", "read_file", "list_directory", "manage_web_server",
            "answer_incoming_call", "reject_incoming_call", "draft_reply_to_last", "send_draft_reply",
            "schedule_task", "list_scheduled_tasks", "cancel_scheduled_task", "save_activity_note"
        )
        val freshUiJson = if (!skipUiRefresh) {
            val freshRoot = service?.getRootNode()
            val freshNodes = if (freshRoot != null) UiTreeExtractor.extractTree(freshRoot) else emptyList()
            UiTreeExtractor.toJson(freshNodes)
        } else {
            "[]"
        }

        val responseObj = JSONObject().apply {
            put("status", if (executionResult.startsWith("❌")) "error" else "success")
            put("result", executionResult)
            put("currentScreenUi", freshUiJson)
            if (!executionResult.startsWith("❌")) {
                put("nextStepGuidance", "Action succeeded. Continue silently to the next required step if needed, or call task_done ONCE with a single short confirmation (do NOT ask what next, do NOT repeat confirmations).")
            }
        }

        val scheduling = when {
            executionResult.startsWith("❌") -> "INTERRUPT" // Alert model immediately on failures
            call.name in setOf("web_search", "schedule_task", "list_scheduled_tasks", "cancel_scheduled_task", "clipboard_action", "send_whatsapp_message", "make_whatsapp_call", "make_imo_call", "send_sms", "reply_notification", "analyze_current_screen", "inspect_real_world", "get_system_diagnostics", "read_latest_otp", "get_recent_notifications", "search_contacts", "read_file", "list_directory", "manage_web_server") -> "INTERRUPT"
            else -> "WHEN_IDLE"
        }

        liveClient?.sendToolResponse(call.id, call.name, responseObj, scheduling = scheduling)
    }

    private fun getHindiActionName(name: String, args: JSONObject): String {
        return when (name) {
            "inspect_real_world" -> "Camera se samne dekh raha hoon, Sir"
            "open_app" -> "${args.optString("appName")} open kar raha hoon, Sir"
            "click_element" -> {
                val label = args.optString("text").takeIf { it.isNotBlank() } ?: "element"
                "$label par click kar raha hoon, Sir"
            }
            "type_text" -> "${args.optString("text")} type kar raha hoon, Sir"
            "scroll" -> "Screen ${if (args.optString("direction").equals("up", ignoreCase = true)) "upar" else "neeche"} scroll kar raha hoon, Sir"
            "tap_coordinates" -> "Screen par tap kar raha hoon, Sir"
            "swipe" -> "Swipe kar raha hoon, Sir"
            "global_action" -> "${args.optString("action")} button daba raha hoon, Sir"
            "open_url" -> "Link open kar raha hoon: ${args.optString("url")}"
            "take_screenshot" -> "Screenshot capture kar raha hoon, Sir"
            "clipboard_action" -> "Clipboard action kar raha hoon, Sir"
            "web_search" -> "Live web search kar raha hoon, Sir: ${args.optString("query")}"
            "answer_incoming_call" -> "Call utha raha hoon, Sir"
            "reject_incoming_call" -> "Call cut kar raha hoon, Sir"
            "draft_reply_to_last" -> "Drafting reply to latest message, Sir"
            "send_draft_reply" -> "Draft reply bhej raha hoon, Sir"
            "read_screen" -> "Screen inspect kar raha hoon, Sir"
            "lock_phone" -> "Phone lock kar raha hoon, Sir"
            "toggle_wifi" -> "Wi-Fi ${if (args.optBoolean("enable", true)) "on" else "off"} kar raha hoon, Sir"
            "toggle_bluetooth" -> "Bluetooth ${if (args.optBoolean("enable", true)) "on" else "off"} kar raha hoon, Sir"
            "toggle_mobile_data" -> "Mobile data ${if (args.optBoolean("enable", true)) "on" else "off"} kar raha hoon, Sir"
            "set_brightness" -> "Brightness adjust kar raha hoon, Sir"
            "execute_shell_command" -> "System command run kar raha hoon, Sir: ${args.optString("command")}"
            "get_system_diagnostics" -> "System telemetry and diagnostics inspect kar raha hoon, Sir"
            "get_recent_notifications" -> "Notifications check kar raha hoon, Sir"
            "reply_notification" -> "${args.optString("target")} ko reply bhej raha hoon, Sir"
            "read_latest_otp" -> "Latest OTP check kar raha hoon, Sir"
            "make_phone_call" -> "${args.optString("contact_or_number")} ko call mila raha hoon, Sir"
            "make_whatsapp_call" -> "WhatsApp par ${args.optString("contact_or_number")} ko call mila raha hoon, Sir"
            "send_whatsapp_message" -> "WhatsApp par ${args.optString("contact_or_number")} ko message bhej raha hoon, Sir"
            "make_imo_call" -> "IMO par ${args.optString("contact_or_number")} ko voice call kar raha hoon, Sir"
            "search_contacts" -> "Contacts search kar raha hoon, Sir"
            "send_sms" -> "${args.optString("contact_or_number")} ko SMS bhej raha hoon, Sir"
            "toggle_flashlight" -> "Torch ${if (args.optBoolean("enable", true)) "on" else "off"} kar raha hoon, Sir"
            "toggle_hotspot" -> "Hotspot ${if (args.optBoolean("enable", true)) "on" else "off"} kar raha hoon, Sir"
            "set_volume" -> "Volume adjust kar raha hoon, Sir"
            "toggle_dnd" -> "Do Not Disturb ${if (args.optBoolean("enable", true)) "on" else "off"} kar raha hoon, Sir"
            "toggle_auto_rotate" -> "Auto-rotate ${if (args.optBoolean("enable", true)) "on" else "off"} kar raha hoon, Sir"
            "media_control" -> "Media playback update kar raha hoon, Sir: ${args.optString("action")}"
            "device_power_control" -> "${args.optString("action")} command execute kar raha hoon, Sir"
            "clear_app_data" -> "${args.optString("package_name")} ka data clear kar raha hoon, Sir"
            "write_file" -> "Code file likh raha hoon, Sir: ${args.optString("path")}"
            "read_file" -> "File inspect kar raha hoon, Sir: ${args.optString("path")}"
            "list_directory" -> "Workspace files check kar raha hoon, Sir"
            "manage_web_server" -> "Web server ${args.optString("action")} kar raha hoon, Sir"
            "press_key" -> "${args.optString("key")} key press kar raha hoon, Sir"
            "drag_gesture" -> "Screen par gesture execute kar raha hoon, Sir"
            "task_done" -> args.optString("summary", "Kaam poora ho gaya, Sir!")
            "close_assistant" -> "Assistant session band kar raha hoon, Sir"
            else -> name
        }
    }

    override fun onToolCancellation(ids: List<String>) {
        Log.w(TAG, "Tool calls cancelled by Gemini server: $ids")
    }

    override fun onInterrupted() {
        Log.d(TAG, "onInterrupted received from server")
        audioPlayer?.stopAndClear()
        isModelSpeaking.set(false)
        if (assistantTranscriptBuffer.isNotBlank()) {
            historyStore.saveAssistantMessage(currentSessionId, assistantTranscriptBuffer.toString().trim())
            assistantTranscriptBuffer.setLength(0)
        }
    }

    override fun onTurnComplete() {
        lastTranscriptChunk = ""
        if (assistantTranscriptBuffer.isNotBlank()) {
            val finalMsg = assistantTranscriptBuffer.toString().trim()
            val now = System.currentTimeMillis()
            if (!finalMsg.equals(lastAssistantFinalText, ignoreCase = true) || now - lastAssistantFinalAt > 6000L) {
                historyStore.saveAssistantMessage(currentSessionId, finalMsg)
                lastAssistantFinalText = finalMsg
                lastAssistantFinalAt = now
            }
            assistantTranscriptBuffer.setLength(0)
        }
        engineScope.launch {
            onThinkingChanged?.invoke(false)
        }
    }

    override fun onInteractionStatus(status: String) {
        engineScope.launch {
            if (status == "IN_PROGRESS") {
                onThinkingChanged?.invoke(true)
            } else if (status == "IDLE") {
                onThinkingChanged?.invoke(false)
            }
        }
    }

    override fun onGoAway(timeLeft: String) {
        Log.w(TAG, "Gemini Live GoAway notice received (timeLeft=$timeLeft)")
        engineScope.launch {
            onStatusUpdate?.invoke("🔄 Session refresh in $timeLeft")
        }
    }

    override fun onError(error: String) {
        engineScope.launch {
            onStatusUpdate?.invoke("❌ $error")
            onThinkingChanged?.invoke(false)
        }
    }

    override fun onClosed(code: Int, reason: String) {
        engineScope.launch {
            if (isSessionActive.get()) {
                if (code == 1000) {
                    onStatusUpdate?.invoke("⏹ Session samapt")
                    stopSession()
                } else {
                    onStatusUpdate?.invoke("🔄 Reconnecting: $reason")
                }
            }
        }
    }
}
