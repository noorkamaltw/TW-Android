package m8.tw.noorkamal.tw.ui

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
    var taskDate by remember { mutableStateOf("") }
    var taskTime by remember { mutableStateOf("") }
    var taskPlatform by remember { mutableStateOf("Select platform") }
    var taskDetails by remember { mutableStateOf("") }
    var platformMenuExpanded by remember { mutableStateOf(false) }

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


    val bg = Color(0xFF080D16)
    val panel = Color(0xFF121C2B)
    val cyan = Color(0xFF35D9F5)

    BackHandler(enabled = showHistory) { showHistory = false }

    LaunchedEffect(Unit) {
        sessions = withContext(Dispatchers.IO) { store.getChatSessions() }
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
            Column(
                Modifier.weight(1f).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    "TASK SETUP",
                    color = cyan,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "Leave Date and Time empty to start immediately.",
                    color = Color.LightGray,
                    fontSize = 12.sp
                )

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = taskDate,
                        onValueChange = { taskDate = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("Date") },
                        placeholder = { Text("YYYY-MM-DD") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = taskTime,
                        onValueChange = { taskTime = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("Time") },
                        placeholder = { Text("HH:MM") },
                        singleLine = true
                    )
                }

                Box(Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { platformMenuExpanded = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(taskPlatform, color = Color.White)
                    }
                    DropdownMenu(
                        expanded = platformMenuExpanded,
                        onDismissRequest = { platformMenuExpanded = false }
                    ) {
                        listOf(
                            "WhatsApp",
                            "WhatsApp Business",
                            "Instagram",
                            "Chrome",
                            "YouTube",
                            "Other"
                        ).forEach { platform ->
                            DropdownMenuItem(
                                text = { Text(platform) },
                                onClick = {
                                    taskPlatform = platform
                                    platformMenuExpanded = false
                                }
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = taskDetails,
                    onValueChange = { taskDetails = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp),
                    label = { Text("Task Details") },
                    placeholder = {
                        Text("Describe exactly what TW should do...")
                    },
                    minLines = 4
                )

                Button(
                    onClick = {
                        when {
                            taskDetails.isBlank() ->
                                status = "Please enter Task Details."
                            taskPlatform == "Select platform" ->
                                status = "Please select a platform."
                            taskDate.isNotBlank() || taskTime.isNotBlank() ->
                                status = "Clear Date and Time to start immediately."
                            else -> {
                                scope.launch {
                                    val taskId = withContext(Dispatchers.IO) {
                                        store.saveTask(
                                            date = "",
                                            time = "",
                                            platform = taskPlatform,
                                            details = taskDetails.trim(),
                                            scheduledAt = null
                                        )
                                    }
                                    if (taskId != null) {
                                        TaskScheduler.schedule(context, taskId, null)
                                        status = "Task queued. ID: ${taskId.take(8)}"
                                        taskDetails = ""
                                    } else {
                                        status = "Could not save task. Please try again."
                                    }
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = cyan)
                ) {
                    Text("START NOW", color = bg)
                }

                OutlinedButton(
                    onClick = {
                        when {
                            taskDetails.isBlank() ->
                                status = "Please enter Task Details."
                            taskPlatform == "Select platform" ->
                                status = "Please select a platform."
                            taskDate.isBlank() || taskTime.isBlank() ->
                                status = "Enter both Date and Time to schedule."
                            else -> {
                                val formatter = SimpleDateFormat(
                                    "yyyy-MM-dd HH:mm",
                                    Locale.US
                                ).apply { isLenient = false }

                                val scheduledAt = try {
                                    val value = formatter.parse("$taskDate $taskTime")
                                    if (value == null ||
                                        formatter.format(value) != "$taskDate $taskTime"
                                    ) null else value.time
                                } catch (_: Exception) {
                                    null
                                }

                                when {
                                    scheduledAt == null ->
                                        status = "Invalid date/time. Use YYYY-MM-DD and HH:MM."
                                    scheduledAt <= System.currentTimeMillis() ->
                                        status = "Scheduled time must be in the future."
                                    else -> {
                                        scope.launch {
                                            val taskId = withContext(Dispatchers.IO) {
                                                store.saveTask(
                                                    date = taskDate,
                                                    time = taskTime,
                                                    platform = taskPlatform,
                                                    details = taskDetails.trim(),
                                                    scheduledAt = scheduledAt
                                                )
                                            }
                                            if (taskId != null) {
                                                TaskScheduler.schedule(context, taskId, scheduledAt)
                                                status = "Scheduled task queued. ID: ${taskId.take(8)}"
                                                taskDetails = ""
                                            } else {
                                                status = "Could not save scheduled task."
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("SCHEDULE TASK", color = cyan)
                }

                if (status.isNotBlank()) {
                    Text(status, color = Color(0xFFFFA6A6), fontSize = 12.sp)
                }
            }
        } else if (selectedMode == "CODING") {
            Column(
                Modifier.weight(1f).fillMaxWidth().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    "CODING WORKSPACE",
                    color = cyan,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    "Describe an app idea and TW will help build it here.",
                    color = Color.LightGray,
                    fontSize = 14.sp
                )
                Text("Coding workspace setup pending.", color = Color.Gray, fontSize = 12.sp)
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

