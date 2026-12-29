package m8.tw.noorkamal.tw.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import m8.tw.noorkamal.tw.ai.GroqApiClient
import m8.tw.noorkamal.tw.system.FileManagerBridge
import m8.tw.noorkamal.tw.system.LocalWebServer
import m8.tw.noorkamal.tw.system.ShizukuBridge
import m8.tw.noorkamal.tw.ui.theme.ThemeAccent
import java.io.File
import java.util.UUID

private data class BuilderEntry(
    val id: String = UUID.randomUUID().toString(),
    val isUser: Boolean,
    val prompt: String = "",
    val plan: String = "",
    val steps: List<String> = emptyList(),
    val files: List<Pair<String, String>> = emptyList(), // relativePath to content
    val shellOutput: String = "",
    val hasWebEntry: Boolean = false,
    val isError: Boolean = false
)

/**
 * AntiGem-style autonomous coding & build workspace.
 * User describes what to build or change in plain language;
 * TW plans, creates/updates multiple project files, starts local preview server,
 * and supports iterative follow-up edits in the same project.
 */
@Composable
fun TwBuilderPane(
    accent: ThemeAccent,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var projectName by remember { mutableStateOf("my_app") }
    var promptInput by remember { mutableStateOf("") }
    var building by remember { mutableStateOf(false) }
    var liveStep by remember { mutableStateOf("") }
    var entries by remember { mutableStateOf(listOf<BuilderEntry>()) }
    var serverRunning by remember { mutableStateOf(LocalWebServer.isRunning()) }
    var showProjectDialog by remember { mutableStateOf(false) }
    var inspectingFile by remember { mutableStateOf<Pair<String, String>?>(null) }
    var projectFiles by remember { mutableStateOf(listOf<String>()) }
    var statusNotice by remember { mutableStateOf("") }

    suspend fun refreshProjectFiles(proj: String) {
        projectFiles = withContext(Dispatchers.IO) {
            val dir = File(FileManagerBridge.getWorkspaceDir(), proj)
            if (!dir.exists()) return@withContext emptyList()
            dir.walkTopDown()
                .filter { it.isFile }
                .map { it.relativeTo(dir).path.replace('\\', '/') }
                .sorted()
                .take(40)
                .toList()
        }
    }

    LaunchedEffect(projectName) {
        refreshProjectFiles(projectName)
    }

    LaunchedEffect(entries.size, building) {
        if (entries.isNotEmpty()) {
            listState.animateScrollToItem(entries.lastIndex)
        }
    }

    fun sendBuildPrompt(rawPrompt: String) {
        val text = rawPrompt.trim()
        if (text.isBlank() || building) return
        promptInput = ""
        statusNotice = ""
        entries = entries + BuilderEntry(isUser = true, prompt = text)

        scope.launch {
            building = true
            liveStep = "Analyzing request & planning files..."

            // Collect current project context for iterative AntiGem-style edits
            val existingContext = withContext(Dispatchers.IO) {
                val dir = File(FileManagerBridge.getWorkspaceDir(), projectName)
                if (!dir.exists()) return@withContext "Project folder '$projectName' is empty (new project)."
                val files = dir.walkTopDown().filter { it.isFile }.take(10).toList()
                if (files.isEmpty()) return@withContext "Project folder '$projectName' is empty (new project)."
                buildString {
                    appendLine("Existing files in project '$projectName':")
                    files.forEach { f ->
                        val rel = f.relativeTo(dir).path.replace('\\', '/')
                        val snippet = runCatching { f.readText().take(2500) }.getOrDefault("")
                        appendLine("--- $rel (${f.length()} bytes) ---")
                        appendLine(snippet)
                    }
                }
            }

            val historyMessages = mutableListOf<Map<String, String>>()
            historyMessages += mapOf(
                "role" to "system",
                "content" to """You are TW Builder, an autonomous software builder inside an Android app (similar to AntiGem).
The user tells you what app, website, tool, or script they want to build or modify.
You MUST create complete, production-ready, working files. Never leave TODOs or placeholders.

STRICT OUTPUT FORMAT (follow exactly):
PLAN: <1-2 short sentences describing what you built/updated>
===FILE: relative/path/file.ext===
<complete file content>
===ENDFILE===
(repeat ===FILE ... ===ENDFILE=== for every file needed; for web apps include index.html, style.css, script.js or clean self-contained index.html)
PREVIEW: web | script | none

Rules:
- Use modern, clean, responsive mobile-friendly dark UI for websites/web apps.
- If modifying an existing project, output the FULL updated content of each changed file.
- Never ask the user to copy/paste code — TW writes every file automatically."""
            )
            // Keep last 4 conversation turns for iterative edits
            entries.takeLast(8).forEach { e ->
                if (e.isUser) {
                    historyMessages += mapOf("role" to "user", "content" to e.prompt)
                } else if (!e.isError && e.plan.isNotBlank()) {
                    historyMessages += mapOf(
                        "role" to "assistant",
                        "content" to "PLAN: ${e.plan}\nFiles written: ${e.files.joinToString { it.first }}"
                    )
                }
            }
            historyMessages += mapOf(
                "role" to "user",
                "content" to "$existingContext\n\nUSER REQUEST:\n$text"
            )

            liveStep = "Generating code & building project files..."
            val aiReply = GroqApiClient.groqFirstChat(context, historyMessages)

            if (aiReply.isNullOrBlank()) {
                entries = entries + BuilderEntry(
                    isUser = false,
                    plan = "Could not reach AI engine. Check your API key in Settings → AI Engine & API.",
                    isError = true
                )
                building = false
                liveStep = ""
                return@launch
            }

            liveStep = "Parsing & writing files to Download/TWProjects/$projectName..."
            val parsedPlan = Regex("(?m)^PLAN:\\s*(.+)$").find(aiReply)?.groupValues?.get(1)?.trim()
                ?: "Built project files for \"$text\"."
            val previewType = Regex("(?im)^PREVIEW:\\s*(web|script|none)").find(aiReply)?.groupValues?.get(1)?.lowercase()
                ?: "web"

            val fileRegex = Regex("===FILE:\\s*([^=\\r\\n]+?)\\s*===\\r?\\n([\\s\\S]*?)\\r?\\n?===ENDFILE===")
            val extractedFiles = fileRegex.findAll(aiReply).mapNotNull { m ->
                val rawPath = m.groupValues[1].trim().trimStart('/').replace("..", "")
                val content = m.groupValues[2]
                if (rawPath.isBlank()) null else rawPath to content
            }.toMutableList()

            // Fallback if model returned fenced code instead of tagged blocks
            if (extractedFiles.isEmpty()) {
                val fenced = Regex("```([a-zA-Z0-9_-]*)\\s*\\n([\\s\\S]*?)```").find(aiReply)
                val code = fenced?.groupValues?.get(2)?.trim() ?: aiReply.trim()
                val lang = fenced?.groupValues?.get(1)?.lowercase().orEmpty()
                val fallbackName = when {
                    lang in listOf("py", "python") -> "app.py"
                    lang in listOf("sh", "bash", "shell") -> "run.sh"
                    lang in listOf("js", "javascript") -> "script.js"
                    lang == "css" -> "style.css"
                    else -> "index.html"
                }
                extractedFiles.add(fallbackName to code)
            }

            val steps = mutableListOf<String>()
            val written = mutableListOf<Pair<String, String>>()
            var hasWeb = false
            for ((relPath, content) in extractedFiles) {
                val (ok, msg) = FileManagerBridge.writeFile("$projectName/$relPath", content, overwrite = true)
                if (ok) {
                    written.add(relPath to content)
                    steps.add("Wrote $relPath (${content.length} chars)")
                    if (relPath.endsWith(".html", ignoreCase = true)) hasWeb = true
                } else {
                    steps.add("Failed $relPath: $msg")
                }
            }

            var shellOut = ""
            if (hasWeb || previewType == "web") {
                liveStep = "Starting live preview server..."
                val (ok, msg) = withContext(Dispatchers.IO) {
                    LocalWebServer.start(projectName, 8080)
                }
                serverRunning = ok
                if (ok) steps.add("Live server running at http://127.0.0.1:${LocalWebServer.currentPort}")
                else steps.add("Preview server warning: $msg")
            }

            refreshProjectFiles(projectName)
            entries = entries + BuilderEntry(
                isUser = false,
                plan = parsedPlan,
                steps = steps,
                files = written,
                shellOutput = shellOut,
                hasWebEntry = hasWeb && serverRunning
            )
            building = false
            liveStep = ""
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(accent.darkBg)
    ) {
        // Top Project / Live Server Bar
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = accent.darkCard,
            border = BorderStroke(1.dp, accent.border)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    onClick = { showProjectDialog = true },
                    shape = RoundedCornerShape(10.dp),
                    color = accent.primary.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, accent.primary.copy(alpha = 0.45f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Folder, null, tint = accent.primary, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            projectName,
                            color = Color.White,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Text(
                    "${projectFiles.size} files",
                    color = Color.LightGray,
                    fontSize = 11.sp,
                    modifier = Modifier.weight(1f)
                )

                if (serverRunning) {
                    Surface(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse("http://127.0.0.1:${LocalWebServer.currentPort}"))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }.onFailure { statusNotice = "Could not open browser: ${it.message}" }
                        },
                        shape = RoundedCornerShape(10.dp),
                        color = accent.primary
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.OpenInBrowser, null, tint = Color.Black, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("PREVIEW", color = Color.Black, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // File strip if project already has files
        if (projectFiles.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                projectFiles.forEach { rel ->
                    Surface(
                        onClick = {
                            scope.launch {
                                val text = withContext(Dispatchers.IO) {
                                    runCatching {
                                        File(FileManagerBridge.getWorkspaceDir(), "$projectName/$rel").readText()
                                    }.getOrDefault("")
                                }
                                inspectingFile = rel to text
                            }
                        },
                        shape = RoundedCornerShape(8.dp),
                        color = accent.darkCard,
                        border = BorderStroke(1.dp, accent.border)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Description, null, tint = accent.secondary, modifier = Modifier.size(12.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(rel, color = Color.LightGray, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }
        }

        if (statusNotice.isNotBlank()) {
            Text(
                statusNotice,
                color = accent.secondary,
                fontSize = 11.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp)
            )
        }

        // Conversational Build Timeline
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(vertical = 10.dp)
        ) {
            if (entries.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(top = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .background(accent.primary.copy(alpha = 0.14f))
                                .border(1.5.dp, accent.primary.copy(alpha = 0.55f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.AutoAwesome, null, tint = accent.primary, modifier = Modifier.size(28.dp))
                        }
                        Text(
                            "TW AUTONOMOUS BUILDER",
                            color = accent.primary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.5.sp
                        )
                        Text(
                            "Explain what you want to build — TW plans, writes all project files, saves to Downloads/TWProjects, and runs live preview automatically.",
                            color = Color.LightGray,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(
                                "Build a glowing dark portfolio website with animated hero & contact section",
                                "Create a modern scientific calculator web app with history panel",
                                "Build a habit tracker web app that saves progress in localStorage",
                                "Create a Python CLI todo manager script with JSON storage"
                            ).forEach { idea ->
                                Surface(
                                    onClick = { sendBuildPrompt(idea) },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    color = accent.darkCard,
                                    border = BorderStroke(1.dp, accent.border)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Default.Bolt, null, tint = accent.secondary, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text(idea, color = Color.White, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            items(entries, key = { it.id }) { entry ->
                if (entry.isUser) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(0.86f),
                            shape = RoundedCornerShape(14.dp),
                            color = accent.primary.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, accent.primary.copy(alpha = 0.45f))
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text("YOU", color = accent.primary, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.height(3.dp))
                                Text(entry.prompt, color = Color.White, fontSize = 13.sp)
                            }
                        }
                    }
                } else {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = accent.darkCard,
                        border = BorderStroke(
                            1.dp,
                            if (entry.isError) Color(0xFFFF5C75).copy(alpha = 0.6f) else accent.border
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    if (entry.isError) Icons.Default.ErrorOutline else Icons.Default.CheckCircle,
                                    null,
                                    tint = if (entry.isError) Color(0xFFFF5C75) else Color(0xFF22D3A6),
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    if (entry.isError) "BUILD ERROR" else "TW BUILDER",
                                    color = if (entry.isError) Color(0xFFFF5C75) else accent.primary,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Text(entry.plan, color = Color.White, fontSize = 12.5.sp)

                            if (entry.steps.isNotEmpty()) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(accent.darkBg)
                                        .padding(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    entry.steps.forEach { step ->
                                        Text(
                                            "• $step",
                                            color = Color(0xFF9EEFD6),
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                }
                            }

                            if (entry.files.isNotEmpty()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    entry.files.forEach { (rel, content) ->
                                        OutlinedButton(
                                            onClick = { inspectingFile = rel to content },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                            border = BorderStroke(1.dp, accent.primary.copy(alpha = 0.5f))
                                        ) {
                                            Icon(Icons.Default.Code, null, tint = accent.primary, modifier = Modifier.size(13.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text(rel, color = Color.White, fontSize = 11.sp)
                                        }
                                    }
                                }
                            }

                            if (entry.hasWebEntry && serverRunning) {
                                Button(
                                    onClick = {
                                        runCatching {
                                            context.startActivity(
                                                Intent(Intent.ACTION_VIEW, Uri.parse("http://127.0.0.1:${LocalWebServer.currentPort}"))
                                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            )
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = accent.primary),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Default.OpenInBrowser, null, tint = Color.Black, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        "OPEN LIVE SITE (:${LocalWebServer.currentPort})",
                                        color = Color.Black,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (building) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = accent.darkCard,
                        border = BorderStroke(1.dp, accent.primary.copy(alpha = 0.55f))
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = accent.primary
                            )
                            Text(liveStep.ifBlank { "Building..." }, color = accent.primary, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // AntiGem-style bottom prompt composer
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = accent.darkCard,
            border = BorderStroke(1.dp, accent.border)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(10.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = promptInput,
                    onValueChange = { promptInput = it },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp, max = 120.dp),
                    placeholder = {
                        Text(
                            if (projectFiles.isEmpty()) "Explain what TW should build..."
                            else "Ask TW to edit, add features, or fix anything...",
                            fontSize = 12.5.sp
                        )
                    },
                    shape = RoundedCornerShape(14.dp),
                    maxLines = 4
                )
                IconButton(
                    enabled = !building && promptInput.isNotBlank(),
                    onClick = { sendBuildPrompt(promptInput) },
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(if (!building && promptInput.isNotBlank()) accent.primary else accent.border)
                ) {
                    Icon(Icons.Default.Send, "Build", tint = Color.Black, modifier = Modifier.size(20.dp))
                }
            }
        }
    }

    // Project switcher / new project dialog
    if (showProjectDialog) {
        var newProj by remember { mutableStateOf(projectName) }
        val existingDirs = remember {
            val root = FileManagerBridge.getWorkspaceDir()
            root.listFiles()?.filter { it.isDirectory }?.map { it.name }?.sorted() ?: emptyList()
        }
        Dialog(onDismissRequest = { showProjectDialog = false }) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = accent.darkCard,
                border = BorderStroke(1.5.dp, accent.primary.copy(alpha = 0.5f))
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Projects", color = accent.primary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    OutlinedTextField(
                        value = newProj,
                        onValueChange = { newProj = it.filter { c -> c.isLetterOrDigit() || c == '_' || c == '-' } },
                        label = { Text("Active / New Project Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (existingDirs.isNotEmpty()) {
                        Column(
                            modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            existingDirs.forEach { d ->
                                Surface(
                                    onClick = {
                                        projectName = d
                                        entries = emptyList()
                                        showProjectDialog = false
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (d == projectName) accent.primary.copy(alpha = 0.2f) else accent.darkBg
                                ) {
                                    Text(d, color = Color.White, modifier = Modifier.padding(10.dp), fontSize = 13.sp)
                                }
                            }
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { showProjectDialog = false }, modifier = Modifier.weight(1f)) {
                            Text("Cancel", color = Color.LightGray)
                        }
                        Button(
                            onClick = {
                                val clean = newProj.ifBlank { "my_app" }
                                projectName = clean
                                entries = emptyList()
                                showProjectDialog = false
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = accent.primary),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Open", color = Color.Black, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }

    // Code file viewer & quick run dialog
    inspectingFile?.let { (relPath, content) ->
        var runOut by remember { mutableStateOf("") }
        Dialog(onDismissRequest = { inspectingFile = null }) {
            Surface(
                modifier = Modifier.fillMaxWidth().fillMaxHeight(0.82f),
                shape = RoundedCornerShape(18.dp),
                color = accent.darkCard,
                border = BorderStroke(1.5.dp, accent.primary.copy(alpha = 0.5f))
            ) {
                Column(modifier = Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            relPath,
                            color = accent.primary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = {
                            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cb.setPrimaryClip(ClipData.newPlainText(relPath, content))
                            statusNotice = "Copied $relPath"
                        }) {
                            Icon(Icons.Default.ContentCopy, "Copy", tint = Color.White, modifier = Modifier.size(18.dp))
                        }
                        IconButton(onClick = { inspectingFile = null }) {
                            Icon(Icons.Default.Close, "Close", tint = Color.LightGray, modifier = Modifier.size(18.dp))
                        }
                    }
                    Surface(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = accent.darkBg
                    ) {
                        Box(modifier = Modifier.verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(10.dp)) {
                            Text(
                                content,
                                color = Color(0xFFE6F6FF),
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                    if (relPath.endsWith(".sh", ignoreCase = true) || relPath.endsWith(".py", ignoreCase = true)) {
                        Button(
                            onClick = {
                                scope.launch {
                                    val abs = File(FileManagerBridge.getWorkspaceDir(), "$projectName/$relPath").absolutePath
                                    val cmd = if (relPath.endsWith(".py", true)) "python3 '$abs'" else "sh '$abs'"
                                    val res = withContext(Dispatchers.IO) { ShizukuBridge.executeShell(cmd) }
                                    runOut = (res.stdout + "\n" + res.stderr).trim().ifBlank { "Exit: ${res.isSuccess}" }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = accent.primary),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("RUN SCRIPT", color = Color.Black, fontWeight = FontWeight.Bold)
                        }
                    }
                    if (runOut.isNotBlank()) {
                        Text(runOut, color = Color(0xFF9EEFD6), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
    }
}
