package m8.tw.noorkamal.tw.ui

import m8.tw.noorkamal.tw.system.FileManagerBridge
import m8.tw.noorkamal.tw.system.LocalWebServer
import m8.tw.noorkamal.tw.task.NaturalTaskParser
import m8.tw.noorkamal.tw.task.TaskScheduler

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
fun ChatPage(onBack: () -> Unit) {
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
    var tasksRefreshKey by remember { mutableStateOf(0) }

    // Coding Workspace live state
    var codePrompt by remember { mutableStateOf("") }
    var codeProject by remember { mutableStateOf("my_app") }
    var codeFileName by remember { mutableStateOf("index.html") }
    var generatedCode by remember { mutableStateOf("") }
    var codeGenerating by remember { mutableStateOf(false) }
    var codeStatus by remember { mutableStateOf("") }
    var serverRunning by remember { mutableStateOf(LocalWebServer.isRunning()) }
    var savedFilesList by remember { mutableStateOf("") }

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


    val bg = MaterialTheme.colorScheme.background
    val panel = MaterialTheme.colorScheme.surface
    val cyan = MaterialTheme.colorScheme.primary

    BackHandler(enabled = showHistory) { showHistory = false }

    LaunchedEffect(Unit) {
        sessions = withContext(Dispatchers.IO) { store.getChatSessions() }
    }

    LaunchedEffect(selectedMode, tasksRefreshKey) {
        if (selectedMode == "TASK") {
            taskList = withContext(Dispatchers.IO) { store.getTasks() }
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
            val preview = remember(smartTaskInput, taskPlatform, forcedScheduleAt) {
                if (smartTaskInput.isBlank()) null
                else NaturalTaskParser.parse(smartTaskInput, taskPlatform, forcedScheduleAt)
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
                            "SMART AUTO TASK",
                            color = cyan,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "Hindi / Hinglish / English me seedha likho — TW khud time aur action samjhega.",
                            color = Color.LightGray,
                            fontSize = 11.5.sp
                        )
                    }
                    if (taskList.isNotEmpty()) {
                        TextButton(onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) { TaskScheduler.clearAll(context) }
                                tasksRefreshKey++
                                status = "Purane saare tasks clear ho gaye."
                            }
                        }) {
                            Text("CLEAR ALL", color = Color(0xFFFF7A7A), fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                // Natural language smart input box
                OutlinedTextField(
                    value = smartTaskInput,
                    onValueChange = { smartTaskInput = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 104.dp),
                    label = { Text("Task likho (e.g. suba 6 baje brother ko msg hi lekar send kar dena)") },
                    placeholder = {
                        Text("Examples:\n• suba 6 baje brother ko msg hi lekar send kar dena\n• 10 min baad Rahul ko call lagao\n• kal 9 am Papa ko SMS: good morning")
                    },
                    minLines = 3
                )

                // Quick time preset chips
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        "Auto Time" to null,
                        "+1 min" to 1L,
                        "+10 min" to 10L,
                        "+30 min" to 30L,
                        "6:00 AM" to -6L,
                        "9:00 AM" to -9L
                    ).forEach { (chipLabel, code) ->
                        val isSelected = when (code) {
                            null -> forcedScheduleAt == null
                            else -> forcedScheduleAt != null && NaturalTaskParser.formatSchedule(forcedScheduleAt).third.contains(
                                when (code) {
                                    -6L -> "06:00 AM"
                                    -9L -> "09:00 AM"
                                    else -> "___"
                                }
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                forcedScheduleAt = when (code) {
                                    null -> null
                                    -6L, -9L -> {
                                        val hr = if (code == -6L) 6 else 9
                                        java.util.Calendar.getInstance().apply {
                                            set(java.util.Calendar.HOUR_OF_DAY, hr)
                                            set(java.util.Calendar.MINUTE, 0)
                                            set(java.util.Calendar.SECOND, 0)
                                            set(java.util.Calendar.MILLISECOND, 0)
                                            if (timeInMillis <= System.currentTimeMillis()) {
                                                add(java.util.Calendar.DAY_OF_YEAR, 1)
                                            }
                                        }.timeInMillis
                                    }
                                    else -> System.currentTimeMillis() + code * 60_000L
                                }
                            },
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (isSelected) cyan.copy(alpha = 0.2f) else Color.Transparent
                            )
                        ) {
                            Text(chipLabel, color = if (isSelected) cyan else Color.LightGray, fontSize = 11.5.sp)
                        }
                    }
                }

                // Platform override selector
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Platform:", color = Color.LightGray, fontSize = 12.5.sp)
                    Box(Modifier.weight(1f)) {
                        OutlinedButton(
                            onClick = { platformMenuExpanded = true },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(taskPlatform, color = Color.White, fontSize = 12.5.sp)
                        }
                        DropdownMenu(
                            expanded = platformMenuExpanded,
                            onDismissRequest = { platformMenuExpanded = false }
                        ) {
                            listOf("Auto", "WhatsApp", "WhatsApp Business", "SMS", "Phone", "IMO").forEach { p ->
                                DropdownMenuItem(
                                    text = { Text(p) },
                                    onClick = {
                                        taskPlatform = p
                                        platformMenuExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }

                // Live parsed preview card
                if (preview != null) {
                    Column(
                        Modifier.fillMaxWidth()
                            .background(panel, RoundedCornerShape(12.dp))
                            .border(1.dp, cyan.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text("AUTO-DETECTED PLAN", color = cyan, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                        Text(preview.summary, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Time: ${preview.humanTime}  •  Mode: Direct Auto-Run (bina extra popup)",
                            color = Color(0xFF7FFFD4),
                            fontSize = 11.5.sp
                        )
                    }
                }

                // Save & Schedule / Run Now buttons
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            if (smartTaskInput.isBlank()) {
                                status = "Pehle task likho (jaise: suba 6 baje brother ko msg hi send kar dena)."
                                return@Button
                            }
                            val parsed = NaturalTaskParser.parse(smartTaskInput, taskPlatform, forcedScheduleAt)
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
                                    status = "Saved! ${parsed.summary} (${parsed.humanTime})"
                                    smartTaskInput = ""
                                    forcedScheduleAt = null
                                    tasksRefreshKey++
                                } else {
                                    status = "Task save nahi ho paya."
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
                                status = "Pehle task likho."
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
                                    status = "Abhi run ho raha hai: ${parsed.summary}"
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
                        color = if (status.startsWith("Saved") || status.startsWith("Abhi") || status.startsWith("Purane")) Color(0xFF7FFFD4) else Color(0xFFFFA6A6),
                        fontSize = 12.sp
                    )
                }

                // Helpful exact alarm / lockscreen note
                Text(
                    "Note: AlarmManager exact wake-up use hota hai. SMS & Phone Call bina unlock ke chal jate hain. WhatsApp/Business messages ke liye screen unlocked honi chahiye aur Battery Optimization 'Unrestricted' rakhein.",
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
                    Text("Koi task saved nahi hai.", color = Color.Gray, fontSize = 12.5.sp)
                } else {
                    taskList.forEach { task ->
                        val (type, target, msg) = NaturalTaskParser.ParsedTask.decodeDetails(task.details, task.platform)
                        val title = when {
                            target.isNotBlank() && msg.isNotBlank() -> "${task.platform} → $target: \"$msg\""
                            target.isNotBlank() -> "${task.platform} ($type) → $target"
                            else -> msg
                        }
                        val statusColor = when (task.status) {
                            "COMPLETED" -> Color(0xFF22D3A6)
                            "RUNNING" -> cyan
                            "PENDING" -> Color(0xFFFFB830)
                            "FAILED" -> Color(0xFFFF6B81)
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
                                Text(task.status, color = statusColor, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                Text(timeText, color = Color.LightGray, fontSize = 10.5.sp)
                            }
                            Text(title, color = Color.White, fontSize = 12.5.sp)
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                TextButton(onClick = {
                                    TaskScheduler.runNow(context, task.id)
                                    status = "Task run start ho gaya..."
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
            Column(
                Modifier.weight(1f).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "CODING WORKSPACE",
                    color = cyan,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "Idea likho — TW code generate karke /sdcard/Download/TWProjects/ me save aur localhost par host kar sakta hai.",
                    color = Color.LightGray,
                    fontSize = 11.5.sp
                )

                // Quick starter templates
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        Triple("Portfolio HTML", "index.html", "Create a modern dark cosmic portfolio website in a single HTML file with inline CSS and JS."),
                        Triple("Calculator", "calc.html", "Create a sleek glowing scientific calculator in a single HTML file with inline CSS and JS."),
                        Triple("Python Tool", "app.py", "Create a clean Python CLI todo list manager script using JSON file storage."),
                        Triple("Termux Script", "setup.sh", "Create a bash script for Termux that shows battery, storage, RAM and IP address nicely.")
                    ).forEach { (label, file, idea) ->
                        OutlinedButton(onClick = {
                            codeFileName = file
                            codePrompt = idea
                        }) {
                            Text(label, color = cyan, fontSize = 11.sp)
                        }
                    }
                }

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = codeProject,
                        onValueChange = { codeProject = it.filter { c -> c.isLetterOrDigit() || c == '_' || c == '-' } },
                        modifier = Modifier.weight(1f),
                        label = { Text("Project Folder") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = codeFileName,
                        onValueChange = { codeFileName = it.trim() },
                        modifier = Modifier.weight(1f),
                        label = { Text("File Name") },
                        singleLine = true
                    )
                }

                OutlinedTextField(
                    value = codePrompt,
                    onValueChange = { codePrompt = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp),
                    label = { Text("What should TW build?") },
                    placeholder = { Text("e.g. Modern dark landing page for my YouTube channel...") },
                    minLines = 3
                )

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        enabled = !codeGenerating,
                        onClick = {
                            if (codePrompt.isBlank()) {
                                codeStatus = "Pehle apna idea likho ya template tap karo."
                                return@Button
                            }
                            scope.launch {
                                codeGenerating = true
                                codeStatus = "Generating code..."
                                val res = GroqApiClient.groqFirstChat(
                                    context,
                                    listOf(
                                        mapOf(
                                            "role" to "system",
                                            "content" to "You are an expert coder. Return ONLY clean complete working code for the requested file '$codeFileName'. Do not add explanations outside code."
                                        ),
                                        mapOf("role" to "user", "content" to codePrompt)
                                    )
                                )
                                codeGenerating = false
                                if (res.isNullOrBlank()) {
                                    codeStatus = "AI reply nahi mila. Settings → AI Engine me API key check karein."
                                } else {
                                    val cleaned = res
                                        .replace(Regex("^```[a-zA-Z0-9]*\\s*"), "")
                                        .replace(Regex("\\s*```$"), "")
                                        .trim()
                                    generatedCode = cleaned
                                    codeStatus = "Code ready! Ab SAVE FILE ya COPY dabao."
                                }
                            }
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = cyan)
                    ) {
                        Text(if (codeGenerating) "GENERATING..." else "GENERATE CODE", color = bg, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    OutlinedButton(onClick = {
                        scope.launch {
                            val (_, listing) = FileManagerBridge.listDirectory(codeProject.ifBlank { null })
                            savedFilesList = listing
                            codeStatus = "Workspace files refreshed."
                        }
                    }) {
                        Text("FILES", color = cyan, fontSize = 12.sp)
                    }
                }

                // Action buttons when code is present
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(onClick = {
                        if (generatedCode.isBlank()) {
                            codeStatus = "Copy karne ke liye code khaali hai."
                            return@OutlinedButton
                        }
                        val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cb.setPrimaryClip(ClipData.newPlainText(codeFileName, generatedCode))
                        codeStatus = "Code clipboard me copy ho gaya!"
                    }) {
                        Text("COPY", color = Color.White, fontSize = 11.5.sp)
                    }
                    OutlinedButton(onClick = {
                        if (generatedCode.isBlank()) {
                            codeStatus = "Save karne se pehle code generate ya paste karo."
                            return@OutlinedButton
                        }
                        val proj = codeProject.ifBlank { "my_app" }
                        val file = codeFileName.ifBlank { "index.html" }
                        scope.launch {
                            val (ok, msg) = FileManagerBridge.writeFile("$proj/$file", generatedCode, overwrite = true)
                            codeStatus = if (ok) "Saved: Download/TWProjects/$proj/$file" else msg
                        }
                    }) {
                        Text("SAVE FILE", color = Color(0xFF22D3A6), fontSize = 11.5.sp)
                    }
                    OutlinedButton(onClick = {
                        val proj = codeProject.ifBlank { "my_app" }
                        if (serverRunning) {
                            val (_, msg) = LocalWebServer.stop()
                            serverRunning = false
                            codeStatus = msg
                        } else {
                            val (ok, msg) = LocalWebServer.start(proj, 8080)
                            serverRunning = ok
                            codeStatus = msg
                        }
                    }) {
                        Text(
                            if (serverRunning) "STOP SERVER" else "HOST WEB :8080",
                            color = if (serverRunning) Color(0xFFFF7A7A) else Color(0xFFFFB830),
                            fontSize = 11.5.sp
                        )
                    }
                    if (serverRunning) {
                        OutlinedButton(onClick = {
                            try {
                                context.startActivity(
                                    android.content.Intent(
                                        android.content.Intent.ACTION_VIEW,
                                        android.net.Uri.parse("http://127.0.0.1:${LocalWebServer.currentPort}")
                                    ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            } catch (e: Exception) {
                                codeStatus = "Browser open failed: ${e.message}"
                            }
                        }) {
                            Text("OPEN SITE", color = cyan, fontSize = 11.5.sp)
                        }
                    }
                }

                if (codeStatus.isNotBlank()) {
                    Text(
                        codeStatus,
                        color = if (codeStatus.startsWith("Saved") || codeStatus.startsWith("Code ready") || codeStatus.contains("copy") || serverRunning) Color(0xFF7FFFD4) else Color(0xFFFFA6A6),
                        fontSize = 11.5.sp
                    )
                }

                if (savedFilesList.isNotBlank()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = panel,
                        border = BorderStroke(1.dp, cyan.copy(alpha = 0.35f))
                    ) {
                        Text(
                            savedFilesList,
                            modifier = Modifier.padding(10.dp),
                            color = Color.LightGray,
                            fontSize = 11.sp
                        )
                    }
                }

                OutlinedTextField(
                    value = generatedCode,
                    onValueChange = { generatedCode = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 210.dp),
                    label = { Text("Code Editor ($codeFileName)") },
                    placeholder = { Text("Generated code yahan dikhega — aap edit bhi kar sakte ho...") },
                    minLines = 8,
                    textStyle = LocalTextStyle.current.copy(
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        fontSize = 11.5.sp,
                        color = Color(0xFFE6F6FF)
                    )
                )
            }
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

                                            val promptMessages = messages.take(targetIndex).takeLast(20).map {
                                                mapOf(
                                                    "role" to if (it.speaker == "user") "user" else "assistant",
                                                    "content" to it.text
                                                )
                                            }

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

                                // Automatically enrich time-sensitive / latest queries with live Google Search grounding!
                                val needsLiveData = Regex(
                                    "\\b(latest|today|aaj|news|khabar|current|abhi|now|price|score|weather|mausam|update|release|2025|2026|2027|recent|who is|kaun hai)\\b",
                                    RegexOption.IGNORE_CASE
                                ).containsMatchIn(textToSend)
                                if (needsLiveData) {
                                    val webEvidence = GroqApiClient.groundedWebSearch(context, textToSend)
                                    if (!webEvidence.isNullOrBlank()) {
                                        promptMessages.add(
                                            0,
                                            mapOf("role" to "system", "content" to "Use this verified live web search data to answer accurately and cite sources:\n$webEvidence")
                                        )
                                    }
                                }

                                val reply = GroqApiClient.groqFirstChat(
                                    context, promptMessages
                                )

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

