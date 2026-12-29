package m8.tw.noorkamal.tw.agent

import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo

/**
 * UiTreeExtractor — Parses the current screen's AccessibilityNodeInfo tree
 * into a clean, simplified JSON array for the LLM.
 *
 * Now includes BOUNDS (x, y, w, h) for every node so the agent can use
 * gesture-based tap as a fallback when ACTION_CLICK fails.
 */
object UiTreeExtractor {

    private const val TAG = "UiTreeExtractor"
    private const val MAX_DEPTH = 22
    private const val MAX_NODES = 220  // Fast extraction + smaller JSON = much lower LLM latency

    // Types to skip even if they have content (purely decorative)
    private val SKIP_TYPES = setOf(
        "View", "FrameLayout", "LinearLayout", "RelativeLayout",
        "ConstraintLayout", "CardView", "CoordinatorLayout"
    )

    data class UiNode(
        val id: Int,
        val text: String,
        val contentDescription: String,
        val className: String,
        val clickable: Boolean,
        val editable: Boolean,
        val scrollable: Boolean,
        val checked: Boolean?,
        val focused: Boolean,
        val bounds: Rect,  // Screen bounds for gesture fallback
        val nodeInfo: AccessibilityNodeInfo
    )

    /**
     * Extract UI tree from root node into a list of UiNodes.
     */
    fun extractTree(root: AccessibilityNodeInfo?): List<UiNode> {
        if (root == null) return emptyList()

        val nodes = mutableListOf<UiNode>()
        var idCounter = 1

        fun traverse(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > MAX_DEPTH || nodes.size >= MAX_NODES) return

            // Skip invisible nodes
            if (!node.isVisibleToUser) return

            val text = node.text?.toString()?.trim() ?: ""
            val contentDesc = node.contentDescription?.toString()?.trim() ?: ""
            val className = node.className?.toString()?.substringAfterLast('.') ?: ""

            // Get screen bounds
            val bounds = Rect()
            node.getBoundsInScreen(bounds)

            // Skip nodes with zero-size bounds (layout containers)
            val hasSize = bounds.width() > 0 && bounds.height() > 0

            // Include node if it has text, is actionable, or is an important type
            val isActionable = node.isClickable || node.isEditable || node.isScrollable ||
                    node.isCheckable || node.isFocusable || node.isLongClickable
            val hasContent = text.isNotEmpty() || contentDesc.isNotEmpty()
            val isImportant = className in listOf(
                "Button", "EditText", "ImageButton", "TextView", "ImageView",
                "CheckBox", "RadioButton", "Switch", "ToggleButton",
                "Spinner", "SeekBar", "SearchView", "TabView", "RecyclerView",
                "ListView", "ScrollView", "ViewPager"
            )

            if (hasSize && (hasContent || isActionable || isImportant)) {
                // Skip decorative containers unless they are clickable/actionable
                val isDecorativeContainer = className in SKIP_TYPES && !isActionable && !hasContent
                if (!isDecorativeContainer) {
                nodes.add(
                    UiNode(
                        id = idCounter++,
                        text = text.take(80),
                        contentDescription = contentDesc.take(80),
                        className = className,
                        clickable = node.isClickable,
                        editable = node.isEditable,
                        scrollable = node.isScrollable,
                        checked = if (node.isCheckable) node.isChecked else null,
                        focused = node.isFocused,
                        bounds = bounds,
                        nodeInfo = node
                    )
                )
                }
            }

            // Traverse children
            for (i in 0 until node.childCount) {
                try {
                    val child = node.getChild(i)
                    if (child != null) {
                        traverse(child, depth + 1)
                    }
                } catch (_: Exception) {
                    // Skip stale nodes
                }
            }
        }

        try {
            traverse(root, 0)
        } catch (e: Exception) {
            Log.e(TAG, "Error extracting UI tree", e)
        }

