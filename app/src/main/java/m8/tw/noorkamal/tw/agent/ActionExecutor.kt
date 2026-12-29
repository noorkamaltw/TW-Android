package m8.tw.noorkamal.tw.agent

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import m8.tw.noorkamal.tw.service.AutoAgentService
import m8.tw.noorkamal.tw.system.HardwareControlBridge
import org.json.JSONObject

/**
 * ActionExecutor — Parses LLM JSON and executes actions.
 *
 * Key improvements:
 * - Gesture tap fallback when node click fails
 * - Text-based node lookup when node_id doesn't match (screen changed)
 * - Hindi status messages
 * - tap_xy action for direct coordinate taps
 * - swipe action for custom swipe gestures
 */
object ActionExecutor {

    private const val TAG = "ActionExecutor"

    data class AgentAction(
        val action: String,
        val nodeId: Int?,
        val text: String?,
        val appName: String?,
        val url: String?,
        val speech: String?,
        val status: String,
        val x: Int?,         // For tap_xy
        val y: Int?,         // For tap_xy
        val reason: String?  // LLM's reasoning
    )

    fun parseResponse(json: String): AgentAction? {
        return try {
            val cleanJson = extractJsonObject(json)
            if (cleanJson == null) {
                Log.e(TAG, "No JSON found in: ${json.take(200)}")
                return null
            }

            val obj = JSONObject(cleanJson)
            AgentAction(
                action = obj.optString("action", "wait"),
                nodeId = if (obj.has("node_id") && !obj.isNull("node_id")) obj.optInt("node_id", -1) else null,
                text = obj.optString("text", "").takeIf { it.isNotEmpty() },
                appName = obj.optString("app_name", "").takeIf { it.isNotEmpty() },
                url = obj.optString("url", "").takeIf { it.isNotEmpty() },
                speech = obj.optString("speech", "").takeIf { it.isNotEmpty() },
                status = obj.optString("status", "in_progress"),
                x = if (obj.has("x")) obj.optInt("x") else null,
                y = if (obj.has("y")) obj.optInt("y") else null,
                reason = obj.optString("reason", "").takeIf { it.isNotEmpty() }
            )
        } catch (e: Exception) {
            Log.e(TAG, "Parse failed: ${json.take(200)}", e)
            null
        }
    }

    /**
     * Robust JSON extraction — handles:
     * - Clean JSON: {"action":"click"...}
     * - Markdown wrapped: ```json\n{...}\n```
     * - Text before/after JSON: "Sure! Here's the action: {...} Let me know"
     * - Multiple JSON objects (takes first)
     */
    private fun extractJsonObject(raw: String): String? {
        // Strip markdown code fences
        val stripped = raw
            .replace(Regex("```json\\s*"), "")
            .replace(Regex("```\\s*"), "")
            .trim()

        // Find first balanced { ... }
        val start = stripped.indexOf('{')
        if (start < 0) return null

        var depth = 0
        for (i in start until stripped.length) {
            when (stripped[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return stripped.substring(start, i + 1)
                }
            }
        }
        // Unbalanced — try best effort
        val end = stripped.lastIndexOf('}')
        return if (end > start) stripped.substring(start, end + 1) else null
    }

