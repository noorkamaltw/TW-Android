package m8.tw.noorkamal.tw.ui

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
            Text("TW CHAT", color = Color.White, modifier = Modifier.weight(1f), fontSize = 19.sp)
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

        if (showHistory) {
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
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = if (isUser) Arrangement.End
                                else Arrangement.Start
                        ) {
                            Surface(
                                color = if (isUser) Color(0xFF123448) else panel,
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier.widthIn(max = 310.dp)
                            ) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(
                                        if (isUser) "YOU" else "TW",
                                        color = cyan,
                                        fontSize = 10.sp
                                    )
                                    Spacer(Modifier.height(5.dp))
                                    Text(message.text, color = Color.White, fontSize = 14.sp)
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
                    enabled = input.isNotBlank() && !sending,
                    onClick = {
                        val textToSend = input.trim()
                        if (textToSend.isEmpty()) return@Button
                        input = ""

                        scope.launch {
                            sending = true
                            status = ""

                            messages = messages + ChatUiMessage(
                                UUID.randomUUID().toString(), "user", textToSend
                            )

                            withContext(Dispatchers.IO) {
                                store.saveUserMessage(sessionId, textToSend)
                            }

                            try {
                                val promptMessages = messages.takeLast(20).map {
                                    mapOf(
                                        "role" to if (it.speaker == "user") "user" else "assistant",
                                        "content" to it.text
                                    )
                                }

                                val reply = GroqApiClient.groqFirstChat(
                                    context, promptMessages
                                )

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
                                status = "Could not get a reply: ${e.message ?: "Connection error"}"
                            } finally {
                                sending = false
                            }
                        }
                    },
                    shape = RoundedCornerShape(28.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = cyan)
                ) {
                    Text(if (sending) "..." else "Send", color = bg)
                }
            }
        }
    }
}