        Log.d(TAG, "Extracted ${nodes.size} UI nodes")
        return nodes
    }

    /**
     * Ultra-compact JSON for LLM — minimizes token usage.
     * Short keys: i=id, t=text, d=desc, T=type, x=centerX, y=centerY
     * Only includes non-empty/non-default fields.
     * ~40-60% smaller than verbose JSON.
     */
    fun toJson(nodes: List<UiNode>): String {
        val sb = StringBuilder("[")
        var first = true
        for (node in nodes) {
            if (!first) sb.append(",")
            first = false

            sb.append("{\"i\":").append(node.id)

            val text = node.text.take(50)
            if (text.isNotEmpty()) sb.append(",\"t\":\"").append(escapeJson(text)).append("\"")

            val desc = node.contentDescription.take(50)
            if (desc.isNotEmpty()) sb.append(",\"d\":\"").append(escapeJson(desc)).append("\"")

            // Only include type if it's useful
            val shortType = when (node.className) {
                "Button" -> "B"
                "EditText" -> "E"
                "ImageButton" -> "IB"
                "TextView" -> "TV"
                "ImageView" -> "IV"
                "CheckBox" -> "CB"
                "Switch" -> "SW"
                "RecyclerView" -> "RV"
                else -> node.className.take(10)
            }
            sb.append(",\"T\":\"").append(shortType).append("\"")
            sb.append(",\"x\":").append(node.bounds.centerX())
            sb.append(",\"y\":").append(node.bounds.centerY())

            // Only actionable flags that are true
            if (node.clickable) sb.append(",\"c\":1")
            if (node.editable) sb.append(",\"e\":1")
            if (node.scrollable) sb.append(",\"s\":1")
            if (node.checked != null) sb.append(",\"ck\":").append(if (node.checked) 1 else 0)

            sb.append("}")
        }
        sb.append("]")
        return sb.toString()
    }

    private fun escapeJson(s: String): String {
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", "")
    }

    /**
     * Get a node by its assigned ID.
     */
    fun findNodeById(nodes: List<UiNode>, id: Int): UiNode? {
        return nodes.find { it.id == id }
    }

    /**
     * Extract UI tree from multiple window roots (active app + dialogs/overlays).
     */
    fun extractFromRoots(roots: List<AccessibilityNodeInfo>): List<UiNode> {
        val combined = mutableListOf<UiNode>()
        var nextId = 1
        for (root in roots) {
            val part = extractTree(root)
            for (n in part) {
                combined.add(n.copy(id = nextId++))
                if (combined.size >= MAX_NODES) return combined
            }
        }
        return combined
    }

    /**
     * Find a node by text content (fuzzy match).
     * Prefers exact matches, then best partial match (clickable > enabled > editable > concise label).
     */
    fun findNodeByText(nodes: List<UiNode>, text: String): UiNode? {
        val query = text.trim()
        if (query.isBlank()) return null

        val exact = nodes.filter {
            it.text.equals(query, true) ||
            it.contentDescription.equals(query, true)
        }

        if (exact.isNotEmpty()) {
            return exact.maxByOrNull { scoreNode(it, query) }
        }

        val partial = nodes.filter {
            it.text.contains(query, true) ||
            it.contentDescription.contains(query, true)
        }
        if (partial.isNotEmpty()) {
            return partial.maxByOrNull { scoreNode(it, query) }
        }

        // Token fallback: e.g. "Copy code" matches "Copy" button when label differs slightly
        val tokens = query.lowercase().split(Regex("\\s+")).filter { it.length >= 3 }
        if (tokens.isNotEmpty()) {
            val tokenMatches = nodes.filter { n ->
                val combined = "${n.text} ${n.contentDescription}".lowercase()
                tokens.all { combined.contains(it) }
            }
            if (tokenMatches.isNotEmpty()) {
                return tokenMatches.maxByOrNull { scoreNode(it, query) }
            }
        }

        return null
    }

    private fun scoreNode(n: UiNode, query: String): Int {
        val labelLen = n.text.ifEmpty { n.contentDescription }.length
        val closeness = (100 - kotlin.math.abs(labelLen - query.length)).coerceAtLeast(0)
        return (if (n.clickable) 200 else 0) +
            (if (n.nodeInfo.isEnabled) 80 else 0) +
            (if (n.editable) 40 else 0) +
            (if (n.bounds.width() > 0 && n.bounds.height() > 0) 20 else 0) +
            closeness
    }
}