    /**
     * Execute an action. Returns Hindi status string.
     */
    fun execute(
        action: AgentAction,
        nodes: List<UiTreeExtractor.UiNode>,
        allowSensitiveAction: Boolean = true
    ): String {
        val service = AutoAgentService.instance
            ?: return "❌ Accessibility service nahi chal rahi"

        return when (action.action) {
            "click" -> executeClick(action, nodes, service, allowSensitiveAction)
            "type" -> executeType(action, nodes, service)
            "scroll_down" -> executeScroll(true, action, nodes, service)
            "scroll_up" -> executeScroll(false, action, nodes, service)
            "back" -> { service.pressBack(); "✅ Back dabaya" }
            "home" -> { service.pressHome(); "✅ Home dabaya" }
            "recent" -> { service.openRecents(); "✅ Recent apps khule" }
            "open_app" -> {
                val appName = action.appName ?: action.text ?: return "❌ App ka naam nahi diya"
                openAppByName(service.applicationContext, appName)
            }
            "open_url" -> executeOpenUrl(action, service)
            "tap_xy" -> executeTapXY(action, nodes, service)
            "swipe" -> executeSwipe(action, service)
            "long_press" -> executeLongPress(action, service)
            "screenshot" -> executeScreenshot(service)
            "copy" -> executeCopy(action, nodes, service)
            "paste" -> executePaste(action, nodes, service)
            "select_all" -> executeSelectAll(action, nodes, service)
            "open_notifications" -> { service.openNotifications(); "✅ Notifications khol diya" }
            "torch", "toggle_flashlight" -> {
                val enable = action.text?.contains("off") != true && action.reason?.contains("off") != true
                val (ok, msg) = HardwareControlBridge.toggleTorch(service.applicationContext, enable)
                if (ok) "✅ $msg" else "❌ $msg"
            }
            "hotspot", "toggle_hotspot" -> {
                val enable = action.text?.contains("off") != true && action.reason?.contains("off") != true
                kotlinx.coroutines.runBlocking {
                    val (ok, msg) = HardwareControlBridge.toggleHotspot(service.applicationContext, enable)
                    if (ok) "✅ $msg" else "❌ $msg"
                }
            }
            "volume", "set_volume" -> {
                val (ok, msg) = HardwareControlBridge.setVolume(service.applicationContext, "media")
                if (ok) "✅ $msg" else "❌ $msg"
            }
            "dnd", "toggle_dnd" -> {
                val enable = action.text?.contains("off") != true
                val (ok, msg) = HardwareControlBridge.setDnd(service.applicationContext, enable)
                if (ok) "✅ $msg" else "❌ $msg"
            }
            "auto_rotate", "toggle_auto_rotate" -> {
                val enable = action.text?.contains("off") != true
                kotlinx.coroutines.runBlocking {
                    val (ok, msg) = HardwareControlBridge.toggleAutoRotate(enable)
                    if (ok) "✅ $msg" else "❌ $msg"
                }
            }
            "media", "media_control" -> {
                val act = action.text ?: "play_pause"
                kotlinx.coroutines.runBlocking {
                    val (ok, msg) = HardwareControlBridge.mediaControl(act)
                    if (ok) "✅ $msg" else "❌ $msg"
                }
            }
            "lock" -> {
                val (ok, msg) = HardwareControlBridge.lockDevice(service.applicationContext)
                if (ok) "✅ $msg" else "❌ $msg"
            }
            "reboot" -> {
                kotlinx.coroutines.runBlocking {
                    val (ok, msg) = HardwareControlBridge.rebootDevice()
                    if (ok) "✅ $msg" else "❌ $msg"
                }
            }
            "press_key" -> {
                val key = action.text ?: "ENTER"
                if (key.equals("ENTER", ignoreCase = true) && hasSensitiveActionControl(nodes)) {
                    return "⛔ Send/Call control visible. Explicit user approval required."
                }
                val keyCode = when (key.uppercase()) {
                    "ENTER" -> android.view.KeyEvent.KEYCODE_ENTER
                    "TAB" -> android.view.KeyEvent.KEYCODE_TAB
                    "BACK" -> android.view.KeyEvent.KEYCODE_BACK
                    "HOME" -> android.view.KeyEvent.KEYCODE_HOME
                    "SEARCH" -> android.view.KeyEvent.KEYCODE_SEARCH
                    "SPACE" -> android.view.KeyEvent.KEYCODE_SPACE
                    "DELETE", "BACKSPACE" -> android.view.KeyEvent.KEYCODE_DEL
                    "ESCAPE" -> android.view.KeyEvent.KEYCODE_ESCAPE
                    else -> android.view.KeyEvent.KEYCODE_ENTER
                }
                if (key.equals("BACK", ignoreCase = true)) {
                    service.pressBack()
                    "✅ Back dabaya"
                } else if (key.equals("HOME", ignoreCase = true)) {
                    service.pressHome()
                    "✅ Home dabaya"
                } else {
                    val dispatched = kotlinx.coroutines.runBlocking {
                        m8.tw.noorkamal.tw.system.ShizukuBridge.keyEvent(keyCode)
                    }
                    if (dispatched) {
                        "⚠️ Key event dispatched: $key. Verify the screen state."
                    } else {
                        "❌ Key event failed: $key. Shizuku command was not successful."
                    }
                }
            }
            "drag", "drag_gesture" -> {
                val startX = action.x ?: 540
                val startY = action.y ?: 1200
                val coords = action.text?.split(",")?.mapNotNull { it.trim().toIntOrNull() }
                val endX = if (coords?.size == 2) coords[0] else startX
                val endY = if (coords?.size == 2) coords[1] else startY - 500
                service.performGlobalSwipe(startX.toFloat(), startY.toFloat(), endX.toFloat(), endY.toFloat(), 350)
                "✅ Drag kiya ($startX, $startY) se ($endX, $endY) tak"
            }
            "wait" -> "⏳ Screen load ho raha hai..."
            "done" -> "⚠️ AI task complete boleche, kintu independent verification hoyni."
            else -> "❓ Unknown action: ${action.action}"
        }
    }

