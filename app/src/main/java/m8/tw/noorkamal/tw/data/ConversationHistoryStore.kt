package m8.tw.noorkamal.tw.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * ConversationHistoryStore — Persists full conversation turns, action summaries,
 * timestamps, and context details offline in a local SQLite database.
 *
 * Enables TW to:
 * 1. Remember conversation context across restarts & reconnections.
 * 2. Log timestamps, user requests, assistant replies, and completed actions.
 * 3. Provide concise conversational memory to inject into new live sessions.
 */
class ConversationHistoryStore(context: Context) {

    companion object {
        private const val TAG = "ConversationHistory"
        private const val DB_NAME = "tw_history.db"
        private const val DB_VERSION = 2

        private const val TABLE_CONVERSATIONS = "conversations"
        private const val TABLE_TASKS = "scheduled_tasks"
        private const val COL_ID = "id"
        private const val COL_SESSION_ID = "session_id"
        private const val COL_TIMESTAMP = "timestamp"
        private const val COL_FORMATTED_TIME = "formatted_time"
        private const val COL_SPEAKER = "speaker" // "user", "tw", "system"
        private const val COL_TEXT = "text"
        private const val COL_ACTION_TYPE = "action_type" // e.g. "open_app", "task_done"
        private const val COL_ACTION_SUMMARY = "action_summary"

        @Volatile
        private var instance: ConversationHistoryStore? = null

        fun getInstance(context: Context): ConversationHistoryStore {
            return instance ?: synchronized(this) {
                instance ?: ConversationHistoryStore(context.applicationContext).also { instance = it }
            }
        }
    }

