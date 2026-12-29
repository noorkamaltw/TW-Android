package m8.tw.noorkamal.tw.task

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Persistent log for TW activity notes & check results:
 * - Whether a message/call was actually sent or failed
 * - Play Store app update checks
 * - New email checks
 * - Any verification result TW reports back to the user
 */
object TwActivityLog {

    private const val PREFS = "tw_activity_notes"
    private const val KEY_ITEMS = "notes_json"
    private const val MAX_ITEMS = 60

    data class NoteItem(
        val category: String,   // e.g. "Message", "Play Store", "Email", "Call", "Task", "Check"
        val detail: String,
        val timestamp: Long
    ) {
        fun formattedTime(): String =
            SimpleDateFormat("dd/MM hh:mm a", Locale.ENGLISH).format(Date(timestamp))
    }

    @Synchronized
    fun add(context: Context, category: String, detail: String) {
        val cleanDetail = detail.trim()
        if (cleanDetail.isBlank()) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val existing = runCatching { JSONArray(prefs.getString(KEY_ITEMS, "[]")) }.getOrDefault(JSONArray())
        val next = JSONArray()
        next.put(
            JSONObject()
                .put("category", category.trim().ifBlank { "Note" })
                .put("detail", cleanDetail.take(500))
                .put("ts", System.currentTimeMillis())
        )
        for (i in 0 until minOf(existing.length(), MAX_ITEMS - 1)) {
            next.put(existing.getJSONObject(i))
        }
        prefs.edit().putString(KEY_ITEMS, next.toString()).apply()
    }

    fun list(context: Context): List<NoteItem> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val arr = runCatching { JSONArray(prefs.getString(KEY_ITEMS, "[]")) }.getOrDefault(JSONArray())
        val out = mutableListOf<NoteItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                NoteItem(
                    category = o.optString("category", "Note"),
                    detail = o.optString("detail", ""),
                    timestamp = o.optLong("ts", 0L)
                )
            )
        }
        return out
    }

    fun clear(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_ITEMS, "[]").apply()
    }
}