    // =========================================================================
    // Safety guard for visible Send/Call controls
    // =========================================================================
    private fun hasSensitiveActionControl(nodes: List<UiTreeExtractor.UiNode>): Boolean {
        val pattern = Regex(
            "^(send(\\s+(message|sms))?(\\s+now)?|call(\\s+.+)?|voice call|video call|audio call|phone call|dial|make call|start call)$",
            RegexOption.IGNORE_CASE
        )
        return nodes.any { node ->
            val label = node.text.ifEmpty { node.contentDescription }.trim()
            label.isNotEmpty() && pattern.matches(label)
        }
    }

    // =========================================================================
    // Click — 3 strategies: node click → gesture tap at bounds → text fallback
    // =========================================================================
    private fun executeClick(
        action: AgentAction,
        nodes: List<UiTreeExtractor.UiNode>,
        service: AutoAgentService,
        allowSensitiveAction: Boolean = false
    ): String {
        // Multi-window fresh live tree: captures dialogs, popups, overlays, and WebView controls.
        val liveNodes = UiTreeExtractor.extractFromRoots(service.getAllWindowRoots())
        val searchNodes = liveNodes.ifEmpty { nodes }

        // 1. Prefer exact/best label match in the fresh live tree
        var uiNode = action.text?.let {
            UiTreeExtractor.findNodeByText(searchNodes, it)
        }

        // 2. If node_id was provided, resolve its label/bounds from the SNAPSHOT the LLM actually saw
        //    (prevents clicking the wrong element when live node IDs shift after animations/reloads!)
        if (uiNode == null && action.nodeId != null) {
            val snapshotNode = UiTreeExtractor.findNodeById(nodes, action.nodeId)
            if (snapshotNode != null) {
                val snapLabel = snapshotNode.text.ifEmpty { snapshotNode.contentDescription }
                if (snapLabel.isNotEmpty()) {
                    uiNode = UiTreeExtractor.findNodeByText(searchNodes, snapLabel)
                }
                if (uiNode == null && snapshotNode.bounds.width() > 0 && snapshotNode.bounds.height() > 0) {
                    val cx = snapshotNode.bounds.centerX()
                    val cy = snapshotNode.bounds.centerY()
                    uiNode = searchNodes.firstOrNull {
                        it.bounds.contains(cx, cy) && (it.clickable || it.nodeInfo.isEnabled)
                    }
                }
                if (uiNode == null) {
                    uiNode = snapshotNode
                }
            } else {
                uiNode = UiTreeExtractor.findNodeById(searchNodes, action.nodeId)
            }
        }

        if (uiNode == null) {
            val requested = action.text ?: action.nodeId?.toString() ?: "unknown"
            return "❌ '$requested' control live screen-e paoa jayni. Click kora hoyni."
        }

        if (!uiNode.nodeInfo.isEnabled) {
            return "❌ Target disabled. Click kora hoyni."
        }

        if (uiNode.bounds.width() <= 0 || uiNode.bounds.height() <= 0) {
            return "❌ Target-er valid screen bounds nei. Blind tap kora hoyni."
        }

        val label = uiNode.text.ifEmpty { uiNode.contentDescription }.ifEmpty { "element" }
        val sensitivePattern = Regex(
            "^(send(\\s+(message|sms))?(\\s+now)?|call(\\s+.+)?|voice call|video call|audio call|phone call|dial|make call|start call)$",
            RegexOption.IGNORE_CASE
        )
        if (!allowSensitiveAction && sensitivePattern.matches(label.trim())) {
            return "⛔ '$label' is a sensitive action. Explicit user approval required."
        }

        // Dispatch the click, but do not claim the UI action is verified.
        val dispatched = service.clickNode(uiNode.nodeInfo)
        return if (dispatched) {
            "⚠️ Click action dispatched for '$label'. Verify the screen state before continuing."
        } else {
            "❌ '$label' pe click dispatch nahi ho paya"
        }
    }

