package m8.tw.noorkamal.tw.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.window.Dialog
import m8.tw.noorkamal.tw.ui.theme.TWStrings
import m8.tw.noorkamal.tw.ui.theme.TWThemeCatalog
import m8.tw.noorkamal.tw.ui.theme.ThemeAccent
import m8.tw.noorkamal.tw.system.FileManagerBridge
import m8.tw.noorkamal.tw.system.LocalWebServer
import m8.tw.noorkamal.tw.task.NaturalTaskParser
import m8.tw.noorkamal.tw.task.TaskScheduler
import m8.tw.noorkamal.tw.task.TwActivityLog

import android.speech.tts.UtteranceProgressListener

import androidx.compose.material.icons.filled.Refresh

import androidx.compose.material.icons.filled.MicOff

import androidx.compose.material.icons.filled.Mic

import androidx.compose.material.icons.filled.ContentCopy

import androidx.compose.material.icons.Icons

import androidx.compose.foundation.text.selection.SelectionContainer

import androidx.compose.ui.text.style.TextDecoration

import androidx.compose.ui.text.font.FontWeight

import androidx.compose.ui.text.buildAnnotatedString

import androidx.compose.ui.text.SpanStyle

import androidx.compose.ui.text.AnnotatedString

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll

import androidx.compose.foundation.horizontalScroll

import androidx.compose.ui.platform.LocalClipboardManager

import androidx.compose.runtime.DisposableEffect

import java.util.Locale
import java.text.SimpleDateFormat

import android.speech.tts.TextToSpeech

import android.content.Context

import android.content.ClipboardManager

import android.content.ClipData

import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import m8.tw.noorkamal.tw.ai.GroqApiClient
import m8.tw.noorkamal.tw.data.ConversationHistoryStore

private data class ChatUiMessage(
    val id: String,
    val speaker: String,
    val text: String
)

