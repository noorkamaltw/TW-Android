package m8.tw.noorkamal.tw.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.util.DisplayMetrics
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * AutoAgentService — AccessibilityService for full device control.
 *
 * Provides:
 * - Screen reading (root node)
 * - Action execution: click, type, scroll, swipe, tap-at-coordinates
 * - Global actions: back, home, recents, notifications
 * - Gesture-based tap fallback when ACTION_CLICK doesn't work
 */
class AutoAgentService : AccessibilityService() {

    companion object {
        private const val TAG = "AutoAgentService"

        @Volatile
        var instance: AutoAgentService? = null
            private set

        fun isRunning(): Boolean = instance != null
    }

    private var screenWidth = 1080
    private var screenHeight = 2400

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this

        // Get actual screen dimensions for gesture calculations
        try {
            val dm = resources.displayMetrics
            screenWidth = dm.widthPixels
            screenHeight = dm.heightPixels
        } catch (_: Exception) {}

        Log.d(TAG, "✅ AutoAgentService connected (${screenWidth}x${screenHeight})")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Events handled on-demand via getRootNode()
    }

    override fun onInterrupt() {
        Log.w(TAG, "AutoAgentService interrupted")
    }

    override fun onDestroy() {
        instance = null
        Log.d(TAG, "AutoAgentService destroyed")
        super.onDestroy()
    }

    // === Public API ===

    fun getRootNode(): AccessibilityNodeInfo? {
        return try {
            val active = rootInActiveWindow
            if (active != null && active.childCount > 0) return active

            // Fallback: check interactive windows (dialogs, popups, overlays, Termux/WebView)
            val allWindows = windows
            if (!allWindows.isNullOrEmpty()) {
                val focused = allWindows.firstOrNull { it.isFocused && it.root != null }?.root
                if (focused != null) return focused
                val activeApp = allWindows
                    .filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION && it.root != null }
                    .maxByOrNull { it.layer }
                    ?.root
                if (activeApp != null) return activeApp
            }
            active
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get root node", e)
            null
        }
    }

    /** Returns roots for all visible application/system windows (helps click dialog buttons & overlays). */
    fun getAllWindowRoots(): List<AccessibilityNodeInfo> {
        val result = mutableListOf<AccessibilityNodeInfo>()
        try {
            rootInActiveWindow?.let { result.add(it) }
            windows?.forEach { win ->
                val r = win.root ?: return@forEach
                if (result.none { it == r }) result.add(r)
            }
        } catch (e: Exception) {
            Log.w(TAG, "getAllWindowRoots failed: ${e.message}")
        }
        return result
    }

    fun getScreenWidth(): Int = screenWidth
    fun getScreenHeight(): Int = screenHeight

    /**
     * Click a node using multiple strategies:
     * 1. Direct ACTION_CLICK
     * 2. Walk up parents (up to 8 levels) to find clickable ancestor
     * 3. Verified gesture tap at node center coordinates (ultimate fallback)
     */
    fun clickNode(node: AccessibilityNodeInfo): Boolean {
        return try {
            // Strategy 1: Direct click
            if (node.isClickable) {
                val result = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                if (result) {
                    Log.d(TAG, "Click: direct ACTION_CLICK succeeded")
                    return true
                }
            }

            // Strategy 2: Walk up parents (Compose / React Native / WebView often wrap clickable ancestor deeper)
            var parent = node.parent
            var depth = 0
            while (parent != null && depth < 8) {
                if (parent.isClickable) {
                    val result = parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    if (result) {
                        Log.d(TAG, "Click: parent click succeeded (depth=$depth)")
                        return true
                    }
                }
                parent = parent.parent
                depth++
            }

            // Strategy 3: Gesture tap at center of node bounds (waits for completion callback)
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            if (bounds.width() > 0 && bounds.height() > 0) {
                val cx = bounds.centerX().toFloat()
                val cy = bounds.centerY().toFloat()
                Log.d(TAG, "Click: gesture tap at ($cx, $cy)")
                return tapAt(cx, cy)
            }

            Log.w(TAG, "Click failed: no clickable node or bounds")
            false
        } catch (e: Exception) {
            Log.e(TAG, "Click failed", e)
            false
        }
    }

    /**
     * Click at specific bounds (used when we have coordinates from UI tree).
     */
    fun clickAtBounds(bounds: Rect): Boolean {
        return try {
            val cx = bounds.centerX().toFloat()
            val cy = bounds.centerY().toFloat()
            tapAt(cx, cy)
        } catch (e: Exception) {
            Log.e(TAG, "clickAtBounds failed", e)
            false
        }
    }

    /**
     * Set text on an editable node.
     * First focuses the node, then sets text.
     */
    fun setTextOnNode(node: AccessibilityNodeInfo, text: String): Boolean {
        return try {
            // Focus the node first
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            Thread.sleep(150)

            // Clear existing text
            val clearArgs = android.os.Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, clearArgs)
            Thread.sleep(100)

            // Set new text
            val args = android.os.Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val setResult = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            setResult && node.text?.toString() == text
        } catch (e: Exception) {
            Log.e(TAG, "Set text failed", e)
            false
        }
    }

    /**
     * Scroll forward (down). Uses gesture swipe as fallback.
     */
    fun scrollForward(node: AccessibilityNodeInfo): Boolean {
        return try {
            // First try accessibility scroll
            if (node.isScrollable) {
                val result = node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                if (result) return true
            }

            // Walk up to find scrollable parent
            var parent = node.parent
            var depth = 0
            while (parent != null && depth < 5) {
                if (parent.isScrollable) {
                    val result = parent.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    if (result) return true
                }
                parent = parent.parent
                depth++
            }

            // Gesture swipe: middle of screen, swipe up (scroll down)
            val cx = screenWidth / 2f
            performGlobalSwipe(cx, screenHeight * 0.7f, cx, screenHeight * 0.3f, 400)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Scroll forward failed", e)
            false
        }
    }

    /**
     * Scroll backward (up). Uses gesture swipe as fallback.
     */
    fun scrollBackward(node: AccessibilityNodeInfo): Boolean {
        return try {
            if (node.isScrollable) {
                val result = node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
                if (result) return true
            }

            var parent = node.parent
            var depth = 0
            while (parent != null && depth < 5) {
                if (parent.isScrollable) {
                    val result = parent.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
                    if (result) return true
                }
                parent = parent.parent
                depth++
            }

            // Gesture swipe: swipe down (scroll up)
            val cx = screenWidth / 2f
            performGlobalSwipe(cx, screenHeight * 0.3f, cx, screenHeight * 0.7f, 400)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Scroll backward failed", e)
            false
        }
    }

    fun pressBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun pressHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
    fun openRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)
    fun openNotifications(): Boolean = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)

    /**
     * Perform a swipe gesture between two points.
     */
    fun performGlobalSwipe(
        startX: Float, startY: Float,
        endX: Float, endY: Float,
        durationMs: Long = 350
    ) {
        val path = Path().apply {
            moveTo(startX.coerceIn(0f, screenWidth.toFloat()), startY.coerceIn(0f, screenHeight.toFloat()))
            lineTo(endX.coerceIn(0f, screenWidth.toFloat()), endY.coerceIn(0f, screenHeight.toFloat()))
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                Log.d(TAG, "Swipe gesture completed")
            }
            override fun onCancelled(gestureDescription: GestureDescription?) {
                Log.w(TAG, "Swipe gesture cancelled")
            }
        }, null)
    }

    /**
     * Tap at specific screen coordinates and await gesture completion (when not on main thread).
     */
    fun tapAt(x: Float, y: Float): Boolean {
        val safeX = x.coerceIn(1f, screenWidth.toFloat() - 1)
        val safeY = y.coerceIn(1f, screenHeight.toFloat() - 1)
        val path = Path().apply { moveTo(safeX, safeY) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 100))
            .build()

        val canWait = android.os.Looper.myLooper() != android.os.Looper.getMainLooper()
        val latch = if (canWait) java.util.concurrent.CountDownLatch(1) else null
        val completed = java.util.concurrent.atomic.AtomicBoolean(false)

        val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                completed.set(true)
                Log.d(TAG, "Tap completed at ($safeX, $safeY)")
                latch?.countDown()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                Log.w(TAG, "Tap cancelled at ($safeX, $safeY)")
                latch?.countDown()
            }
        }, null)

        if (!dispatched) return false
        if (latch != null) {
            try {
                latch.await(600, java.util.concurrent.TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            return completed.get()
        }
        return true
    }

    /**
     * Long press at coordinates and await completion when off main thread.
     */
    fun longPressAt(x: Float, y: Float): Boolean {
        val safeX = x.coerceIn(1f, screenWidth.toFloat() - 1)
        val safeY = y.coerceIn(1f, screenHeight.toFloat() - 1)
        val path = Path().apply { moveTo(safeX, safeY) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 850))
            .build()

        val canWait = android.os.Looper.myLooper() != android.os.Looper.getMainLooper()
        val latch = if (canWait) java.util.concurrent.CountDownLatch(1) else null
        val completed = java.util.concurrent.atomic.AtomicBoolean(false)

        val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                completed.set(true)
                latch?.countDown()
            }
            override fun onCancelled(gestureDescription: GestureDescription?) {
                latch?.countDown()
            }
        }, null)
        if (!dispatched) return false
        if (latch != null) {
            try {
                latch.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            return completed.get()
        }
        return true
    }
}