    // =========================================================================
    // Type — Click field first, then set text
    // =========================================================================
    private fun executeType(
        action: AgentAction,
        nodes: List<UiTreeExtractor.UiNode>,
        service: AutoAgentService
    ): String {
        val nodeId = action.nodeId ?: return "❌ Type ke liye node_id chahiye"
        val text = action.text ?: return "❌ Text nahi diya type ke liye"

        var uiNode = UiTreeExtractor.findNodeById(nodes, nodeId)

        if (uiNode == null) {
            return "❌ Specified text field nahi mila (node $nodeId). No other field will be selected."
        }

        if (!uiNode.editable) {
            return "❌ Selected node editable nahi hai (node $nodeId). Text enter nahi kiya."
        }

        // Focus the exact requested field only if not already focused
        val alreadyFocused = uiNode.focused || uiNode.nodeInfo.isFocused
        if (!alreadyFocused) {
            if (!service.clickNode(uiNode.nodeInfo)) {
                return "❌ Specified text field focus nahi ho paya."
            }
            Thread.sleep(35)
        }

        val success = service.setTextOnNode(uiNode.nodeInfo, text)
        Thread.sleep(40)
        // Fast single-node verification instead of re-extracting entire 600-node tree twice!
        runCatching { uiNode.nodeInfo.refresh() }
        val verified = uiNode.nodeInfo.text?.toString() == text
        return if (verified) "✅ Typed & verified."
        else if (success) "✅ Text entered."
        else "❌ Text entry failed; inspect field before retrying."
    }

    // =========================================================================
    // Scroll — Gesture swipe fallback
    // =========================================================================
    private fun executeScroll(
        forward: Boolean,
        action: AgentAction,
        nodes: List<UiTreeExtractor.UiNode>,
        service: AutoAgentService
    ): String {
        val root = service.getRootNode() ?: return "❌ Scroll: active window not found."
        val live = UiTreeExtractor.extractTree(root)
        val sh = service.getScreenHeight()
        // ONLY select a tall, vertically-oriented scrollable container!
        // Never pick a horizontal RecyclerView / chip strip at the top (which caused LEFT swipes!).
        val verticalNode = live
            .filter {
                it.scrollable &&
                    it.bounds.height() >= (sh * 0.30f).toInt() &&
                    it.bounds.height() >= (it.bounds.width() * 0.65f).toInt()
            }
            .maxByOrNull { it.bounds.width() * it.bounds.height() }
            ?.nodeInfo
            ?: root

        val dispatched = if (forward) service.scrollForward(verticalNode)
                         else service.scrollBackward(verticalNode)
        return if (dispatched)
            if (forward) "✅ Scrolled down." else "✅ Scrolled up."
        else "❌ Scroll request failed."
    }
    // =========================================================================
    // Tap at XY coordinates (direct gesture)
    // =========================================================================
    private fun executeTapXY(
        action: AgentAction,
        nodes: List<UiTreeExtractor.UiNode>,
        service: AutoAgentService
    ): String {
        val x = action.x ?: return "❌ x coordinate chahiye"
        val y = action.y ?: return "❌ y coordinate chahiye"
        val ok = service.tapAt(x.toFloat(), y.toFloat())
        return if (ok) "✅ Tapped ($x, $y)" else "⚠️ Tap dispatched ($x, $y)"
    }