@Composable
fun ChatPage(
    onBack: () -> Unit,
    accent: ThemeAccent = TWThemeCatalog.activeAccent,
    appLanguage: String = "en"
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { ConversationHistoryStore.getInstance(context) }

    var sessionId by remember { mutableStateOf("chat_${UUID.randomUUID()}") }
    var messages by remember { mutableStateOf(listOf<ChatUiMessage>()) }
    var sessions by remember { mutableStateOf(listOf<String>()) }
    var input by remember { mutableStateOf("") }
    var showHistory by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var selectedMode by remember { mutableStateOf("CHAT") }
    var smartTaskInput by remember { mutableStateOf("") }
    var taskPlatform by remember { mutableStateOf("Auto") }
    var forcedScheduleAt by remember { mutableStateOf<Long?>(null) }
    var platformMenuExpanded by remember { mutableStateOf(false) }
    var taskList by remember { mutableStateOf(listOf<ConversationHistoryStore.TaskEntry>()) }
    var activityNotes by remember { mutableStateOf(listOf<TwActivityLog.NoteItem>()) }
    var tasksRefreshKey by remember { mutableStateOf(0) }
    val initCal = remember { java.util.Calendar.getInstance() }
    var taskDay by remember { mutableStateOf(String.format("%02d", initCal.get(java.util.Calendar.DAY_OF_MONTH))) }
    var taskMonth by remember { mutableStateOf(String.format("%02d", initCal.get(java.util.Calendar.MONTH) + 1)) }
    var taskYear by remember { mutableStateOf(String.format("%02d", initCal.get(java.util.Calendar.YEAR) % 100)) }
    var taskHour by remember {
        val h12 = initCal.get(java.util.Calendar.HOUR).let { if (it == 0) 12 else it }
        mutableStateOf(String.format("%02d", h12))
    }
    var taskMinute by remember { mutableStateOf(String.format("%02d", initCal.get(java.util.Calendar.MINUTE))) }
    var taskAmPm by remember {
        mutableStateOf(if (initCal.get(java.util.Calendar.AM_PM) == java.util.Calendar.PM) "PM" else "AM")
    }

    var speakingMessageId by remember { mutableStateOf<String?>(null) }
    var speechReady by remember { mutableStateOf(false) }
    val textToSpeech = remember(context) {
        TextToSpeech(context) { result ->
            speechReady = result == TextToSpeech.SUCCESS
        }
    }

    DisposableEffect(textToSpeech) {
        textToSpeech.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}

                override fun onDone(utteranceId: String?) {
                    if (speakingMessageId == utteranceId) speakingMessageId = null
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (speakingMessageId == utteranceId) speakingMessageId = null
                }
            }
        )
        onDispose {
            textToSpeech.stop()
            textToSpeech.shutdown()
        }
    }


    val bg = accent.darkBg
    val panel = accent.darkCard
    val cyan = accent.primary

    BackHandler(enabled = showHistory) { showHistory = false }

    LaunchedEffect(Unit) {
        sessions = withContext(Dispatchers.IO) { store.getChatSessions() }
    }

    LaunchedEffect(selectedMode, tasksRefreshKey) {
        if (selectedMode == "TASK") {
            taskList = withContext(Dispatchers.IO) { store.getTasks() }
            activityNotes = withContext(Dispatchers.IO) { TwActivityLog.list(context) }
        }
    }

    Column(
        Modifier.fillMaxSize().background(bg).statusBarsPadding().padding(top = 4.dp).imePadding()
    ) {
        Row(
            Modifier.fillMaxWidth().background(panel).padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onBack) { Text("‹ Back", color = cyan) }
            Text(
                "TW $selectedMode",
                color = Color.White,
                modifier = Modifier.weight(1f),
                fontSize = 19.sp
            )
            Box {
                TextButton(onClick = { menuExpanded = true }) {
                    Text("☰", color = cyan, fontSize = 25.sp)
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("New Chat") },
                        onClick = {
                            sessionId = "chat_${UUID.randomUUID()}"
                            messages = emptyList()
                            status = ""
                            showHistory = false
                            menuExpanded = false
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Chat History") },
                        onClick = {
                            showHistory = true
                            menuExpanded = false
                        }
                    )
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().background(panel).padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf("CHAT", "TASK", "CODING").forEach { mode ->
                TextButton(onClick = {
                    selectedMode = mode
                    if (mode != "CHAT") showHistory = false
                    status = ""
                }) {
                    Text(
                        mode,
                        color = if (selectedMode == mode) cyan else Color.LightGray,
                        fontWeight = if (selectedMode == mode) FontWeight.Bold else FontWeight.Normal
                    )
                }
            }
        }

        if (selectedMode == "TASK") {
            val computedScheduleAt = remember(taskDay, taskMonth, taskYear, taskHour, taskMinute, taskAmPm, forcedScheduleAt) {
                if (forcedScheduleAt != null) forcedScheduleAt
                else {
                    val d = taskDay.toIntOrNull()
                    val m = taskMonth.toIntOrNull()
                    val y = taskYear.toIntOrNull()
                    val h = taskHour.toIntOrNull()
                    val min = taskMinute.toIntOrNull() ?: 0
                    if (d != null && m != null && y != null && h != null &&
                        d in 1..31 && m in 1..12 && h in 1..12 && min in 0..59
                    ) {
                        val fullY = if (y < 100) 2000 + y else y
                        val hr24 = when {
                            taskAmPm == "PM" && h < 12 -> h + 12
                            taskAmPm == "AM" && h == 12 -> 0
                            else -> h
                        }
                        java.util.Calendar.getInstance().apply {
                            set(fullY, m - 1, d, hr24, min, 0)
                            set(java.util.Calendar.MILLISECOND, 0)
                        }.timeInMillis
                    } else null
                }
            }
            val preview = remember(smartTaskInput, taskPlatform, computedScheduleAt) {
                if (smartTaskInput.isBlank()) null
                else NaturalTaskParser.parse(smartTaskInput, taskPlatform, computedScheduleAt)
            }

            Column(
                Modifier.weight(1f).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            TWStrings.s(appLanguage, "smart_task"),
                            color = cyan,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "Schedule via this form or voice command (auto-synced).",
                            color = Color.LightGray,
                            fontSize = 11.5.sp
                        )
                    }
                    if (taskList.isNotEmpty()) {
                        TextButton(onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) { TaskScheduler.clearAll(context) }
                                tasksRefreshKey++
                                status = "Cleared all saved tasks."
                            }
                        }) {
                            Text("CLEAR ALL", color = Color(0xFFFF7A7A), fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                // 1) TOP: Platform selector (shows ALL installed apps on phone)
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = panel,
                    border = BorderStroke(1.dp, accent.border)
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("Platform", color = cyan, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        OutlinedButton(
                            onClick = { platformMenuExpanded = true },
                            modifier = Modifier.weight(1f),
                            border = BorderStroke(1.dp, cyan.copy(alpha = 0.6f))
                        ) {
                            Text(
                                "$taskPlatform  ▾",
                                color = Color.White,
                                fontSize = 13.sp,
                                maxLines = 1
                            )
                        }
                    }
                }

                if (platformMenuExpanded) {
                    TWAppPickerDialog(
                        context = context,
                        selected = taskPlatform,
                        accent = accent,
                        onSelect = { chosen ->
                            taskPlatform = chosen
                            platformMenuExpanded = false
                        },
                        onDismiss = { platformMenuExpanded = false }
                    )
                }

                // 2) DATE (DD / MM / YY) & TIME (HH : MM  AM/PM)
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = panel,
                    border = BorderStroke(1.dp, accent.border)
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("Date", color = cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(38.dp))
                            OutlinedTextField(
                                value = taskDay,
                                onValueChange = { forcedScheduleAt = null; taskDay = it.filter(Char::isDigit).take(2) },
                                label = { Text("DD", fontSize = 10.sp) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = taskMonth,
                                onValueChange = { forcedScheduleAt = null; taskMonth = it.filter(Char::isDigit).take(2) },
                                label = { Text("MM", fontSize = 10.sp) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = taskYear,
                                onValueChange = { forcedScheduleAt = null; taskYear = it.filter(Char::isDigit).take(2) },
                                label = { Text("YY", fontSize = 10.sp) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("Time", color = cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(38.dp))
                            OutlinedTextField(
                                value = taskHour,
                                onValueChange = { forcedScheduleAt = null; taskHour = it.filter(Char::isDigit).take(2) },
                                label = { Text("HH", fontSize = 10.sp) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = taskMinute,
                                onValueChange = { forcedScheduleAt = null; taskMinute = it.filter(Char::isDigit).take(2) },
                                label = { Text("MM", fontSize = 10.sp) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                listOf("AM", "PM").forEach { ap ->
                                    val sel = taskAmPm == ap
                                    Button(
                                        onClick = { forcedScheduleAt = null; taskAmPm = ap },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (sel) cyan else bg
                                        ),
                                        border = BorderStroke(1.dp, if (sel) cyan else accent.border)
                                    ) {
                                        Text(ap, color = if (sel) Color.Black else Color.LightGray, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }

                        // Quick date helper chips
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf("Today", "Tomorrow", "+10m", "6:00 AM", "2:00 PM").forEach { chip ->
                                OutlinedButton(
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    onClick = {
                                        val c = java.util.Calendar.getInstance()
                                        when (chip) {
                                            "Tomorrow" -> c.add(java.util.Calendar.DAY_OF_YEAR, 1)
                                            "+10m" -> c.add(java.util.Calendar.MINUTE, 10)
                                            "6:00 AM" -> {
                                                c.set(java.util.Calendar.HOUR_OF_DAY, 6)
                                                c.set(java.util.Calendar.MINUTE, 0)
                                                if (c.timeInMillis <= System.currentTimeMillis()) c.add(java.util.Calendar.DAY_OF_YEAR, 1)
                                            }
                                            "2:00 PM" -> {
                                                c.set(java.util.Calendar.HOUR_OF_DAY, 14)
                                                c.set(java.util.Calendar.MINUTE, 0)
                                                if (c.timeInMillis <= System.currentTimeMillis()) c.add(java.util.Calendar.DAY_OF_YEAR, 1)
                                            }
                                        }
                                        taskDay = String.format("%02d", c.get(java.util.Calendar.DAY_OF_MONTH))
                                        taskMonth = String.format("%02d", c.get(java.util.Calendar.MONTH) + 1)
                                        taskYear = String.format("%02d", c.get(java.util.Calendar.YEAR) % 100)
                                        val h12 = c.get(java.util.Calendar.HOUR).let { if (it == 0) 12 else it }
                                        taskHour = String.format("%02d", h12)
                                        taskMinute = String.format("%02d", c.get(java.util.Calendar.MINUTE))
                                        taskAmPm = if (c.get(java.util.Calendar.AM_PM) == java.util.Calendar.PM) "PM" else "AM"
                                        forcedScheduleAt = null
                                    }
                                ) {
                                    Text(chip, color = cyan, fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }

                // 3) MESSAGE / CALL / TASK DESCRIPTION BOX
                OutlinedTextField(
                    value = smartTaskInput,
                    onValueChange = { smartTaskInput = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 104.dp),
                    label = { Text("Message / Call / Task Details") },
                    placeholder = {
                        Text("Write what to do:\n• call Rahul\n• message brother: Hi good morning\n• open Free Fire")
                    },
                    minLines = 3
                )

                // 4) CONFIRMATION DETAILS CARD
                Column(
                    Modifier.fillMaxWidth()
                        .background(panel, RoundedCornerShape(14.dp))
                        .border(1.5.dp, cyan.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text("CONFIRMATION DETAILS", color = cyan, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                    Text("Platform: $taskPlatform", color = Color.White, fontSize = 12.5.sp)
                    Text("Date & Time: $taskDay/$taskMonth/$taskYear  •  $taskHour:$taskMinute $taskAmPm", color = Color(0xFF7FFFD4), fontSize = 12.5.sp)
                    Text(
                        "Action: ${preview?.summary ?: if (smartTaskInput.isBlank()) "Enter message or task above" else smartTaskInput}",
                        color = Color.LightGray,
                        fontSize = 12.5.sp
                    )
                }

                // Save & Schedule / Run Now buttons
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            if (smartTaskInput.isBlank()) {
                                status = "Write a task/message first."
                                return@Button
                            }
                            val parsed = NaturalTaskParser.parse(smartTaskInput, taskPlatform, computedScheduleAt)
                            scope.launch {
                                val taskId = withContext(Dispatchers.IO) {
                                    store.saveTask(
                                        date = parsed.dateLabel,
                                        time = parsed.timeLabel,
                                        platform = parsed.platform,
                                        details = parsed.encodeDetails(),
                                        scheduledAt = parsed.scheduledAt
                                    )
                                }
                                if (taskId != null) {
                                    TaskScheduler.schedule(context, taskId, parsed.scheduledAt)
                                    status = "Saved! ${parsed.summary} ($taskDay/$taskMonth/$taskYear $taskHour:$taskMinute $taskAmPm)"
                                    smartTaskInput = ""
                                    forcedScheduleAt = null
                                    tasksRefreshKey++
                                } else {
                                    status = "Failed to save task."
                                }
                            }
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = cyan)
                    ) {
                        Text(
                            if (preview?.scheduledAt != null) "AUTO SCHEDULE" else "SAVE & RUN",
                            color = bg,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.5.sp
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            if (smartTaskInput.isBlank()) {
                                status = "Write a task first."
                                return@OutlinedButton
                            }
                            val parsed = NaturalTaskParser.parse(smartTaskInput, taskPlatform, null)
                            scope.launch {
                                val taskId = withContext(Dispatchers.IO) {
                                    store.saveTask(
                                        date = "",
                                        time = "",
                                        platform = parsed.platform,
                                        details = parsed.encodeDetails(),
                                        scheduledAt = null
                                    )
                                }
                                if (taskId != null) {
                                    TaskScheduler.runNow(context, taskId)
                                    status = "Running now: ${parsed.summary}"
                                    smartTaskInput = ""
                                    forcedScheduleAt = null
                                    tasksRefreshKey++
                                }
                            }
                        }
                    ) {
                        Text("RUN NOW", color = cyan, fontSize = 12.sp)
                    }
                }

                if (status.isNotBlank()) {
                    Text(
                        status,
                        color = if (status.startsWith("Saved") || status.startsWith("Running") || status.startsWith("Cleared")) Color(0xFF7FFFD4) else Color(0xFFFFA6A6),
                        fontSize = 12.sp
                    )
                }

                // 5) ACTIVITY & CHECK NOTES BOX (msg sent/not sent, Play Store updates, new emails, check details)
                Column(
                    Modifier.fillMaxWidth()
                        .background(panel, RoundedCornerShape(14.dp))
                        .border(1.dp, accent.secondary.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "ACTIVITY & CHECK NOTES",
                            color = accent.secondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp,
                            modifier = Modifier.weight(1f)
                        )
                        if (activityNotes.isNotEmpty()) {
                            TextButton(
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                onClick = {
                                    TwActivityLog.clear(context)
                                    activityNotes = emptyList()
                                }
                            ) {
                                Text("CLEAR", color = Color(0xFFFF7A7A), fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    if (activityNotes.isEmpty()) {
                        Text(
                            "No notes yet. When TW sends/checks a message, checks Play Store updates, or checks new emails, the exact details will appear here.",
                            color = Color.LightGray.copy(alpha = 0.78f),
                            fontSize = 11.5.sp
                        )
                    } else {
                        activityNotes.take(15).forEach { note ->
                            Column(
                                Modifier.fillMaxWidth()
                                    .background(bg, RoundedCornerShape(10.dp))
                                    .border(1.dp, accent.border, RoundedCornerShape(10.dp))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        note.category.uppercase(),
                                        color = cyan,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(note.formattedTime(), color = Color.Gray, fontSize = 10.sp)
                                }
                                Text(note.detail, color = Color.White, fontSize = 12.sp)
                            }
                        }
                    }
                }

                // Helpful exact alarm / lockscreen note
                Text(
                    "Note: SMS & Calls run even when locked. For WhatsApp/Business messages keep Battery Optimization 'Unrestricted'.",
                    color = Color.Gray,
                    fontSize = 10.5.sp
                )

                HorizontalDivider(color = panel)

                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "SCHEDULED & RECENT TASKS (${taskList.size})",
                        color = cyan,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { tasksRefreshKey++ }) {
                        Text("↻ Refresh", color = Color.LightGray, fontSize = 11.5.sp)
                    }
                }

                if (taskList.isEmpty()) {
                    Text("No tasks saved yet.", color = Color.Gray, fontSize = 12.5.sp)
                } else {
                    taskList.forEach { task ->
                        val (type, target, msg) = NaturalTaskParser.ParsedTask.decodeDetails(task.details, task.platform)
                        val title = when {
                            target.isNotBlank() && msg.isNotBlank() -> "${task.platform} → $target: \"$msg\""
                            target.isNotBlank() -> "${task.platform} ($type) → $target"
                            else -> msg
                        }
                        val friendlyLabel = when (task.status) {
                            "COMPLETED" -> "Sent / Done"
                            "RUNNING" -> "Working..."
                            "PENDING" -> "Scheduled"
                            "PENDING_UNLOCK" -> "Waiting for unlock"
                            "FAILED", "NEEDS_REVIEW" -> "Needs check"
                            "CANCELLED" -> "Cancelled"
                            else -> task.status
                        }
                        val statusColor = when (task.status) {
                            "COMPLETED" -> Color(0xFF22D3A6)
                            "RUNNING" -> cyan
                            "PENDING", "PENDING_UNLOCK" -> Color(0xFFFFB830)
                            "FAILED", "NEEDS_REVIEW" -> Color(0xFFFF6B81)
                            else -> Color.LightGray
                        }
                        val timeText = NaturalTaskParser.formatSchedule(task.scheduledAt).third

                        Column(
                            Modifier.fillMaxWidth()
                                .background(panel, RoundedCornerShape(10.dp))
                                .border(1.dp, statusColor.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(friendlyLabel, color = statusColor, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                Text(timeText, color = Color.LightGray, fontSize = 10.5.sp)
                            }
                            Text(title, color = Color.White, fontSize = 12.5.sp)
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                TextButton(onClick = {
                                    TaskScheduler.runNow(context, task.id)
                                    status = "Starting task..."
                                    tasksRefreshKey++
                                }) {
                                    Text("RUN", color = cyan, fontSize = 11.sp)
                                }
                                if (task.status == "PENDING") {
                                    TextButton(onClick = {
                                        scope.launch {
                                            withContext(Dispatchers.IO) { TaskScheduler.cancel(context, task.id) }
                                            tasksRefreshKey++
                                        }
                                    }) {
                                        Text("CANCEL", color = Color(0xFFFFB830), fontSize = 11.sp)
                                    }
                                }
                                TextButton(onClick = {
                                    scope.launch {
                                        withContext(Dispatchers.IO) { TaskScheduler.delete(context, task.id) }
                                        tasksRefreshKey++
                                    }
                                }) {
                                    Text("DELETE", color = Color(0xFFFF7A7A), fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }
        } else if (selectedMode == "CODING") {
            TwBuilderPane(
                accent = accent,
                modifier = Modifier.weight(1f).fillMaxWidth()
            )
        } else if (showHistory) {
            Row(
                Modifier.fillMaxWidth().padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("CHAT HISTORY", color = cyan, modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    sessionId = "chat_${UUID.randomUUID()}"
                    messages = emptyList()
                    showHistory = false
                }) { Text("New Chat", color = cyan) }
            }

            if (sessions.isEmpty()) {
                Text("No saved chats yet.", color = Color.LightGray,
                    modifier = Modifier.padding(18.dp))
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(sessions, key = { it }) { id ->
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                onClick = {
                                    scope.launch {
                                        sessionId = id
                                        messages = withContext(Dispatchers.IO) {
                                            store.getMessagesForSession(id).map {
                                                ChatUiMessage(it.id.toString(), it.speaker, it.text)
                                            }
                                        }
                                        showHistory = false
                                        status = ""
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(id.removePrefix("chat_").take(12), color = Color.White)
                            }

                            TextButton(onClick = {
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        store.deleteChatSession(id)
                                    }
                                    sessions = withContext(Dispatchers.IO) {
                                        store.getChatSessions()
                                    }
                                    if (sessionId == id) {
                                        sessionId = "chat_${UUID.randomUUID()}"
                                        messages = emptyList()
                                    }
                                }
                            }) {
                                Text("Delete", color = Color(0xFFFF7777))
                            }
                        }
                        HorizontalDivider(color = Color(0xFF263449))
                    }
                }
            }
        } else {
            if (messages.isEmpty()) {
                Column(
                    Modifier.weight(1f).fillMaxWidth().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text("TW", color = cyan, fontSize = 38.sp)
                    Text("What can I help you with?", color = Color.White, fontSize = 19.sp)
                    Text("Start a conversation.", color = Color.LightGray, fontSize = 12.sp)
                }
            } else {
                LazyColumn(
                    Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(messages, key = { it.id }) { message ->
                        val isUser = message.speaker == "user"
                        val isTw = message.speaker == "tw"

                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
                            ) {
                                Surface(
                                    color = if (isUser) Color(0xFF123448) else panel,
                                    shape = RoundedCornerShape(16.dp),
                                    modifier = if (isUser) {
                                        Modifier.widthIn(max = 310.dp)
                                    } else {
                                        Modifier.fillMaxWidth()
                                    }
                                ) {
                                    Column(
                                        Modifier.padding(
                                            horizontal = if (isUser) 12.dp else 16.dp,
                                            vertical = 14.dp
                                        )
                                    ) {
                                        Text(
                                            if (isUser) "YOU" else if (isTw) "TW" else message.speaker.uppercase(),
                                            color = cyan,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Spacer(Modifier.height(10.dp))
                                        if (isTw) {
                                            SelectionContainer {
                                                ProfessionalMessageContent(message.text)
                                            }
                                        } else {
                                            ProfessionalMessageContent(message.text)
                                        }
                                    }
                                }
                            }


                            if (isTw) {
                                Row(
                                    modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    IconButton(onClick = {
                                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        clipboard.setPrimaryClip(ClipData.newPlainText("TW response", message.text))
                                        status = "Response copied."
                                    }) {
                                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy response", tint = cyan)
                                    }

                                    IconButton(onClick = {
                                        if (speakingMessageId == message.id) {
                                            textToSpeech.stop()
                                            speakingMessageId = null
                                        } else if (speechReady) {
                                            textToSpeech.stop()
                                            speakingMessageId = null
                                            val result = textToSpeech.setLanguage(Locale.getDefault())
                                            if (result == TextToSpeech.LANG_MISSING_DATA ||
                                                result == TextToSpeech.LANG_NOT_SUPPORTED
                                            ) {
                                                status = "This language is not supported by text-to-speech."
                                            } else {
                                                speakingMessageId = message.id
                                                textToSpeech.speak(message.text, TextToSpeech.QUEUE_FLUSH, null, message.id)
                                            }
                                        } else {
                                            status = "Text-to-speech is not ready yet."
                                        }
                                    }) {
                                        Icon(
                                            if (speakingMessageId == message.id) Icons.Default.MicOff else Icons.Default.Mic,
                                            contentDescription = if (speakingMessageId == message.id) "Stop reading" else "Read aloud",
                                            tint = cyan
                                        )
                                    }

                                    IconButton(
                                        enabled = !sending,
                                        onClick = {
                                            val targetIndex = messages.indexOfFirst { it.id == message.id }
                                            if (targetIndex < 0) return@IconButton

                                            val previousUserIndex = messages.subList(0, targetIndex)
                                                .indexOfLast { it.speaker == "user" }
                                            if (previousUserIndex < 0) {
                                                status = "Original user prompt was not found."
                                                return@IconButton
                                            }

                                            val promptMessages = mutableListOf<Map<String, String>>()
                                            val personaBlock = m8.tw.noorkamal.tw.security.SecureKeyStore.buildPersonalizationBlock(context)
                                            if (personaBlock.isNotBlank()) {
                                                promptMessages.add(mapOf("role" to "system", "content" to personaBlock))
                                            }
                                            promptMessages.addAll(
                                                messages.take(targetIndex).takeLast(20).map {
                                                    mapOf(
                                                        "role" to if (it.speaker == "user") "user" else "assistant",
                                                        "content" to it.text
                                                    )
                                                }
                                            )

                                            scope.launch {
                                                sending = true
                                                status = "Regenerating response..."
                                                try {
                                                    val reply = withContext(Dispatchers.IO) {
                                                        GroqApiClient.groqFirstChat(context, promptMessages)
                                                    }
                                                    if (reply.isNullOrBlank()) {
                                                        status = "No provider returned a response."
                                                    } else {
                                                        val saved = withContext(Dispatchers.IO) {
                                                            store.replaceChatAssistantMessage(sessionId, targetIndex, reply)
                                                        }
                                                        if (saved) {
                                                            messages = messages.take(targetIndex) + message.copy(text = reply)
                                                            speakingMessageId = null
                                                            textToSpeech.stop()
                                                            status = ""
                                                            sessions = withContext(Dispatchers.IO) { store.getChatSessions() }
                                                        } else {
                                                            status = "Could not update the saved conversation."
                                                        }
                                                    }
                                                } catch (e: Exception) {
                                                    status = "Regenerate failed: ${e.message ?: "Connection error"}"
                                                } finally {
                                                    sending = false
                                                }
                                            }
                                        }
                                    ) {
                                        Icon(Icons.Default.Refresh, contentDescription = "Regenerate response",
                                            tint = if (sending) Color.Gray else cyan)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (status.isNotBlank()) {
                Text(
                    status,
                    color = Color(0xFFFFA6A6),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 14.dp)
                )
            }

            Row(
                Modifier.fillMaxWidth().background(panel).padding(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BasicTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier
                        .weight(1f)
                        .background(Color(0xFF0D1724), RoundedCornerShape(28.dp))
                        .border(1.dp, Color(0xFF23677D), RoundedCornerShape(28.dp))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    textStyle = androidx.compose.ui.text.TextStyle(
                        color = Color.White,
                        fontSize = 15.sp
                    ),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(cyan),
                    maxLines = 4,
                    decorationBox = { innerTextField ->
                        Box {
                            if (input.isEmpty()) {
                                Text("Message TW…", color = Color.Gray)
                            }
                            innerTextField()
                        }
                    }
                )

                Spacer(Modifier.width(8.dp))

                Button(
                    enabled = sending || input.isNotBlank(),
                    onClick = {
                        if (sending) {
                            sending = false
                            status = "Response stopped."
                            return@Button
                        }

                        val textToSend = input.trim()
                        if (textToSend.isEmpty()) return@Button
                        input = ""

                        scope.launch {
                            sending = true
                            status = ""

                            val updatedMessages = messages + ChatUiMessage(
                                UUID.randomUUID().toString(), "user", textToSend
                            )
                            messages = updatedMessages

                            try {
                                withContext(Dispatchers.IO) {
                                    store.saveUserMessage(sessionId, textToSend)
                                }

                                val promptMessages = updatedMessages.takeLast(20).map {
                                    mapOf(
                                        "role" to if (it.speaker == "user") "user" else "assistant",
                                        "content" to it.text
                                    )
                                }.toMutableList()

                                val personaBlock = m8.tw.noorkamal.tw.security.SecureKeyStore.buildPersonalizationBlock(context)
                                if (personaBlock.isNotBlank()) {
                                    promptMessages.add(0, mapOf("role" to "system", "content" to personaBlock))
                                }

                                // Automatically enrich time-sensitive / latest queries with live Google Search + News RSS!
                                val needsLiveData = Regex(
                                    "\\b(latest|today|todays|today's|aaj|aajka|ajker|news|samachar|khabar|khobor|headlines|current|abhi|now|price|gold|score|match|cricket|ipl|weather|mausam|update|updates|release|version|2025|2026|2027|recent|recently|happened|hua|won|winner|who is|kaun hai|kya chal)\\b",
                                    RegexOption.IGNORE_CASE
                                ).containsMatchIn(textToSend)
                                val webEvidence = if (needsLiveData) {
                                    GroqApiClient.groundedWebSearch(context, textToSend)
                                } else null
                                if (!webEvidence.isNullOrBlank()) {
                                    promptMessages.add(
                                        0,
                                        mapOf(
                                            "role" to "system",
                                            "content" to "LIVE WEB DATA (verified right now — answer directly from this and NEVER say you lack live access):\n$webEvidence"
                                        )
                                    )
                                }

                                val reply = GroqApiClient.groqFirstChat(
                                    context, promptMessages
                                ) ?: webEvidence

                                if (!sending) return@launch

                                if (reply.isNullOrBlank()) {
                                    status = "No provider returned a response. Check API keys and connection."
                                } else {
                                    messages = messages + ChatUiMessage(
                                        UUID.randomUUID().toString(), "tw", reply
                                    )
                                    withContext(Dispatchers.IO) {
                                        store.saveAssistantMessage(sessionId, reply)
                                    }
                                    sessions = withContext(Dispatchers.IO) {
                                        store.getChatSessions()
                                    }
                                }
                            } catch (e: Exception) {
                                if (sending) {
                                    status = "Could not get a reply: ${e.message ?: "Connection error"}"
                                }
                            } finally {
                                sending = false
                            }
                        }
                    },
                    shape = RoundedCornerShape(28.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = cyan)
                ) {
                    Text(if (sending) "Stop" else "Send", color = bg)
                }
            }
        }
    }
}


// Professional formatting for Chat Page responses.
private fun formatChatResponse(raw: String): String {
    val output = StringBuilder()
    var insideCodeBlock = false

    raw.lines().forEach { originalLine ->
        var line = originalLine

        if (line.trimStart().startsWith("```")) {
            insideCodeBlock = !insideCodeBlock
            output.appendLine(line)
            return@forEach
        }

        if (!insideCodeBlock) {
            line = line.replace(Regex("^\\s{0,3}#{1,6}\\s+"), "")
            line = line.replace(Regex("^\\s*[-*+]\\s+"), "• ")
            line = line.replace(Regex("\\*\\*(.+?)\\*\\*"), "$1")
            line = line.replace(Regex("__(.+?)__"), "$1")
            line = line.replace(Regex("(?<!\\*)\\*([^*\\n]+)\\*(?!\\*)"), "$1")
            line = line.replace(Regex("(?m)^\\s*[-*_]{3,}\\s*$"), "")
        }

        output.appendLine(line)
    }

    return output.toString().trim()
}


@Composable
private fun ProfessionalMessageContent(raw: String) {
    val lines = raw.replace("\r\n", "\n").split("\n")
    var index = 0

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        while (index < lines.size) {
            val line = lines[index]
            val trimmed = line.trim()

            if (trimmed.isBlank()) {
                index++
                continue
            }

            if (trimmed.startsWith("```")) {
                index++
                val code = StringBuilder()
                while (index < lines.size && !lines[index].trim().startsWith("```")) {
                    if (code.isNotEmpty()) code.append("\n")
                    code.append(lines[index])
                    index++
                }
                if (index < lines.size) index++

                Surface(
                    color = Color(0xFF080D16),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        code.toString(),
                        color = Color(0xFFD5E8F5),
                        fontSize = 12.sp,
                        lineHeight = 19.sp,
                        modifier = Modifier
                            .horizontalScroll(rememberScrollState())
                            .padding(12.dp)
                    )
                }
                continue
            }

            if (trimmed.contains("|") &&
                index + 1 < lines.size &&
                lines[index + 1].contains("-") &&
                lines[index + 1].contains("|")
            ) {
                val headers = parseMarkdownTableRow(trimmed)
                index += 2
                val rows = mutableListOf<List<String>>()

                while (index < lines.size && lines[index].contains("|") &&
                    lines[index].isNotBlank()
                ) {
                    rows.add(parseMarkdownTableRow(lines[index]))
                    index++
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                ) {
                    ProfessionalTableRow(headers, true)
                    rows.forEach { row -> ProfessionalTableRow(row, false) }
                }
                continue
            }

            when {
                trimmed.startsWith("### ") -> {
                    Text(
                        trimmed.removePrefix("### "),
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 23.sp
                    )
                }
                trimmed.startsWith("## ") -> {
                    Text(
                        trimmed.removePrefix("## "),
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 26.sp
                    )
                }
                trimmed.startsWith("# ") -> {
                    Text(
                        trimmed.removePrefix("# "),
                        color = Color.White,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 29.sp
                    )
                }
                trimmed.matches(Regex("^[-*_]{3,}$")) -> {
                    HorizontalDivider(color = Color(0xFF34465B))
                }
                Regex("^\\s*[-*+]\\s+").containsMatchIn(line) -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        Text("•", color = Color(0xFF35D9F5), fontSize = 15.sp)
                        Text(
                            markdownInline(trimmed.replaceFirst(Regex("^[-*+]\\s+"), "")),
                            color = Color.White,
                            fontSize = 14.sp,
                            lineHeight = 22.sp,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                Regex("^\\s*\\d+[.)]\\s+").containsMatchIn(line) -> {
                    val match = Regex("^\\s*(\\d+)[.)]\\s+(.*)$").find(line)
                    if (match != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(9.dp)
                        ) {
                            Text(
                                "${match.groupValues[1]}.",
                                color = Color(0xFF35D9F5),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                markdownInline(match.groupValues[2]),
                                color = Color.White,
                                fontSize = 14.sp,
                                lineHeight = 22.sp,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
                trimmed.startsWith(">") -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        Surface(
                            color = Color(0xFF35D9F5),
                            modifier = Modifier.width(3.dp).heightIn(min = 22.dp),
                            shape = RoundedCornerShape(4.dp)
                        ) {}
                        Text(
                            markdownInline(trimmed.removePrefix(">").trim()),
                            color = Color(0xFFCFDCE8),
                            fontSize = 14.sp,
                            lineHeight = 22.sp,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                else -> {
                    Text(
                        markdownInline(trimmed),
                        color = Color.White,
                        fontSize = 14.sp,
                        lineHeight = 23.sp
                    )
                }
            }
            index++
        }
    }
}

private fun parseMarkdownTableRow(line: String): List<String> {
    return line.trim().trim('|').split("|").map { it.trim() }
}

@Composable
private fun ProfessionalTableRow(cells: List<String>, header: Boolean) {
    Row(
        modifier = Modifier
            .widthIn(min = (cells.size * 116).dp)
            .fillMaxWidth()
            .background(
                if (header) Color(0xFF20384A) else Color(0xFF0D1724)
            )
    ) {
        cells.forEach { cell ->
            Box(
                modifier = Modifier
                    .widthIn(min = 116.dp)
                    .weight(1f)
                    .padding(horizontal = 9.dp, vertical = 10.dp)
            ) {
                Text(
                    markdownInline(cell),
                    color = if (header) Color(0xFF65E5F7) else Color.White,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    fontWeight = if (header) FontWeight.Bold else FontWeight.Normal
                )
            }
        }
    }
    HorizontalDivider(color = Color(0xFF34465B), thickness = 0.5.dp)
}

private fun markdownInline(source: String): AnnotatedString {
    val result = buildAnnotatedString {}
    val builder = androidx.compose.ui.text.buildAnnotatedString {
        val pattern = Regex("(\\*\\*.+?\\*\\*|__.+?__|\\*[^*\\n]+\\*|_[^_\\n]+_|`[^`]+`)")
        var cursor = 0

        pattern.findAll(source).forEach { match ->
            append(source.substring(cursor, match.range.first))
            val token = match.value

            when {
                token.startsWith("**") && token.endsWith("**") -> {
                    pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                    append(token.substring(2, token.length - 2))
                    pop()
                }
                token.startsWith("__") && token.endsWith("__") -> {
                    pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                    append(token.substring(2, token.length - 2))
                    pop()
                }
                token.startsWith("`") && token.endsWith("`") -> {
                    pushStyle(
                        SpanStyle(
                            color = Color(0xFF72DDF0),
                            background = Color(0xFF0D1724)
                        )
                    )
                    append(token.substring(1, token.length - 1))
                    pop()
                }
                token.startsWith("*") && token.endsWith("*") -> {
                    pushStyle(SpanStyle(fontWeight = FontWeight.Medium))
                    append(token.substring(1, token.length - 1))
                    pop()
                }
                token.startsWith("_") && token.endsWith("_") -> {
                    pushStyle(SpanStyle(fontWeight = FontWeight.Medium))
                    append(token.substring(1, token.length - 1))
                    pop()
                }
            }
            cursor = match.range.last + 1
        }
        append(source.substring(cursor))
    }
    return builder
}

private data class InstalledAppItem(
    val label: String,
    val packageName: String,
    val icon: Bitmap? = null,
    val isBuiltIn: Boolean = false
)

@Composable
private fun TWAppPickerDialog(
    context: Context,
    selected: String,
    accent: ThemeAccent,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<InstalledAppItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) {
            val builtIns = listOf(
                InstalledAppItem("Auto", "Smart auto-detect from your task", isBuiltIn = true),
                InstalledAppItem("SMS", "Direct SMS message", isBuiltIn = true),
                InstalledAppItem("Phone", "Direct phone call", isBuiltIn = true)
            )
            val pm = context.packageManager
            val intent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val installed = runCatching {
                pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            }.getOrElse {
                pm.queryIntentActivities(intent, 0)
            }.mapNotNull { ri ->
                runCatching {
                    val pkg = ri.activityInfo.packageName
                    val label = ri.loadLabel(pm).toString().trim()
                    if (label.isBlank()) return@runCatching null
                    val bmp = runCatching { drawableToSmallBitmap(ri.loadIcon(pm), 96) }.getOrNull()
                    InstalledAppItem(label, pkg, bmp)
                }.getOrNull()
            }.distinctBy { it.packageName }
                .sortedBy { it.label.lowercase(Locale.ROOT) }
            builtIns + installed
        }
        loading = false
    }

    val filtered = remember(apps, query) {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) apps
        else apps.filter {
            it.label.lowercase(Locale.ROOT).contains(q) ||
                it.packageName.lowercase(Locale.ROOT).contains(q)
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth().fillMaxHeight(0.78f),
            shape = RoundedCornerShape(18.dp),
            color = accent.darkCard,
            border = BorderStroke(1.5.dp, accent.primary.copy(alpha = 0.55f))
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Select App / Platform (${apps.size})",
                        color = accent.primary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, "Close", tint = Color.LightGray)
                    }
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search installed apps...") },
                    leadingIcon = { Icon(Icons.Default.Search, null, tint = accent.primary) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                )

                if (loading) {
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = accent.primary)
                    }
                } else if (filtered.isEmpty()) {
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        Text("No matching apps found.", color = Color.LightGray, fontSize = 13.sp)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(filtered, key = { if (it.isBuiltIn) "b_${it.label}" else it.packageName }) { item ->
                            val isSelected = item.label.equals(selected, ignoreCase = true)
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelect(item.label) },
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSelected) accent.primary.copy(alpha = 0.18f) else accent.darkBg,
                                border = BorderStroke(
                                    1.dp,
                                    if (isSelected) accent.primary else accent.border
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    if (item.icon != null) {
                                        Image(
                                            bitmap = item.icon.asImageBitmap(),
                                            contentDescription = item.label,
                                            modifier = Modifier.size(32.dp)
                                        )
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .size(32.dp)
                                                .background(accent.primary.copy(alpha = 0.18f), RoundedCornerShape(8.dp)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                item.label.take(1).uppercase(Locale.ROOT),
                                                color = accent.primary,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 13.sp
                                            )
                                        }
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            item.label,
                                            color = if (isSelected) accent.primary else Color.White,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1
                                        )
                                        Text(
                                            item.packageName,
                                            color = Color.Gray,
                                            fontSize = 10.sp,
                                            maxLines = 1
                                        )
                                    }
                                    if (isSelected) {
                                        Text("✓", color = accent.primary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun drawableToSmallBitmap(drawable: Drawable, sizePx: Int): Bitmap {
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    drawable.setBounds(0, 0, canvas.width, canvas.height)
    drawable.draw(canvas)
    return bmp
}