    private val dbHelper = DatabaseHelper(context)
    private val timeFormat = SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault())

    data class MessageEntry(
        val id: Long,
        val sessionId: String,
        val timestamp: Long,
        val formattedTime: String,
        val speaker: String,
        val text: String,
        val actionType: String?,
        val actionSummary: String?
    )

    data class TaskEntry(
        val id: String,
        val createdAt: Long,
        val scheduledAt: Long?,
        val date: String,
        val time: String,
        val platform: String,
        val details: String,
        val status: String
    )

    private class DatabaseHelper(context: Context) :
        SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

        override fun onCreate(db: SQLiteDatabase) {
            val createQuery = """
                CREATE TABLE $TABLE_CONVERSATIONS (
                    $COL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                    $COL_SESSION_ID TEXT NOT NULL,
                    $COL_TIMESTAMP INTEGER NOT NULL,
                    $COL_FORMATTED_TIME TEXT NOT NULL,
                    $COL_SPEAKER TEXT NOT NULL,
                    $COL_TEXT TEXT NOT NULL,
                    $COL_ACTION_TYPE TEXT,
                    $COL_ACTION_SUMMARY TEXT
                )
            """.trimIndent()
            db.execSQL(createQuery)
            db.execSQL("CREATE INDEX idx_session ON $TABLE_CONVERSATIONS ($COL_SESSION_ID)")
            db.execSQL("CREATE INDEX idx_timestamp ON $TABLE_CONVERSATIONS ($COL_TIMESTAMP)")
            createTasksTable(db)
        }

        private fun createTasksTable(db: SQLiteDatabase) {
            db.execSQL("""
                CREATE TABLE IF NOT EXISTS $TABLE_TASKS (
                    id TEXT PRIMARY KEY NOT NULL,
                    created_at INTEGER NOT NULL,
                    scheduled_at INTEGER,
                    task_date TEXT NOT NULL,
                    task_time TEXT NOT NULL,
                    platform TEXT NOT NULL,
                    details TEXT NOT NULL,
                    status TEXT NOT NULL
                )
            """.trimIndent())
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS idx_task_schedule " +
                    "ON $TABLE_TASKS (status, scheduled_at)"
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) createTasksTable(db)
        }
    }

    /**
     * Save a user speech turn into the offline database.
     */
    fun saveUserMessage(sessionId: String, text: String) {
        if (text.isBlank()) return
        saveEntry(sessionId, "user", text, null, null)
    }

    /**
     * Save an assistant response turn into the offline database.
     */
    fun saveAssistantMessage(sessionId: String, text: String) {
        if (text.isBlank()) return
        saveEntry(sessionId, "tw", text, null, null)
    }

    /**
     * Save a completed task action into the offline database.
     */
    fun saveAction(sessionId: String, actionType: String, actionSummary: String) {
        saveEntry(sessionId, "action", actionSummary, actionType, actionSummary)
    }

    private fun saveEntry(
        sessionId: String,
        speaker: String,
        text: String,
        actionType: String?,
        actionSummary: String?
    ) {
        try {
            val db = dbHelper.writableDatabase
            val now = System.currentTimeMillis()
            val formatted = timeFormat.format(Date(now))

            val values = ContentValues().apply {
                put(COL_SESSION_ID, sessionId)
                put(COL_TIMESTAMP, now)
                put(COL_FORMATTED_TIME, formatted)
                put(COL_SPEAKER, speaker)
                put(COL_TEXT, text)
                put(COL_ACTION_TYPE, actionType)
                put(COL_ACTION_SUMMARY, actionSummary)
            }

            db.insert(TABLE_CONVERSATIONS, null, values)
            Log.d(TAG, "[$speaker] Saved to offline history: ${text.take(60)}")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save message to history", e)
        }
    }

    /**
     * Generates a clean conversational context summary from the last N interactions.
     * This context is injected into new live sessions so TW remembers past discussions.
     */
    fun getRecentContextForLivePrompt(maxTurns: Int = 8): String {
        val entries = getRecentMessages(maxTurns)
        if (entries.isEmpty()) return ""

        val sb = StringBuilder()
        for (entry in entries) {
            when (entry.speaker) {
                "user" -> sb.append("[${entry.formattedTime}] User: ${entry.text}\n")
                "tw" -> sb.append("[${entry.formattedTime}] TW: ${entry.text}\n")
                "action" -> sb.append("[${entry.formattedTime}] Action Completed: ${entry.actionSummary}\n")
            }
        }
        return sb.toString().trim()
    }

    /**
     * Retrieves the latest N messages ordered chronologically.
     */
    fun getRecentMessages(limit: Int = 20): List<MessageEntry> {
        val list = mutableListOf<MessageEntry>()
        try {
            val db = dbHelper.readableDatabase
            val cursor = db.query(
                TABLE_CONVERSATIONS,
                null,
                null,
                null,
                null,
                null,
                "$COL_TIMESTAMP DESC",
                limit.toString()
            )

            cursor.use {
                while (it.moveToNext()) {
                    list.add(
                        MessageEntry(
                            id = it.getLong(it.getColumnIndexOrThrow(COL_ID)),
                            sessionId = it.getString(it.getColumnIndexOrThrow(COL_SESSION_ID)),
                            timestamp = it.getLong(it.getColumnIndexOrThrow(COL_TIMESTAMP)),
                            formattedTime = it.getString(it.getColumnIndexOrThrow(COL_FORMATTED_TIME)),
                            speaker = it.getString(it.getColumnIndexOrThrow(COL_SPEAKER)),
                            text = it.getString(it.getColumnIndexOrThrow(COL_TEXT)),
                            actionType = it.getString(it.getColumnIndexOrThrow(COL_ACTION_TYPE)),
                            actionSummary = it.getString(it.getColumnIndexOrThrow(COL_ACTION_SUMMARY))
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to query conversation history", e)
        }
        // Reverse so it is chronological (oldest to newest)
        return list.reversed()
    }


    // Chat Page sessions only; Live Voice sessions remain untouched.
    fun getChatSessions(): List<String> {
        val sessions = mutableListOf<String>()
        try {
            val db = dbHelper.readableDatabase
            val cursor = db.rawQuery(
                "SELECT $COL_SESSION_ID FROM $TABLE_CONVERSATIONS " +
                    "WHERE $COL_SESSION_ID LIKE 'chat_%' " +
                    "GROUP BY $COL_SESSION_ID ORDER BY MAX($COL_TIMESTAMP) DESC",
                null
            )
            cursor.use {
                while (it.moveToNext()) sessions.add(it.getString(0))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load Chat Page sessions", e)
        }
        return sessions
    }

    fun getMessagesForSession(sessionId: String): List<MessageEntry> {
        val list = mutableListOf<MessageEntry>()
        if (!sessionId.startsWith("chat_")) return list
        try {
            val db = dbHelper.readableDatabase
            val cursor = db.query(
                TABLE_CONVERSATIONS, null, "$COL_SESSION_ID = ?",
                arrayOf(sessionId), null, null, "$COL_TIMESTAMP ASC"
            )
            cursor.use {
                while (it.moveToNext()) {
                    list.add(MessageEntry(
                        id = it.getLong(it.getColumnIndexOrThrow(COL_ID)),
                        sessionId = it.getString(it.getColumnIndexOrThrow(COL_SESSION_ID)),
                        timestamp = it.getLong(it.getColumnIndexOrThrow(COL_TIMESTAMP)),
                        formattedTime = it.getString(it.getColumnIndexOrThrow(COL_FORMATTED_TIME)),
                        speaker = it.getString(it.getColumnIndexOrThrow(COL_SPEAKER)),
                        text = it.getString(it.getColumnIndexOrThrow(COL_TEXT)),
                        actionType = it.getString(it.getColumnIndexOrThrow(COL_ACTION_TYPE)),
                        actionSummary = it.getString(it.getColumnIndexOrThrow(COL_ACTION_SUMMARY))
                    ))
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load Chat Page messages", e)
        }
        return list
    }


    // Replace one TW reply and remove later messages from that conversation branch.
    fun replaceChatAssistantMessage(
        sessionId: String,
        messageIndex: Int,
        newText: String
    ): Boolean {
        if (!sessionId.startsWith("chat_") || messageIndex < 0 || newText.isBlank()) {
            return false
        }

        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            var targetId = -1L
            var targetTimestamp = -1L

            db.rawQuery(
                "SELECT $COL_ID, $COL_TIMESTAMP, $COL_SPEAKER FROM $TABLE_CONVERSATIONS " +
                    "WHERE $COL_SESSION_ID = ? ORDER BY $COL_TIMESTAMP ASC, $COL_ID ASC LIMIT 1 OFFSET ?",
                arrayOf(sessionId, messageIndex.toString())
            ).use { cursor ->
                if (!cursor.moveToFirst()) return false
                targetId = cursor.getLong(0)
                targetTimestamp = cursor.getLong(1)
                if (cursor.getString(2) != "tw") return false
            }

            val values = ContentValues().apply {
                put(COL_TEXT, newText)
            }
            val updated = db.update(
                TABLE_CONVERSATIONS,
                values,
                "$COL_ID = ? AND $COL_SESSION_ID = ? AND $COL_SPEAKER = ?",
                arrayOf(targetId.toString(), sessionId, "tw")
            )
            if (updated != 1) return false

            db.delete(
                TABLE_CONVERSATIONS,
                "$COL_SESSION_ID = ? AND " +
                    "($COL_TIMESTAMP > ? OR ($COL_TIMESTAMP = ? AND $COL_ID > ?))",
                arrayOf(
                    sessionId,
                    targetTimestamp.toString(),
                    targetTimestamp.toString(),
                    targetId.toString()
                )
            )

            db.setTransactionSuccessful()
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to regenerate Chat Page reply", e)
            return false
        } finally {
            db.endTransaction()
        }
    }

    fun deleteChatSession(sessionId: String) {
        if (!sessionId.startsWith("chat_")) return
        try {
            dbHelper.writableDatabase.delete(
                TABLE_CONVERSATIONS, "$COL_SESSION_ID = ?", arrayOf(sessionId)
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to delete Chat Page session", e)
        }
    }


    fun saveTask(
        date: String,
        time: String,
        platform: String,
        details: String,
        scheduledAt: Long? = null
    ): String? {
        if (details.isBlank() || platform.isBlank()) return null
        return try {
            val id = UUID.randomUUID().toString()
            val values = ContentValues().apply {
                put("id", id)
                put("created_at", System.currentTimeMillis())
                if (scheduledAt == null) putNull("scheduled_at")
                else put("scheduled_at", scheduledAt)
                put("task_date", date)
                put("task_time", time)
                put("platform", platform)
                put("details", details)
                put("status", "PENDING")
            }
            dbHelper.writableDatabase.insertOrThrow(TABLE_TASKS, null, values)
            id
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save task", e)
            null
        }
    }

    fun getTasks(): List<TaskEntry> {
        val tasks = mutableListOf<TaskEntry>()
        try {
            dbHelper.readableDatabase.query(
                TABLE_TASKS, null, null, null, null, null, "created_at DESC"
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val scheduleIndex = cursor.getColumnIndexOrThrow("scheduled_at")
                    tasks.add(TaskEntry(
                        id = cursor.getString(cursor.getColumnIndexOrThrow("id")),
                        createdAt = cursor.getLong(cursor.getColumnIndexOrThrow("created_at")),
                        scheduledAt = if (cursor.isNull(scheduleIndex)) null else cursor.getLong(scheduleIndex),
                        date = cursor.getString(cursor.getColumnIndexOrThrow("task_date")),
                        time = cursor.getString(cursor.getColumnIndexOrThrow("task_time")),
                        platform = cursor.getString(cursor.getColumnIndexOrThrow("platform")),
                        details = cursor.getString(cursor.getColumnIndexOrThrow("details")),
                        status = cursor.getString(cursor.getColumnIndexOrThrow("status"))
                    ))
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load tasks", e)
        }
        return tasks
    }

    fun getPendingTasks(): List<TaskEntry> =
        getTasks().filter { it.status == "PENDING" }

    fun getPendingUnlockTasks(): List<TaskEntry> =
        getTasks().filter { it.status == "PENDING_UNLOCK" }

    fun updateTaskStatus(taskId: String, status: String): Boolean {
        if (status !in setOf("PENDING", "PENDING_UNLOCK", "RUNNING", "COMPLETED", "FAILED", "CANCELLED", "NEEDS_REVIEW")) return false
        return try {
            val values = ContentValues().apply { put("status", status) }
            dbHelper.writableDatabase.update(
                TABLE_TASKS, values, "id = ?", arrayOf(taskId)
            ) == 1
        } catch (e: Exception) {
            Log.e(TAG, "Failed to update task status", e)
            false
        }
    }

    fun deleteTask(taskId: String): Boolean {
        return try {
            dbHelper.writableDatabase.delete(
                TABLE_TASKS, "id = ?", arrayOf(taskId)
            ) == 1
        } catch (e: Exception) {
            Log.e(TAG, "Failed to delete task", e)
            false
        }
    }

    fun clearAllTasks() {
        try {
            dbHelper.writableDatabase.delete(TABLE_TASKS, null, null)
            Log.d(TAG, "All tasks cleared")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to clear tasks", e)
        }
    }

    /**
     * Clear all conversation history.
     */
    fun clearAllHistory() {
        try {
            val db = dbHelper.writableDatabase
            db.delete(TABLE_CONVERSATIONS, null, null)
            Log.d(TAG, "All conversation history cleared")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to clear history", e)
        }
    }

    /**
     * Returns total number of recorded conversation entries.
     */
    fun getMessageCount(): Int {
        return try {
            val db = dbHelper.readableDatabase
            val cursor = db.rawQuery("SELECT COUNT(*) FROM $TABLE_CONVERSATIONS", null)
            cursor.use {
                if (it.moveToFirst()) it.getInt(0) else 0
            }
        } catch (e: Exception) {
            0
        }
    }
}