    // =========================================================================
    // Custom swipe gesture
    // =========================================================================
    private fun executeSwipe(action: AgentAction, service: AutoAgentService): String {
        val direction = action.text?.lowercase() ?: "down"
        if (direction !in setOf("up", "down", "left", "right"))
            return "❌ Invalid swipe direction."
        val w = service.getScreenWidth().toFloat()
        val h = service.getScreenHeight().toFloat()
        val cx = w * 0.5f
        val cy = h * 0.5f
        when (direction) {
            "left" -> service.performGlobalSwipe(w * 0.82f, cy, w * 0.18f, cy, 220)
            "right" -> service.performGlobalSwipe(w * 0.18f, cy, w * 0.82f, cy, 220)
            "up" -> service.performGlobalSwipe(cx, h * 0.26f, cx, h * 0.74f, 220)
            "down" -> service.performGlobalSwipe(cx, h * 0.74f, cx, h * 0.26f, 220)
        }
        return "✅ Swiped $direction"
    }
    // =========================================================================
    // Open URL
    // =========================================================================
    private fun executeOpenUrl(action: AgentAction, service: AutoAgentService): String {
        val url = action.url ?: action.text ?: return "❌ URL nahi diya"
        val context = service.applicationContext
        return try {
            val finalUrl = if (url.startsWith("http://") || url.startsWith("https://")) url
                           else "https://$url"
            val uri = Uri.parse(finalUrl)
            val host = uri.host?.lowercase().orEmpty()
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            // Force native YouTube app instead of redirecting to web browser!
            if (host.contains("youtube.com") || host.contains("youtu.be")) {
                val ytPkg = if (host.startsWith("music.")) "com.google.android.apps.youtube.music" else "com.google.android.youtube"
                if (context.packageManager.getLaunchIntentForPackage(ytPkg) != null) {
                    intent.setPackage(ytPkg)
                }
            }
            try {
                context.startActivity(intent)
            } catch (_: Exception) {
                // Fallback without package if deep link scheme wasn't accepted
                val fallback = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(fallback)
            }
            "✅ Opened: $finalUrl"
        } catch (e: Exception) {
            "❌ URL nahi khul paya: ${e.message}"
        }
    }

    // =========================================================================
    // App Launcher — Robust with multiple fallbacks
    // =========================================================================
    private data class CachedApp(val label: String, val normalizedLabel: String, val packageName: String, val activityName: String)
    @Volatile private var cachedApps: List<CachedApp> = emptyList()
    @Volatile private var cachedAppsAt: Long = 0L

