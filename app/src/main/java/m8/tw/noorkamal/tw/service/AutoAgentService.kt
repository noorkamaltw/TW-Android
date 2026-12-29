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
        refreshScreenMetrics()
        Log.d(TAG, "✅ AutoAgentService connected (${screenWidth}x${screenHeight})")
    }

    /**
     * Gets REAL physical screen dimensions (matching AccessibilityNodeInfo.getBoundsInScreen()).
     * Avoids vertical/horizontal tap offsets caused by edge-to-edge system bars or rotation.
     */
    private fun refreshScreenMetrics() {
        try {
            val wm = getSystemService(android.content.Context.WINDOW_SERVICE) as android.view.WindowManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val b = wm.currentWindowMetrics.bounds
                if (b.width() > 0 && b.height() > 0) {
                    screenWidth = b.width()
                    screenHeight = b.height()
                    return
                }
            }
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                screenWidth = dm.widthPixels
                screenHeight = dm.heightPixels
            }
        } catch (_: Exception) {
            try {
                val dm = resources.displayMetrics
                screenWidth = dm.widthPixels
                screenHeight = dm.heightPixels
            } catch (_: Exception) {}
        }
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

    fun getScreenWidth(): Int {
        refreshScreenMetrics()
        return screenWidth
    }

    fun getScreenHeight(): Int {
        refreshScreenMetrics()
        return screenHeight
    }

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
            if (!node.isFocused) {
                node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                Thread.sleep(25)
            }

            // Set text directly in a single atomic call (ACTION_SET_TEXT replaces existing content!)
            val args = android.os.Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            var setResult = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (!setResult) {
                // Fallback: click to focus then retry
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                Thread.sleep(40)
                setResult = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            }
            setResult
        } catch (e: Exception) {
            Log.e(TAG, "Set text failed", e)
            false
        }
    }

    /**
     * Checks whether a node looks like a VERTICALLY scrollable container
     * (prevents accidentally scrolling horizontal carousels/chips sideways!).
     */
    private fun isVerticallyScrollable(node: AccessibilityNodeInfo): Boolean {
        if (!node.isScrollable) return false
        val b = Rect()
        node.getBoundsInScreen(b)
        refreshScreenMetrics()
        val w = b.width()
        val h = b.height()
        if (w <= 0 || h <= 0) return false
        // Ignore short horizontal strips (tabs, filter chips, carousels)
        val tallEnough = h >= (screenHeight * 0.30f).toInt()
        val mostlyVertical = h >= (w * 0.65f).toInt()
        return tallEnough && mostlyVertical
    }

    /**
     * Scroll forward (down). ONLY uses vertically scrollable containers; otherwise clean vertical swipe.
     */
    fun scrollForward(node: AccessibilityNodeInfo): Boolean {
        return try {
            refreshScreenMetrics()
            // Prefer vertical finger swipe up for reliable, predictable downward scrolling
            val verticalTarget = findBestVerticalScrollable(node)
            if (verticalTarget != null) {
                val b = Rect()
                verticalTarget.getBoundsInScreen(b)
                val cx = b.centerX().toFloat().coerceIn(screenWidth * 0.15f, screenWidth * 0.85f)
                val startY = (b.bottom - b.height() * 0.22f).coerceIn(screenHeight * 0.20f, screenHeight * 0.82f)
                val endY = (b.top + b.height() * 0.22f).coerceIn(screenHeight * 0.15f, screenHeight * 0.78f)
                if (startY > endY + 120f) {
                    performGlobalSwipe(cx, startY, cx, endY, 220)
                    return true
                }
            }

            // Fallback: clean center-screen vertical swipe (finger moves UP = content scrolls DOWN)
            val cx = screenWidth / 2f
            performGlobalSwipe(cx, screenHeight * 0.74f, cx, screenHeight * 0.26f, 220)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Scroll forward failed", e)
            false
        }
    }

    /**
     * Scroll backward (up). ONLY uses vertically scrollable containers; otherwise clean vertical swipe.
     */
    fun scrollBackward(node: AccessibilityNodeInfo): Boolean {
        return try {
            refreshScreenMetrics()
            val verticalTarget = findBestVerticalScrollable(node)
            if (verticalTarget != null) {
                val b = Rect()
                verticalTarget.getBoundsInScreen(b)
                val cx = b.centerX().toFloat().coerceIn(screenWidth * 0.15f, screenWidth * 0.85f)
                val startY = (b.top + b.height() * 0.22f).coerceIn(screenHeight * 0.18f, screenHeight * 0.80f)
                val endY = (b.bottom - b.height() * 0.22f).coerceIn(screenHeight * 0.22f, screenHeight * 0.84f)
                if (endY > startY + 120f) {
                    performGlobalSwipe(cx, startY, cx, endY, 220)
                    return true
                }
            }

            // Fallback: clean center-screen vertical swipe (finger moves DOWN = content scrolls UP)
            val cx = screenWidth / 2f
            performGlobalSwipe(cx, screenHeight * 0.26f, cx, screenHeight * 0.74f, 220)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Scroll backward failed", e)
            false
        }
    }

    private fun findBestVerticalScrollable(start: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (isVerticallyScrollable(start)) return start
        var parent = start.parent
        var depth = 0
        while (parent != null && depth < 6) {
            if (isVerticallyScrollable(parent)) return parent
            parent = parent.parent
            depth++
        }
        return null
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
        durationMs: Long = 220
    ) {
        refreshScreenMetrics()
        val path = Path().apply {
            moveTo(startX.coerceIn(1f, screenWidth.toFloat() - 1), startY.coerceIn(1f, screenHeight.toFloat() - 1))
            lineTo(endX.coerceIn(1f, screenWidth.toFloat() - 1), endY.coerceIn(1f, screenHeight.toFloat() - 1))
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(100L, 1200L)))
            .build()
        val canWait = android.os.Looper.myLooper() != android.os.Looper.getMainLooper()
        val latch = if (canWait) java.util.concurrent.CountDownLatch(1) else null
        val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                Log.d(TAG, "Swipe gesture completed")
                latch?.countDown()
            }
            override fun onCancelled(gestureDescription: GestureDescription?) {
                Log.w(TAG, "Swipe gesture cancelled")
                latch?.countDown()
            }
        }, null)
        if (dispatched && latch != null) {
            try {
                latch.await(durationMs + 250L, java.util.concurrent.TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    /**
     * Tap at specific screen coordinates and await gesture completion (when not on main thread).
     */
    fun tapAt(x: Float, y: Float): Boolean {
        refreshScreenMetrics()
        val safeX = x.coerceIn(1f, screenWidth.toFloat() - 1)
        val safeY = y.coerceIn(1f, screenHeight.toFloat() - 1)
        val path = Path().apply { moveTo(safeX, safeY) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 45))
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
                latch.await(350, java.util.concurrent.TimeUnit.MILLISECONDS)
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
