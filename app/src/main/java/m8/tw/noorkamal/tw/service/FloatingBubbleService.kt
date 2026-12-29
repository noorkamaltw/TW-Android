package m8.tw.noorkamal.tw.service

import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.AlphaAnimation
import android.view.animation.AnimationSet
import android.view.animation.TranslateAnimation
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import m8.tw.noorkamal.tw.DashboardChatBridge
import m8.tw.noorkamal.tw.MainActivity
import m8.tw.noorkamal.tw.R
import m8.tw.noorkamal.tw.agent.AgentLlmEngine
import m8.tw.noorkamal.tw.agent.GeminiLiveEngine
import m8.tw.noorkamal.tw.ai.GroqApiClient
import m8.tw.noorkamal.tw.audio.SoundEffectsManager
import m8.tw.noorkamal.tw.audio.WakeWordDetector
import m8.tw.noorkamal.tw.security.SecureKeyStore
import m8.tw.noorkamal.tw.system.HardwareControlBridge
import m8.tw.noorkamal.tw.ui.ArcReactorView
import kotlinx.coroutines.*
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * FloatingBubbleService — Always-on-top overlay bubble for TW AI.
 *
 * Features:
 * - Foreground service with notification (won't be killed by Android)
 * - Tap to START recording → tap again to STOP and process
 * - Long-press for menu: Clear subtitles, Keep screen on, Repeat last
 * - Subtitle-style scrolling transcript (NO auto-disappear)
 * - Pulse animation while listening, orbit animation while thinking
 * - Vibration feedback on start/stop
 * - Sound effect on task complete
 * - Draggable bubble
 * - Double-tap to repeat last command
 */
class FloatingBubbleService : Service() {

    companion object {
        private const val TAG = "FloatingBubble"
        const val ACTION_START = "m8.tw.noorkamal.tw.START_BUBBLE"
        const val ACTION_STOP = "m8.tw.noorkamal.tw.STOP_BUBBLE"
        private const val NOTIFICATION_ID = 42
        private const val CHANNEL_ID = "tw_agent_channel"

        private const val MAX_RECORDING_SECONDS = 10
        private const val SAMPLE_RATE = 16000
        private const val MAX_SUBTITLE_LINES = 5

        private val WAKE_WORDS = listOf(
            "tw", "hey tw", "ok tw", "okay tw", "hi tw", "hello tw",
            "tw,", "hey tw,"
        )

        @Volatile
        var isRunning = false
            private set

        @Volatile
        private var serviceInstance: FloatingBubbleService? = null

        /**
         * Routes incoming notifications directly into the TW Bubble system
         * so the user hears the notification AND can immediately give commands (reply/draft/call/ignore).
         * Replaces the old one-way background TTS announcer.
         */
        fun announceNotificationViaBubble(
            context: Context,
            appName: String,
            sender: String,
            message: String
        ) {
            val svc = serviceInstance ?: return
            svc.scope.launch(Dispatchers.Main) {
                val display = "📩 $appName • $sender: $message"
                svc.addSubtitle(display)

                // If user manually put TW into Standby, keep mic 100% free (no audio/mic hijack!)
                if (svc.isInStandby) return@launch

                val prompt = "Incoming notification on $appName from $sender: \"$message\". " +
                    "Read the sender name and message briefly in one sentence, then listen silently for my command (do NOT auto-draft a reply unless I ask)."

                val engine = svc.geminiLiveEngine
                if (engine?.isRunning() == true) {
                    engine.sendText(prompt)
                } else {
                    svc.wakeWordDetector?.pause()
                    svc.arcReactorView?.syncFromCatalog()
                    svc.arcReactorView?.setState(ArcReactorView.State.LISTENING)
                    svc.animateBubble(true)
                    engine?.setPendingPrompt(prompt)
                    engine?.startSession()
                }
            }
        }

        fun sendScreenFrame(bytes: ByteArray): Boolean {
            return serviceInstance?.geminiLiveEngine?.sendScreenFrame(bytes) == true
        }

        fun onAppVisibilityChanged(isForeground: Boolean) {
            serviceInstance?.let { service ->
                service.scope.launch {
                    if (isForeground) {
                        service.removeBubbleOverlay()
                    } else if (service.bubbleView == null) {
                        service.createBubble()
                    }
                }
            }
        }
    }

    private lateinit var windowManager: WindowManager
    private var bubbleView: View? = null
    private var arcReactorView: ArcReactorView? = null
    private var subtitleView: View? = null
    private var agentEngine: AgentLlmEngine? = null
    private var geminiLiveEngine: GeminiLiveEngine? = null
    private var wakeWordDetector: WakeWordDetector? = null
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private var isListening = false
    private var isProcessingCommand = false
    private var isInStandby = false
    private var recordingJob: Job? = null
    private var audioRecord: AudioRecord? = null
    private val subtitleHistory = mutableListOf<String>()

    // Keep screen on
    private var wakeLock: PowerManager.WakeLock? = null
    private var keepScreenOn = false

    // Double-tap & last command
    private var lastTapTime = 0L
    private var lastCommand: String? = null

    // Thinking animation
    private var thinkingAnimator: ValueAnimator? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        serviceInstance = this
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        SoundEffectsManager.init(applicationContext)

        agentEngine = AgentLlmEngine(applicationContext)
        agentEngine?.onStatusUpdate = { status ->
            scope.launch(Dispatchers.Main) {
                addSubtitle(status)
                if (status.startsWith("✅")) {
                    isProcessingCommand = false
                    stopThinkingAnimation()
                    playCompletionSound()
                    vibratePattern(longArrayOf(0, 80, 60, 80)) // success pattern
                    wakeWordDetector?.resume()
                } else if (status.startsWith("❌") || status.startsWith("⚠️") || status.startsWith("⏹")) {
                    isProcessingCommand = false
                    stopThinkingAnimation()
                    vibrateShort()
                    wakeWordDetector?.resume()
                }
            }
        }

        // Initialize Gemini Live Engine
        geminiLiveEngine = GeminiLiveEngine(applicationContext).apply {
            onStatusUpdate = { status ->
                scope.launch(Dispatchers.Main) {
                    addSubtitle(status)

                    when {
                        status.startsWith("⚡") -> DashboardChatBridge.updateCoreStatus("SPEAKING")
                        status.startsWith("🗣️") || status.startsWith("🎤") ->
                            DashboardChatBridge.updateCoreStatus("LISTENING")
                    }

                    if (status.startsWith("🗣️")) {
                        DashboardChatBridge.updateUserTranscript(
                            status.removePrefix("🗣️").trim().trim('"')
                        )
                    } else if (status.startsWith("⚡")) {
                        DashboardChatBridge.updateAssistantTranscript(
                            status.removePrefix("⚡").trim()
                        )
                    }

                    if (status.startsWith("⚡")) {
                        arcReactorView?.setState(ArcReactorView.State.SPEAKING)
                    } else if (status.startsWith("🗣️")) {
                        arcReactorView?.syncFromCatalog()
                        arcReactorView?.setState(ArcReactorView.State.LISTENING)
                    } else if (status.startsWith("✅")) {
                        arcReactorView?.syncFromCatalog()
                        arcReactorView?.setState(ArcReactorView.State.LISTENING)
                        stopThinkingAnimation()
                        if (status.contains("Ho gaya") || status.contains("completed") || status.contains("poora")) {
                            playCompletionSound()
                            vibratePattern(longArrayOf(0, 80, 60, 80))
                        }
                    } else if (status.startsWith("❌") || status.startsWith("⚠️") || status.startsWith("⏹")) {
                        arcReactorView?.syncFromCatalog()
                    arcReactorView?.setState(ArcReactorView.State.IDLE)
                        stopThinkingAnimation()
                        vibrateShort()
                    }
                }
            }
            onThinkingChanged = { thinking ->
                scope.launch(Dispatchers.Main) {
                    if (thinking) {
                        DashboardChatBridge.updateCoreStatus("THINKING")
                        arcReactorView?.setState(ArcReactorView.State.THINKING)
                        startThinkingAnimation()
                    } else {
                        if (geminiLiveEngine?.isRunning() == true) {
                            DashboardChatBridge.updateCoreStatus("LISTENING")
                            arcReactorView?.syncFromCatalog()
                        arcReactorView?.setState(ArcReactorView.State.LISTENING)
                        } else {
                            arcReactorView?.syncFromCatalog()
                    arcReactorView?.setState(ArcReactorView.State.IDLE)
                        }
                        stopThinkingAnimation()
                    }
                }
            }
            onSessionEnded = {
                val endedWhileStandby = isInStandby
                val endedSeq = standbySeq
                scope.launch(Dispatchers.Main) {
                    // Ignore stale session-end callbacks if user already resumed!
                    if (endedSeq != standbySeq && !isInStandby) return@launch
                    if (geminiLiveEngine?.isRunning() == true) return@launch

                    DashboardChatBridge.updateCoreStatus(if (isInStandby || endedWhileStandby) "STANDBY" else "TAP TO INITIALIZE")
                    arcReactorView?.syncFromCatalog()
                    arcReactorView?.setState(ArcReactorView.State.IDLE)
                    animateBubble(false)
                    stopThinkingAnimation()
                    if (isInStandby) {
                        // In explicit Standby: fully release mic & stop recognition so music never pauses!
                        wakeWordDetector?.stop()
                    } else {
                        wakeWordDetector?.resume(delayMs = 550L)
                    }
                }
            }
        }

        scope.launch {
            DashboardChatBridge.outgoing.collect { text ->
                val sent = geminiLiveEngine?.sendText(text) == true
                if (!sent) {
                    DashboardChatBridge.updateAssistantTranscript(
                        "Gemini Live is not active. Start a TW session first."
                    )
                }
            }
        }

        // Initialize background Hands-Free Wake Word detector ("Hey TW")
        wakeWordDetector = WakeWordDetector(applicationContext) { matchedKeyword ->
            scope.launch(Dispatchers.Main) {
                if (isInStandby) return@launch
                Log.d(TAG, "⚡ Wake word detected: $matchedKeyword")
                SoundEffectsManager.playWakeSound()
                vibratePattern(longArrayOf(0, 80, 50, 80))
                addSubtitle("⚡ Wake word: \"$matchedKeyword\"")

                val mode = SecureKeyStore.getEngineMode(applicationContext)
                if (mode == SecureKeyStore.ENGINE_GEMINI_LIVE) {
                    if (geminiLiveEngine?.isRunning() != true) {
                        wakeWordDetector?.pause()
                        arcReactorView?.syncFromCatalog()
                        arcReactorView?.setState(ArcReactorView.State.LISTENING)
                        animateBubble(true)
                        geminiLiveEngine?.startSession()
                        if (geminiLiveEngine?.isRunning() != true) {
                            wakeWordDetector?.resume(delayMs = 500L)
                        }
                    }
                } else {
                    if (!isListening && !isProcessingCommand) {
                        wakeWordDetector?.pause()
                        startWhisperRecording()
                    }
                }
            }
        }.apply {
            start()
        }

        isRunning = true
        startForegroundNotification()
        if (!MainActivity.isAppForeground && bubbleView == null) createBubble()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopAgentAndService()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                isInStandby = false
                val mode = SecureKeyStore.getEngineMode(applicationContext)
                if (mode == SecureKeyStore.ENGINE_GEMINI_LIVE) {
                    // Dashboard MIC/Arc Reactor starts a live conversation immediately.
                    // Wake-word listening remains available again after the live session ends.
                    wakeWordDetector?.pause()
                    DashboardChatBridge.updateCoreStatus("LISTENING")
                    arcReactorView?.setState(ArcReactorView.State.LISTENING)
                    animateBubble(true)
                    geminiLiveEngine?.startSession()

                    // If startup was rejected (for example, missing accessibility service
                    // or Gemini key), restore the wake-word detector instead of leaving it paused.
                    if (geminiLiveEngine?.isRunning() != true) {
                        wakeWordDetector?.resume()
                    }
                } else {
                    // Non-Live engine modes continue using hands-free wake-word listening.
                    wakeWordDetector?.resume()
                }
            }
        }
        if (!MainActivity.isAppForeground && bubbleView == null) createBubble()
        return START_STICKY
    }

    private fun stopAgentAndService() {
        // Stop every active task and audio capture before cancelling the service scope.
        try { wakeWordDetector?.stop() } catch (_: Exception) {}
        wakeWordDetector = null

        try { stopRecording() } catch (_: Exception) {}
        try { agentEngine?.cancelTask() } catch (_: Exception) {}
        try { geminiLiveEngine?.stopSession() } catch (_: Exception) {}

        try { SoundEffectsManager.release() } catch (_: Exception) {}
        try { stopThinkingAnimation() } catch (_: Exception) {}
        try { releaseWakeLock() } catch (_: Exception) {}

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Exception) {}

        stopSelf()
    }

    override fun onDestroy() {
        isRunning = false
        if (serviceInstance === this) serviceInstance = null

        try { wakeWordDetector?.stop() } catch (_: Exception) {}
        wakeWordDetector = null
        try { stopRecording() } catch (_: Exception) {}
        try { agentEngine?.cancelTask() } catch (_: Exception) {}
        try { geminiLiveEngine?.stopSession() } catch (_: Exception) {}
        geminiLiveEngine = null

        try { SoundEffectsManager.release() } catch (_: Exception) {}
        try { m8.tw.noorkamal.tw.system.LocalWebServer.stop() } catch (_: Exception) {}
        try { stopThinkingAnimation() } catch (_: Exception) {}
        try { releaseWakeLock() } catch (_: Exception) {}

        scope.cancel()

        bubbleView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        subtitleView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        bubbleView = null
        subtitleView = null
        arcReactorView = null
        super.onDestroy()
    }

    // =========================================================================
    // === Foreground Notification (prevents Android from killing service) ===
    // =========================================================================

    private fun startForegroundNotification() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_ID, "TW AI Assistant",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "TW background service"
                    setShowBadge(false)
                }
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.createNotificationChannel(channel)
            }

            val openApp = PendingIntent.getActivity(
                this, 0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("TW Active")
                .setContentText("Tap bubble to give command")
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOngoing(true)
                .setContentIntent(openApp)
                .build()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not start foreground service: ${e.message}")
            // Service still works, just not as foreground — may be killed by system
        }
    }

    // =========================================================================
    // === Bubble Creation ===
    // =========================================================================

    private fun removeBubbleOverlay() {
        bubbleView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        subtitleView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        bubbleView = null
        subtitleView = null
        arcReactorView = null
    }

    private fun createBubble() {
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

        val bubbleSize = dpToPx(58)
        val arcReactor = ArcReactorView(this).apply {
            elevation = dpToPx(10).toFloat()
        }
        arcReactorView = arcReactor

        val bubbleParams = WindowManager.LayoutParams(
            bubbleSize, bubbleSize, overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dpToPx(10); y = dpToPx(400)
        }

        // Touch: drag + tap + double-tap + long press
        var initialX = 0; var initialY = 0
        var initialTouchX = 0f; var initialTouchY = 0f
        var isMoved = false
        val longPressHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val longPressRunnable = Runnable { if (!isMoved) { vibrateShort(); showBubbleMenu() } }

        arcReactor.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = bubbleParams.x; initialY = bubbleParams.y
                    initialTouchX = event.rawX; initialTouchY = event.rawY
                    isMoved = false
                    longPressHandler.postDelayed(longPressRunnable, 600)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (Math.abs(dx) > dpToPx(5) || Math.abs(dy) > dpToPx(5)) {
                        if (!isMoved) {
                            isMoved = true
                            longPressHandler.removeCallbacks(longPressRunnable)
                        }
                    }
                    bubbleParams.x = initialX + dx; bubbleParams.y = initialY + dy
                    windowManager.updateViewLayout(arcReactor, bubbleParams); true
                }
                MotionEvent.ACTION_UP -> {
                    longPressHandler.removeCallbacks(longPressRunnable)
                    if (!isMoved) {
                        showBubbleActionMenu()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    longPressHandler.removeCallbacks(longPressRunnable)
                    true
                }
                else -> false
            }
        }

        windowManager.addView(arcReactor, bubbleParams)
        bubbleView = arcReactor

        // === Subtitle overlay ===
        val subtitleContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpToPx(20), dpToPx(10), dpToPx(20), dpToPx(10))
            background = createSubtitleBackground()
            visibility = View.GONE
        }

        val subtitleText = TextView(this).apply {
            id = View.generateViewId()
            tag = "subtitle_text"
            text = ""
            textSize = 14f
            setTextColor(0xFFFFFFFF.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = MAX_SUBTITLE_LINES
            ellipsize = TextUtils.TruncateAt.END
            setShadowLayer(4f, 0f, 2f, 0x80000000.toInt())
            lineHeight = dpToPx(22)
        }
        subtitleContainer.addView(subtitleText)

        val subtitleParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; y = dpToPx(80) }

        windowManager.addView(subtitleContainer, subtitleParams)
        subtitleView = subtitleContainer
    }

    // =========================================================================
    // === Long-Press Menu ===
    // =========================================================================

    // =========================================================================
    // === Long-Press Stark HUD Quick Controls Menu ===
    // =========================================================================

    private fun showBubbleActionMenu() {
        if (bubbleView == null) return

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

        val menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpToPx(16), dpToPx(12), dpToPx(16), dpToPx(12))
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                setColor(0xF5040811.toInt())
                cornerRadius = dpToPx(16).toFloat()
                setStroke(dpToPx(1), 0xFF00F0FF.toInt())
            }
            elevation = dpToPx(20).toFloat()
        }

        val title = TextView(this).apply {
            text = "TW AGENT"
            textSize = 12f
            setTextColor(0xFF00F0FF.toInt())
            typeface = Typeface.create("monospace", Typeface.BOLD)
            setPadding(dpToPx(12), dpToPx(5), dpToPx(12), dpToPx(10))
        }
        menu.addView(title)

        fun dismissMenu() {
            try { windowManager.removeView(menu) } catch (_: Exception) {}
        }

        fun addOption(label: String, color: Int, action: () -> Unit) {
            val item = TextView(this).apply {
                text = label
                textSize = 15f
                setTextColor(color)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(dpToPx(12), dpToPx(13), dpToPx(12), dpToPx(13))
                isClickable = true
                setOnClickListener {
                    dismissMenu()
                    vibrateShort()
                    action()
                }
            }
            menu.addView(item)
        }

        val captionHidden = SecureKeyStore.isBubbleCaptionHidden(applicationContext)

        addOption(
            if (isInStandby) "▶  Resume from Standby" else "💤  Standby (Release Mic)",
            if (isInStandby) 0xFF22D3A6.toInt() else 0xFFFFB830.toInt()
        ) {
            toggleStandbyMode()
        }

        addOption(
            if (captionHidden) "💬  Show Caption (OFF → ON)" else "🚫  Hide Caption (ON → OFF)",
            0xFF38BDF8.toInt()
        ) {
            val nextHidden = !SecureKeyStore.isBubbleCaptionHidden(applicationContext)
            SecureKeyStore.setBubbleCaptionHidden(applicationContext, nextHidden)
            if (nextHidden) {
                clearSubtitles()
            } else {
                addSubtitle("💬 Captions visible")
            }
        }

        addOption("◉  Hide Bubble", 0xFFE2E8F0.toInt()) {
            // Hide only the overlay. Agent, wake-word listener and microphone remain active.
            removeBubbleOverlay()
        }

        addOption("⏻  Stop TW Agent", 0xFFFF6B6B.toInt()) {
            stopAgentAndService()
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }

        try {
            windowManager.addView(menu, params)
            scope.launch {
                delay(6000)
                dismissMenu()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not show Bubble action menu: ${e.message}")
        }
    }

    private fun showBubbleMenu() {
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

        val menuLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpToPx(16), dpToPx(14), dpToPx(16), dpToPx(14))
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                setColor(0xF5040811.toInt()) // Obsidian Black
                cornerRadius = dpToPx(16).toFloat()
                setStroke(dpToPx(1.5f.toInt()), 0xFF00F0FF.toInt()) // Stark Arc Cyan Border
            }
            elevation = dpToPx(20).toFloat()
        }

        // Header
        val header = TextView(this).apply {
            text = "⬡ TW NOOR KAMAL • TW HUD"
            textSize = 12f
            setTextColor(0xFF00F0FF.toInt())
            typeface = Typeface.create("monospace", Typeface.BOLD)
            setPadding(dpToPx(14), dpToPx(4), dpToPx(14), dpToPx(12))
            letterSpacing = 0.15f
        }
        menuLayout.addView(header)

        // Divider
        val divider = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dpToPx(1)).apply {
                bottomMargin = dpToPx(8)
            }
            setBackgroundColor(0x3300F0FF.toInt())
        }
        menuLayout.addView(divider)

        data class MenuItem(val label: String, val onClick: () -> Unit)

        val items = mutableListOf<MenuItem>()

        // 1. Torch Toggle
        val isTorch = HardwareControlBridge.isTorchActive()
        items.add(MenuItem(if (isTorch) "🔦 Flashlight: Active (Tap to turn OFF)" else "🔦 Flashlight: Inactive (Tap to turn ON)") {
            val (ok, msg) = HardwareControlBridge.toggleTorch(applicationContext, !isTorch)
            addSubtitle(if (ok) "⚡ $msg" else "❌ $msg")
            vibrateShort()
        })

        // 2. Hotspot Toggle
        items.add(MenuItem("📶 Hotspot: Quick Toggle") {
            scope.launch {
                addSubtitle("⚡ Toggling Hotspot, Sir...")
                val (ok, msg) = HardwareControlBridge.toggleHotspot(applicationContext, true)
                addSubtitle(if (ok) "✅ $msg" else "❌ $msg")
                vibrateShort()
            }
        })

        // 3. Screen Always-On
        items.add(MenuItem(if (keepScreenOn) "🌙 Screen: Auto-off" else "☀️ Screen: Always On") {
            toggleKeepScreenOn()
            vibrateShort()
        })

        // 4. Repeat Command
        items.add(MenuItem("🔄 Repeat Last Command") {
            repeatLastCommand()
            vibrateShort()
        })

        // 5. Clear HUD Subtitles
        items.add(MenuItem("🗑️ Clear HUD Log") {
            clearSubtitles()
            vibrateShort()
        })

        // 6. Close TW
        items.add(MenuItem("❌ Power Down TW") {
            vibrateShort()
            stopSelf()
        })

        items.forEach { item ->
            val tv = TextView(this).apply {
                text = item.label
                textSize = 14f
                setTextColor(0xFFE2E8F0.toInt())
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(dpToPx(14), dpToPx(10), dpToPx(14), dpToPx(10))
                setOnClickListener {
                    try { windowManager.removeView(menuLayout) } catch (_: Exception) {}
                    item.onClick()
                }
            }
            menuLayout.addView(tv)
        }

        val menuParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.CENTER }

        menuLayout.setOnClickListener {
            try { windowManager.removeView(menuLayout) } catch (_: Exception) {}
        }

        windowManager.addView(menuLayout, menuParams)

        scope.launch {
            delay(6000)
            try { windowManager.removeView(menuLayout) } catch (_: Exception) {}
        }
    }

    private fun repeatLastCommand() {
        val cmd = lastCommand
        if (cmd.isNullOrBlank()) {
            addSubtitle("❌ No previous command")
            return
        }
        isProcessingCommand = true
        subtitleHistory.clear()
        addSubtitle("🔄 Repeating: \"$cmd\"")
        startThinkingAnimation()
        agentEngine?.startTask(cmd, scope)
    }

    private fun toggleKeepScreenOn() {
        keepScreenOn = !keepScreenOn
        if (keepScreenOn) {
            acquireWakeLock()
            addSubtitle("☀️ Screen will stay on")
        } else {
            releaseWakeLock()
            addSubtitle("🌙 Screen auto-off restored")
        }
    }

    @Suppress("DEPRECATION")
    private fun acquireWakeLock() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "tw:screenon"
            )
        }
        wakeLock?.acquire(60 * 60 * 1000L)
    }

    private fun releaseWakeLock() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        wakeLock = null
    }

    // =========================================================================
    // === Subtitle System ===
    // =========================================================================

    @Volatile private var standbySeq = 0

    private fun toggleStandbyMode() {
        standbySeq++
        if (!isInStandby) {
            // Enter FULL Standby: stop session + recording + WakeWordDetector so ZERO mic is held!
            isInStandby = true
            try { wakeWordDetector?.stop() } catch (_: Exception) {}
            try { stopRecording() } catch (_: Exception) {}
            try { geminiLiveEngine?.stopSession() } catch (_: Exception) {}
            isListening = false
            isProcessingCommand = false
            stopThinkingAnimation()
            animateBubble(false)
            arcReactorView?.syncFromCatalog()
            arcReactorView?.setState(ArcReactorView.State.IDLE)
            DashboardChatBridge.updateCoreStatus("STANDBY")
            addSubtitle("💤 Standby ON — mic released")
        } else {
            // Resume from Standby: IMMEDIATELY start live mic + fallback wake-word listener!
            isInStandby = false
            SoundEffectsManager.playWakeSound()
            val mode = SecureKeyStore.getEngineMode(applicationContext)
            if (mode == SecureKeyStore.ENGINE_GEMINI_LIVE) {
                wakeWordDetector?.pause()
                DashboardChatBridge.updateCoreStatus("LISTENING")
                arcReactorView?.syncFromCatalog()
                arcReactorView?.setState(ArcReactorView.State.LISTENING)
                animateBubble(true)
                geminiLiveEngine?.startSession()
                if (geminiLiveEngine?.isRunning() != true) {
                    // If session couldn't start (e.g. missing key/accessibility), re-arm wake-word!
                    wakeWordDetector?.resume(delayMs = 350L)
                    DashboardChatBridge.updateCoreStatus("TAP TO INITIALIZE")
                } else {
                    addSubtitle("🎤 Mic ON — listening")
                }
            } else {
                wakeWordDetector?.resume(delayMs = 200L)
                addSubtitle("⚡ Standby OFF — say \"Hey TW\"")
            }
        }
    }

    private var subtitleFadeJob: Job? = null

    private fun addSubtitle(text: String) {
        if (SecureKeyStore.isBubbleCaptionHidden(applicationContext)) return

        val obsolete = listOf(
            "gemini live se connect ho rahai",
            "setup bheja ja raha hai",
            "gemini live taiyar hai",
            "sun raha hoon"
        )
        if (obsolete.any { text.lowercase().contains(it) }) return

        subtitleHistory.add(text)
        while (subtitleHistory.size > MAX_SUBTITLE_LINES) subtitleHistory.removeAt(0)

        subtitleView?.let { view ->
            if (view.visibility != View.VISIBLE) {
                view.visibility = View.VISIBLE
                val slideUp = TranslateAnimation(0f, 0f, dpToPx(30).toFloat(), 0f).apply { duration = 200 }
                val fadeIn = AlphaAnimation(0f, 1f).apply { duration = 200 }
                val animSet = AnimationSet(true).apply { addAnimation(slideUp); addAnimation(fadeIn) }
                view.startAnimation(animSet)
            }
            val tv = view.findViewWithTag<TextView>("subtitle_text")
            tv?.text = subtitleHistory.joinToString("\n")
        }

        subtitleFadeJob?.cancel()
        subtitleFadeJob = scope.launch {
            delay(4500)
            clearSubtitles()
        }
    }

    private fun clearSubtitles() {
        subtitleHistory.clear()
        subtitleView?.let { view ->
            val fadeOut = AlphaAnimation(1f, 0f).apply { duration = 200 }
            view.startAnimation(fadeOut)
            scope.launch { delay(200); view.visibility = View.GONE }
        }
    }

    // =========================================================================
    // === Bubble Tap / Double-Tap ===
    // =========================================================================

    private fun onBubbleTapped() {
        val mode = SecureKeyStore.getEngineMode(applicationContext)
        if (mode == SecureKeyStore.ENGINE_GEMINI_LIVE) {
            if (geminiLiveEngine?.isRunning() == true) {
                geminiLiveEngine?.stopSession()
                arcReactorView?.setState(ArcReactorView.State.IDLE)
                stopThinkingAnimation()
                animateBubble(false)
                vibrateShort()
                wakeWordDetector?.resume()
            } else {
                wakeWordDetector?.pause()
                SoundEffectsManager.playWakeSound()
                vibrateShort()
                arcReactorView?.setState(ArcReactorView.State.LISTENING)
                animateBubble(true)
                geminiLiveEngine?.startSession()
            }
            return
        }

        // Groq Mode
        if (isProcessingCommand) {
            agentEngine?.cancelTask()
            isProcessingCommand = false
            stopRecording()
            stopThinkingAnimation()
            addSubtitle("⏹ Cancelled")
            vibrateShort()
            wakeWordDetector?.resume()
            return
        }
        if (isListening) {
            stopRecordingAndProcess()
        } else {
            wakeWordDetector?.pause()
            SoundEffectsManager.playWakeSound()
            startWhisperRecording()
        }
    }

    private fun onDoubleTap() {
        vibratePattern(longArrayOf(0, 50, 40, 50))
        repeatLastCommand()
    }

    // =========================================================================
    // === Vibration & Sound ===
    // =========================================================================

    private fun vibrateShort() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(VibrationEffect.createOneShot(50, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    v.vibrate(VibrationEffect.createOneShot(50, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION") v.vibrate(50)
                }
            }
        } catch (_: Exception) {}
    }

    private fun vibratePattern(pattern: LongArray) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
            } else {
                @Suppress("DEPRECATION")
                val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    v.vibrate(VibrationEffect.createWaveform(pattern, -1))
                } else {
                    @Suppress("DEPRECATION") v.vibrate(pattern, -1)
                }
            }
        } catch (_: Exception) {}
    }

    private fun playCompletionSound() {
        try {
            SoundEffectsManager.playCompleteSound()
        } catch (_: Exception) {}
    }

    // =========================================================================
    // === Thinking Animation (rotating glow while LLM processing) ===
    // =========================================================================

    private fun startThinkingAnimation() {
        bubbleView?.let { view ->
            thinkingAnimator?.cancel()
            thinkingAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
                duration = 2000
                repeatCount = ValueAnimator.INFINITE
                interpolator = AccelerateDecelerateInterpolator()
                addUpdateListener { anim ->
                    val angle = anim.animatedValue as Float
                    view.rotation = angle
                    // Subtle pulse
                    val scale = 1f + 0.08f * Math.sin(Math.toRadians(angle.toDouble() * 2)).toFloat()
                    view.scaleX = scale
                    view.scaleY = scale
                }
            }
            thinkingAnimator?.start()
        }
    }

    private fun stopThinkingAnimation() {
        thinkingAnimator?.cancel()
        thinkingAnimator = null
        bubbleView?.let { view ->
            view.rotation = 0f
            view.scaleX = 1f
            view.scaleY = 1f
        }
    }

    // =========================================================================
    // === Whisper STT Recording ===
    // =========================================================================

    private fun startWhisperRecording() {
        if (!AutoAgentService.isRunning()) {
            addSubtitle("❌ Enable Accessibility Service first!")
            return
        }

        isListening = true
        animateBubble(true)
        vibrateShort()
        addSubtitle("🎤 Listening... tap to send")

        recordingJob = scope.launch(Dispatchers.IO) {
            try {
                val bufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                audioRecord = AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferSize * 4)

                if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
                    withContext(Dispatchers.Main) { addSubtitle("❌ Microphone unavailable"); isListening = false; animateBubble(false) }
                    return@launch
                }

                val audioBuffer = mutableListOf<Short>()
                val buffer = ShortArray(bufferSize)
                audioRecord?.startRecording()
                val maxSamples = SAMPLE_RATE * MAX_RECORDING_SECONDS

                while (isListening && audioBuffer.size < maxSamples) {
                    val read = audioRecord?.read(buffer, 0, buffer.size) ?: 0
                    if (read > 0) for (i in 0 until read) audioBuffer.add(buffer[i])
                }

                audioRecord?.stop(); audioRecord?.release(); audioRecord = null

                if (audioBuffer.isEmpty()) {
                    withContext(Dispatchers.Main) { isListening = false; animateBubble(false); addSubtitle("❌ No audio captured") }
                    return@launch
                }

                withContext(Dispatchers.Main) {
                    isListening = false
                    animateBubble(false)
                    vibrateShort()
                    addSubtitle("🔄 Transcribing...")
                }

                val wavFile = saveAsWav(audioBuffer)
                if (wavFile == null) { withContext(Dispatchers.Main) { addSubtitle("❌ Failed to save audio") }; return@launch }

                val transcript = GroqApiClient.transcribeAudio(applicationContext, wavFile, null)
                wavFile.delete()

                withContext(Dispatchers.Main) {
                    if (transcript.isNullOrBlank()) {
                        addSubtitle("❌ Couldn't understand, try again")
                    } else {
                        val command = stripWakeWord(transcript)
                        lastCommand = command
                        isProcessingCommand = true
                        subtitleHistory.clear()
                        addSubtitle("🗣️ \"$command\"")
                        startThinkingAnimation()
                        agentEngine?.startTask(command, scope)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Whisper recording failed", e)
                withContext(Dispatchers.Main) { isListening = false; animateBubble(false); addSubtitle("❌ Error: ${e.message?.take(40)}") }
            }
        }
    }

    private fun stopRecordingAndProcess() {
        isListening = false; animateBubble(false)
        vibrateShort()
        addSubtitle("🔄 Processing...")
    }

    private fun stopRecording() {
        isListening = false; recordingJob?.cancel(); recordingJob = null
        try { audioRecord?.stop(); audioRecord?.release() } catch (_: Exception) {}
        audioRecord = null; animateBubble(false)
    }

    private fun saveAsWav(audioData: List<Short>): File? {
        return try {
            val file = File(cacheDir, "whisper_input_${System.currentTimeMillis()}.wav")
            val totalPcmBytes = audioData.size * 2
            FileOutputStream(file).use { fos ->
                val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                header.put("RIFF".toByteArray()); header.putInt(36 + totalPcmBytes)
                header.put("WAVE".toByteArray()); header.put("fmt ".toByteArray())
                header.putInt(16); header.putShort(1); header.putShort(1)
                header.putInt(SAMPLE_RATE); header.putInt(SAMPLE_RATE * 2)
                header.putShort(2); header.putShort(16)
                header.put("data".toByteArray()); header.putInt(totalPcmBytes)
                fos.write(header.array())
                val pcmBytes = ByteBuffer.allocate(totalPcmBytes).order(ByteOrder.LITTLE_ENDIAN)
                for (sample in audioData) pcmBytes.putShort(sample)
                fos.write(pcmBytes.array())
            }
            file
        } catch (e: Exception) { Log.e(TAG, "Failed to save WAV", e); null }
    }

    // =========================================================================
    // === Helpers ===
    // =========================================================================

    private fun stripWakeWord(command: String): String {
        val lower = command.trim().lowercase()
        for (wake in WAKE_WORDS) {
            if (lower.startsWith(wake)) {
                val stripped = command.substring(wake.length).trim().trimStart(',', ' ')
                if (stripped.isNotEmpty()) return stripped
            }
        }
        return command.trim()
    }

    private fun animateBubble(listening: Boolean) {
        bubbleView?.let { view ->
            ValueAnimator.ofFloat(view.scaleX, if (listening) 1.25f else 1.0f).apply {
                duration = 200; interpolator = AccelerateDecelerateInterpolator()
                addUpdateListener { view.scaleX = animatedValue as Float; view.scaleY = animatedValue as Float }
            }.start()

            if (listening) {
                view.animate().alpha(0.6f).setDuration(350).withEndAction {
                    if (isListening) view.animate().alpha(1f).setDuration(350).withEndAction { if (isListening) animateBubble(true) }.start()
                }.start()
            } else { view.animate().cancel(); view.alpha = 1f }
        }
    }

    private fun createBubbleDrawable() = android.graphics.drawable.GradientDrawable().apply {
        shape = android.graphics.drawable.GradientDrawable.OVAL
        colors = intArrayOf(0xFF6C5CE7.toInt(), 0xFF8E7CF3.toInt())
        cornerRadius = dpToPx(28).toFloat()
        setStroke(dpToPx(2), 0xFFFFFFFF.toInt())
    }

    private fun createSubtitleBackground() = android.graphics.drawable.GradientDrawable().apply {
        shape = android.graphics.drawable.GradientDrawable.RECTANGLE
        setColor(0xEE040811.toInt())
        cornerRadius = dpToPx(12).toFloat()
        setStroke(dpToPx(1), 0x6600F0FF.toInt())
    }

    private fun dpToPx(dp: Int) = (dp * resources.displayMetrics.density).toInt()
}