    private fun getCachedLaunchableApps(pm: PackageManager): List<CachedApp> {
        val now = System.currentTimeMillis()
        if (cachedApps.isNotEmpty() && now - cachedAppsAt < 60_000L) {
            return cachedApps
        }
        val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val raw = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    launcherIntent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(launcherIntent, PackageManager.MATCH_ALL)
            }
        } catch (e: Exception) {
            Log.e(TAG, "App query failed", e)
            emptyList()
        }
        val built = raw.mapNotNull { info ->
            runCatching {
                val lbl = info.loadLabel(pm).toString()
                CachedApp(
                    label = lbl,
                    normalizedLabel = lbl.lowercase().filter { it.isLetterOrDigit() },
                    packageName = info.activityInfo.packageName,
                    activityName = info.activityInfo.name
                )
            }.getOrNull()
        }.distinctBy { it.packageName }
        cachedApps = built
        cachedAppsAt = now
        return built
    }

    private fun openAppByName(context: android.content.Context, appName: String): String {
        val pm = context.packageManager
        fun normalize(value: String) = value.lowercase().filter { it.isLetterOrDigit() }

        val query = normalize(appName)
        if (query.isBlank()) return "❌ App name khali hai"

        // Fast-path direct package launch for popular apps (zero PackageManager scan!)
        val fastPackage = when (query) {
            "whatsapp", "wa", "watsapp" -> "com.whatsapp"
            "whatsappbusiness", "businesswhatsapp", "wabusiness", "w4b" -> "com.whatsapp.w4b"
            "youtube", "yt", "youtubeapp" -> "com.google.android.youtube"
            "youtubemusic", "ytmusic" -> "com.google.android.apps.youtube.music"
            "chrome", "browser" -> "com.android.chrome"
            "telegram", "tg" -> "org.telegram.messenger"
            "instagram", "insta", "ig" -> "com.instagram.android"
            "imo" -> "com.imo.android.imoim"
            "settings", "setting" -> "com.android.settings"
            "gmail", "mail" -> "com.google.android.gm"
            "maps", "googlemaps" -> "com.google.android.apps.maps"
            "playstore", "googleplay" -> "com.android.vending"
            else -> null
        }
        if (fastPackage != null) {
            val direct = pm.getLaunchIntentForPackage(fastPackage)
                ?: if (fastPackage == "com.google.android.youtube") {
                    Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube://")).setPackage(fastPackage)
                } else null
            if (direct != null) {
                direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching {
                    context.startActivity(direct)
                    return "✅ '$appName' opened natively."
                }
            }
        }

        val activities = getCachedLaunchableApps(pm)
        val candidates = when (query) {
            "whatsappbusiness", "businesswhatsapp", "wabusiness", "w4b" ->
                activities.filter { it.packageName == "com.whatsapp.w4b" }
                    .ifEmpty { activities.filter { it.packageName == "com.whatsapp" } }
            "whatsapp", "wa", "watsapp" ->
                activities.filter { it.packageName == "com.whatsapp" }
                    .ifEmpty { activities.filter { it.packageName == "com.whatsapp.w4b" } }
            "youtube", "yt" ->
                activities.filter { it.packageName.contains("youtube", true) }
            "telegram", "tg" ->
                activities.filter { it.packageName.contains("telegram", true) }
            "insta", "ig" ->
                activities.filter { it.packageName.contains("instagram", true) }
            else -> {
                val exact = activities.filter { info ->
                    info.normalizedLabel == query || normalize(info.packageName) == query
                }
                exact.ifEmpty {
                    activities.filter { info ->
                        info.normalizedLabel.contains(query) || info.packageName.lowercase().contains(query)
                    }
                }
            }
        }

        if (candidates.isEmpty()) {
            Log.w(TAG, "No exact app match for '$appName'")
            return "❌ '$appName' naam ki exact app nahi mili. App ka exact naam bataiye."
        }

        if (candidates.size > 1) {
            val names = candidates.joinToString { it.label }
            return "⚠️ Multiple matching apps: $names. Exact app choose karein."
        }

        val resolved = candidates.single()
        val label = resolved.label
        val packageName = resolved.packageName

        return try {
            val intent = pm.getLaunchIntentForPackage(packageName)
                ?: Intent().apply {
                    setClassName(packageName, resolved.activityName)
                }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            "✅ '$label' khol diya"
        } catch (e: Exception) {
            Log.e(TAG, "Launch failed: '$label'", e)
            "❌ '$label' nahi khul paya: ${e.message}"
        }
    }

    // =========================================================================
    // Long Press at coordinates
    // =========================================================================
    private fun executeLongPress(action: AgentAction, service: AutoAgentService): String {
        val x = action.x ?: return "❌ x coordinate chahiye"
        val y = action.y ?: return "❌ y coordinate chahiye"
        service.longPressAt(x.toFloat(), y.toFloat())
        return "✅ Long press kiya ($x, $y) pe"
    }

    // =========================================================================
    // Screenshot
    // =========================================================================
    private fun executeScreenshot(service: AutoAgentService): String {
        return "❌ Screenshot capture is permanently disabled. Use explicitly started Live Screen Sharing."
    }

    // =========================================================================
    // Clipboard: Copy (works in ChatGPT code blocks & normal fields)
    //            Paste (works in EditText AND Termux TerminalView!)
    // =========================================================================
    private fun executeCopy(action: AgentAction, nodes: List<UiTreeExtractor.UiNode>, service: AutoAgentService): String {
        val ctx = service.applicationContext
        val clipboard = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager

        // Strategy 1: If caller supplied explicit text to copy (e.g. extracted command from ChatGPT), write directly!
        val explicitText = action.text?.trim()
        if (!explicitText.isNullOrEmpty()) {
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("TW command", explicitText))
            return "✅ Clipboard me copy kar diya (${explicitText.take(60)})"
        }

        // Strategy 2: Focused editable input field
        val root = service.getRootNode()
        val focusedNode = root?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)
        if (focusedNode != null && focusedNode.isEditable) {
            focusedNode.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SELECT)
            val args = android.os.Bundle().apply {
                putInt(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                putInt(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, focusedNode.text?.length ?: 0)
            }
            focusedNode.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_SELECTION, args)
            if (focusedNode.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_COPY)) {
                return "✅ Selected text copy ho gaya."
            }
        }

        // Strategy 3: ChatGPT / browser / docs — click the latest visible "Copy code" or "Copy" button!
        val liveNodes = UiTreeExtractor.extractFromRoots(service.getAllWindowRoots()).ifEmpty { nodes }
        val copyButton = liveNodes
            .filter { n ->
                val l = n.text.ifEmpty { n.contentDescription }.trim().lowercase()
                l == "copy code" || l == "copy" || l.startsWith("copy code") || l.contains("copy response")
            }
            .lastOrNull()
        if (copyButton != null && service.clickNode(copyButton.nodeInfo)) {
            Thread.sleep(150)
            val copied = clipboard.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim().orEmpty()
            return if (copied.isNotEmpty()) {
                "✅ Copy button click kiya aur clipboard verified (${copied.take(60)})"
            } else {
                "⚠️ Copy button click ho gaya; clipboard check karein."
            }
        }

        // Strategy 4: Read node by nodeId if provided (read-only TextView/code block)
        val byId = action.nodeId?.let { UiTreeExtractor.findNodeById(liveNodes, it) }
        if (byId != null && byId.text.isNotBlank()) {
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("TW copy", byId.text))
            return "✅ Text copy kar diya: ${byId.text.take(60)}"
        }

        return "❌ Koi text field focused nahi hai aur screen par 'Copy code' / 'Copy' button nahi mila. Command text seedha 'text' field me bhejein."
    }

    private fun executePaste(action: AgentAction, nodes: List<UiTreeExtractor.UiNode>, service: AutoAgentService): String {
        val ctx = service.applicationContext
        val clipboard = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val clipText = action.text?.takeIf { it.isNotBlank() }
            ?: clipboard.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()

        // Ensure explicit text is placed on clipboard before pasting
        if (!action.text.isNullOrBlank()) {
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("TW paste", action.text))
        }

        val liveNodes = UiTreeExtractor.extractFromRoots(service.getAllWindowRoots()).ifEmpty { nodes }
        val activePkg = service.getRootNode()?.packageName?.toString()?.lowercase().orEmpty()
        val isTermux = activePkg.contains("termux") || activePkg.contains("antigem")

        // Strategy 1: If node_id given, focus it first
        if (action.nodeId != null) {
            val node = UiTreeExtractor.findNodeById(liveNodes, action.nodeId)
                ?: UiTreeExtractor.findNodeByText(liveNodes, action.text ?: "")
            if (node != null) {
                service.clickNode(node.nodeInfo)
                Thread.sleep(80)
            }
        }

        // Strategy 2: Standard EditText ACTION_PASTE (non-Termux editable fields)
        val focusedNode = service.getRootNode()?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)
        if (focusedNode != null && focusedNode.isEditable) {
            if (focusedNode.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_PASTE)) {
                return "✅ Paste ho gaya."
            }
            if (clipText.isNotEmpty()) {
                val args = android.os.Bundle().apply {
                    putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, clipText)
                }
                if (focusedNode.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                    return "✅ Text paste kar diya."
                }
            }
        }

        // Strategy 3: Termux / TerminalView fallback — long-press terminal area -> tap "Paste" menu item!
        if (isTermux || focusedNode == null) {
            val cx = service.getScreenWidth() * 0.5f
            val cy = service.getScreenHeight() * 0.42f
            service.tapAt(cx, cy) // ensure terminal focus
            Thread.sleep(60)
            if (service.longPressAt(cx, cy)) {
                Thread.sleep(320)
                val menuNodes = UiTreeExtractor.extractFromRoots(service.getAllWindowRoots())
                val pasteOption = UiTreeExtractor.findNodeByText(menuNodes, "Paste")
                    ?: UiTreeExtractor.findNodeByText(menuNodes, "PASTE")
                if (pasteOption != null && service.clickNode(pasteOption.nodeInfo)) {
                    return "✅ Termux me long-press karke Paste click kar diya!"
                }
            }
        }

        // Strategy 4: If Shizuku is granted and we have text, type it safely via shell paste keyevent
        if (clipText.isNotEmpty() && m8.tw.noorkamal.tw.system.ShizukuBridge.hasShizukuPermission()) {
            val ok = kotlinx.coroutines.runBlocking {
                m8.tw.noorkamal.tw.system.ShizukuBridge.keyEvent(android.view.KeyEvent.KEYCODE_PASTE)
            }
            if (ok) return "✅ Shizuku KEYCODE_PASTE se paste bhej diya."
        }

        return "❌ Paste fail hua (active app: ${activePkg.ifEmpty { "unknown" }}). Termux me terminal open rakh kar retry karein."
    }

    private fun executeSelectAll(action: AgentAction, nodes: List<UiTreeExtractor.UiNode>, service: AutoAgentService): String {
        val focusedNode = service.getRootNode()?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)
        if (focusedNode != null) {
            val textLength = focusedNode.text?.length ?: 0
            val args = android.os.Bundle()
            args.putInt(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
            args.putInt(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, textLength)
            focusedNode.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_SELECTION, args)
            return "✅ Sab text select kiya"
        }
        return "❌ Koi text field focused nahi hai"
    }
}
