package m8.tw.noorkamal.tw

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.animation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import m8.tw.noorkamal.tw.ai.GroqApiClient
import m8.tw.noorkamal.tw.ai.ModelInfo
import m8.tw.noorkamal.tw.audio.SoundEffectsManager
import m8.tw.noorkamal.tw.data.ConversationHistoryStore
import m8.tw.noorkamal.tw.receiver.TWDeviceAdminReceiver
import m8.tw.noorkamal.tw.security.SecureKeyStore
import m8.tw.noorkamal.tw.service.AutoAgentService
import m8.tw.noorkamal.tw.service.FloatingBubbleService
import m8.tw.noorkamal.tw.service.TWNotificationListenerService
import m8.tw.noorkamal.tw.system.ShizukuBridge
import androidx.compose.ui.viewinterop.AndroidView
import m8.tw.noorkamal.tw.ui.ArcReactorView
import m8.tw.noorkamal.tw.ui.theme.*
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentSettingsScreen(
    onBack: () -> Unit,
    isDarkTheme: Boolean,
    onThemeChange: (Boolean) -> Unit,
    coreStyle: CoreStyle = TWThemeCatalog.activeCoreStyle,
    onCoreStyleChange: (CoreStyle) -> Unit = {},
    accent: ThemeAccent = TWThemeCatalog.activeAccent,
    onAccentChange: (ThemeAccent) -> Unit = {},
    appLanguage: String = "en",
    onAppLanguageChange: (String) -> Unit = {},
    initialFolder: String? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    var refreshKey by remember { mutableIntStateOf(0) }

    // Auto-refresh permission status whenever user returns to the app
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshKey++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val isAccessibilityEnabled = remember(refreshKey) { checkAccessibilityEnabled(context) }
    val hasOverlayPermission = remember(refreshKey) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Settings.canDrawOverlays(context) else true
    }
    var hasAudioPermission by remember(refreshKey) {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        )
    }
    val audioPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted -> hasAudioPermission = isGranted; if (isGranted) refreshKey++ }

    val isShizukuAvailable = remember(refreshKey) { ShizukuBridge.isShizukuAvailable() }
    val hasShizukuPermission = remember(refreshKey) { ShizukuBridge.hasShizukuPermission() }
    val isDeviceAdminActive = remember(refreshKey) { TWDeviceAdminReceiver.isDeviceAdminActive(context) }
    val isNotificationAccessGranted = remember(refreshKey) { TWNotificationListenerService.isNotificationAccessGranted(context) }

    val hasTelecomPermissions = remember(refreshKey) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
    }

    val telecomPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refreshKey++ }

    var hasCameraPermission by remember(refreshKey) {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted -> hasCameraPermission = isGranted; if (isGranted) refreshKey++ }

    DisposableEffect(Unit) {
        val permissionListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                refreshKey++
            }
        }
        val binderListener = Shizuku.OnBinderReceivedListener {
            refreshKey++
        }
        ShizukuBridge.addPermissionResultListener(permissionListener)
        try { Shizuku.addBinderReceivedListenerSticky(binderListener) } catch (_: Exception) {}
        onDispose {
            ShizukuBridge.removePermissionResultListener(permissionListener)
            try { Shizuku.removeBinderReceivedListener(binderListener) } catch (_: Exception) {}
        }
    }

    var agentEnabled by remember { mutableStateOf(SecureKeyStore.isAgentEnabled(context)) }
    val allReady = isAccessibilityEnabled && hasOverlayPermission && hasAudioPermission

    // Engine Mode: Gemini Live API vs Groq
    var engineMode by remember { mutableStateOf(SecureKeyStore.getEngineMode(context)) }

    // Gemini Live configuration
    var geminiApiKey by remember { mutableStateOf(SecureKeyStore.getGeminiApiKey(context) ?: "") }
    var geminiModel by remember { mutableStateOf(SecureKeyStore.getGeminiLiveModel(context)) }
    var geminiVoice by remember { mutableStateOf(SecureKeyStore.getGeminiVoice(context)) }
    var geminiModelExpanded by remember { mutableStateOf(false) }
    var geminiVoiceExpanded by remember { mutableStateOf(false) }

    val geminiModels = listOf(
        "gemini-3.8-live" to "Gemini 3.8 Live (Low Latency)",
        "gemini-3.8-live-extended-thinking" to "Gemini 3.8 Live Extended Thinking (High Reasoning)"
    )
    val geminiVoices = listOf("Puck", "Aoede", "Charon", "Fenrir", "Kore")

    // Groq configuration state (kept intact)
    val providers = remember { GroqApiClient.getProviders() }
    var selectedProviderId by remember { mutableStateOf(SecureKeyStore.getApiProvider(context)) }
    val selectedProvider = remember(selectedProviderId) { GroqApiClient.getProvider(selectedProviderId) ?: providers.first() }
    var groqApiKey by remember(selectedProviderId) {
        mutableStateOf(selectedProvider.getApiKey(context) ?: "")
    }
    var primaryModel by remember(selectedProviderId) { mutableStateOf(SecureKeyStore.getProviderPrimaryModel(context, selectedProviderId)) }
    var fallbackModel by remember(selectedProviderId) { mutableStateOf(SecureKeyStore.getProviderFallbackModel(context, selectedProviderId)) }
    var showModelPicker by remember { mutableStateOf(false) }
    var modelPickerTarget by remember { mutableStateOf("primary") }
    var providerExpanded by remember { mutableStateOf(false) }

    var wakeWordEnabled by remember { mutableStateOf(SecureKeyStore.isWakeWordEnabled(context)) }
    var soundEffectsEnabled by remember { mutableStateOf(SecureKeyStore.isSoundEffectsEnabled(context)) }
    var selectedFolder by remember(initialFolder) { mutableStateOf<String?>(initialFolder) }
    var settingsSearch by remember { mutableStateOf("") }
    var showVoiceDialog by remember { mutableStateOf(false) }
    var showAppLangDialog by remember { mutableStateOf(false) }
    var showSpokenLangDialog by remember { mutableStateOf(false) }
    var showMsgLangDialog by remember { mutableStateOf(false) }
    var showPersonalityDialog by remember { mutableStateOf(false) }
    var showModeDialog by remember { mutableStateOf(false) }
    var spokenLanguage by remember { mutableStateOf(SecureKeyStore.getSpokenLanguage(context)) }
    var messageLanguage by remember { mutableStateOf(SecureKeyStore.getMessageLanguage(context)) }
    var personalityId by remember { mutableStateOf(SecureKeyStore.getPersonality(context)) }
    var customPersonalityText by remember { mutableStateOf(SecureKeyStore.getCustomPersonality(context)) }
    var assistantModeId by remember { mutableStateOf(SecureKeyStore.getAssistantMode(context)) }
    var externalMemoryText by remember { mutableStateOf(SecureKeyStore.getExternalMemory(context)) }
    var autoReadMsgAnnounce by remember { mutableStateOf(SecureKeyStore.isAutoReadDraftEnabled(context)) }
    var callAnnounceEnabled by remember { mutableStateOf(SecureKeyStore.isIncomingCallAnnouncerEnabled(context)) }

    val handleSettingsBack: () -> Unit = {
        when {
            showVoiceDialog -> showVoiceDialog = false
            showAppLangDialog -> showAppLangDialog = false
            showSpokenLangDialog -> showSpokenLangDialog = false
            showMsgLangDialog -> showMsgLangDialog = false
            showPersonalityDialog -> showPersonalityDialog = false
            showModeDialog -> showModeDialog = false
            showModelPicker -> showModelPicker = false
            geminiModelExpanded -> geminiModelExpanded = false
            geminiVoiceExpanded -> geminiVoiceExpanded = false
            providerExpanded -> providerExpanded = false
            selectedFolder != null -> selectedFolder = null
            else -> onBack()
        }
    }

    BackHandler(
        enabled = showVoiceDialog || showAppLangDialog || showSpokenLangDialog ||
            showMsgLangDialog || showPersonalityDialog || showModeDialog ||
            showModelPicker || geminiModelExpanded || geminiVoiceExpanded ||
            providerExpanded || selectedFolder != null
    ) {
        handleSettingsBack()
    }

    LaunchedEffect(Unit) { kotlinx.coroutines.delay(500); refreshKey++ }

    Scaffold(
        containerColor = if (isDarkTheme) accent.darkBg else MaterialTheme.colorScheme.background,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = handleSettingsBack) {
                    Icon(
                        imageVector = Icons.Default.ArrowBack,
                        contentDescription = "Back",
                        tint = accent.primary
                    )
                }
                Spacer(Modifier.width(4.dp))
                Text(
                    text = when (selectedFolder) {
                        "authority" -> TWStrings.s(appLanguage, "folder_authority").uppercase()
                        "ai" -> TWStrings.s(appLanguage, "folder_ai").uppercase()
                        "butler" -> TWStrings.s(appLanguage, "folder_butler").uppercase()
                        "announce" -> TWStrings.s(appLanguage, "folder_announce").uppercase()
                        "theme" -> TWStrings.s(appLanguage, "folder_theme").uppercase()
                        "languages" -> TWStrings.s(appLanguage, "folder_languages").uppercase()
                        "customize" -> TWStrings.s(appLanguage, "folder_customize").uppercase()
                        else -> TWStrings.s(appLanguage, "settings_title")
                    },
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.6.sp,
                    color = accent.primary,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
        ) {
            // Top Settings Search Bar
            if (selectedFolder == null) {
                OutlinedTextField(
                    value = settingsSearch,
                    onValueChange = { settingsSearch = it },
                    placeholder = { Text(TWStrings.s(appLanguage, "search_settings"), color = DarkOnSurfaceVariant) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = accent.primary) },
                    trailingIcon = {
                        if (settingsSearch.isNotEmpty()) {
                            IconButton(onClick = { settingsSearch = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "Clear", tint = DarkOnSurfaceVariant)
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = accent.primary,
                        unfocusedBorderColor = accent.border,
                        focusedContainerColor = accent.darkCard,
                        unfocusedContainerColor = accent.darkCard,
                        focusedTextColor = DarkOnSurface,
                        unfocusedTextColor = DarkOnSurface
                    )
                )

                val allEntries = listOf(
                    Triple("authority", TWStrings.s(appLanguage, "folder_authority"), TWStrings.s(appLanguage, "folder_authority_sub")) to Triple(Icons.Default.Shield, accent.primary, "permission accessibility shizuku admin overlay microphone notification call sms contacts camera smart lock extend unlock"),
                    Triple("ai", TWStrings.s(appLanguage, "folder_ai"), TWStrings.s(appLanguage, "folder_ai_sub")) to Triple(Icons.Default.ElectricBolt, accent.secondary, "gemini groq openrouter api key model llm provider live"),
                    Triple("butler", TWStrings.s(appLanguage, "folder_butler"), TWStrings.s(appLanguage, "folder_butler_sub")) to Triple(Icons.Default.RecordVoiceOver, accent.glow, "wake word hey tw sound effects sms fallback unlock task"),
                    Triple("announce", TWStrings.s(appLanguage, "folder_announce"), TWStrings.s(appLanguage, "folder_announce_sub")) to Triple(Icons.Default.Campaign, accent.primary, "announce call message notification read voice toggle speaker"),
                    Triple("theme", TWStrings.s(appLanguage, "folder_theme"), TWStrings.s(appLanguage, "folder_theme_sub")) to Triple(Icons.Default.Palette, accent.primary, "appearances appearance theme core arc reactor color combo voice"),
                    Triple("languages", TWStrings.s(appLanguage, "folder_languages"), TWStrings.s(appLanguage, "folder_languages_sub")) to Triple(Icons.Default.Language, accent.glow, "language languages bhasha app spoken message reply hindi bangla english malay malaysian"),
                    Triple("customize", TWStrings.s(appLanguage, "folder_customize"), TWStrings.s(appLanguage, "folder_customize_sub")) to Triple(Icons.Default.Tune, accent.secondary, "customize personality mode memory import chatgpt claude gemini persona")
                )
                val q = settingsSearch.trim().lowercase()
                val visible = if (q.isEmpty()) allEntries else allEntries.filter { (meta, extra) ->
                    meta.second.lowercase().contains(q) || meta.third.lowercase().contains(q) || extra.third.contains(q)
                }

                if (visible.isEmpty()) {
                    Text(
                        TWStrings.s(appLanguage, "no_results"),
                        color = DarkOnSurfaceVariant,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 20.dp)
                    )
                } else {
                    visible.forEach { (meta, extra) ->
                        SettingsRow(extra.first, meta.second, meta.third, extra.second) {
                            selectedFolder = meta.first
                            settingsSearch = ""
                        }
                    }
                }
            }

            if (selectedFolder == "authority") {
            // ===== IRON MAN SYSTEM AUTHORITY =====
            SectionHeader("Iron Man System Authority", Icons.Default.Shield)

            // 1. Shizuku Shell Bridge (Root / ADB power)
            PermissionRow(
                icon = Icons.Default.Terminal,
                title = "Shizuku Shell Authority",
                subtitle = when {
                    hasShizukuPermission -> "ADB Shell access granted (Full Phone Control)"
                    isShizukuAvailable -> "Shizuku service running • Tap to authorize"
                    else -> "Tap to open/start Shizuku for ADB authority"
                },
                isGranted = hasShizukuPermission
            ) {
                if (isShizukuAvailable && !hasShizukuPermission) {
                    ShizukuBridge.requestPermission()
                } else {
                    val shizukuIntent = context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                    if (shizukuIntent != null) {
                        context.startActivity(shizukuIntent)
                    } else {
                        Toast.makeText(context, "Install & start Shizuku for full ADB phone authority", Toast.LENGTH_LONG).show()
                    }
                }
            }

            // 2. Device Administrator
            PermissionRow(
                icon = Icons.Default.AdminPanelSettings,
                title = "Device Administrator",
                subtitle = if (isDeviceAdminActive) "Active (Instant lock & security power)" else "Tap to activate screen locking & admin policies",
                isGranted = isDeviceAdminActive
            ) {
                if (!isDeviceAdminActive) {
                    context.startActivity(TWDeviceAdminReceiver.createEnableAdminIntent(context))
                } else {
                    Toast.makeText(context, "Device Administrator is already active", Toast.LENGTH_SHORT).show()
                }
            }

            // 3. Accessibility Service
            PermissionRow(
                icon = Icons.Default.Accessibility,
                title = "Accessibility Service",
                subtitle = "Read active screen UI tree & gestures",
                isGranted = isAccessibilityEnabled
            ) {
                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
            }

            // 4. Display Over Apps
            PermissionRow(
                icon = Icons.Default.Layers,
                title = "Display Over Apps",
                subtitle = "Floating Arc-Reactor HUD",
                isGranted = hasOverlayPermission
            ) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                }
            }

            // 5. Microphone
            PermissionRow(
                icon = Icons.Default.Mic,
                title = "Microphone",
                subtitle = "Real-time 16kHz voice streaming",
                isGranted = hasAudioPermission
            ) {
                audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }

            // 6. Notification Intelligence (OTP detection, Read & Reply)
            PermissionRow(
                icon = Icons.Default.NotificationsActive,
                title = "Notification Intelligence",
                subtitle = if (isNotificationAccessGranted) "Active (Inline replies, OTP interception & reading)" else "Tap to enable notification listener for messages & OTPs",
                isGranted = isNotificationAccessGranted
            ) {
                context.startActivity(TWNotificationListenerService.createNotificationSettingsIntent())
            }

            // 7. Telecom Authority (Phone Calls, Contacts, SMS)
            PermissionRow(
                icon = Icons.Default.PhoneInTalk,
                title = "Telecom Authority",
                subtitle = if (hasTelecomPermissions) "Active (Phone calls, contact directory, SMS)" else "Tap to authorize phone calling, contacts & SMS",
                isGranted = hasTelecomPermissions
            ) {
                telecomPermissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.CALL_PHONE,
                        Manifest.permission.READ_PHONE_STATE,
                        Manifest.permission.READ_CALL_LOG,
                        Manifest.permission.ANSWER_PHONE_CALLS,
                        Manifest.permission.READ_CONTACTS,
                        Manifest.permission.SEND_SMS
                    )
                )
            }

            // 8. Camera Optic Vision (Look at real world)
            PermissionRow(
                icon = Icons.Default.CameraAlt,
                title = "Camera Optic Vision",
                subtitle = if (hasCameraPermission) "Active (Real-world object & document perception)" else "Tap to authorize camera for 'TW look at this'",
                isGranted = hasCameraPermission
            ) {
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }

            // 9. Official Android Extend Unlock / Smart Lock shortcut (hands-free morning tasks at home)
            PermissionRow(
                icon = Icons.Default.LockOpen,
                title = "Extend Unlock (Smart Lock)",
                subtitle = "Set Home/Trusted Device in Android Security so morning WhatsApp tasks run hands-free",
                isGranted = false
            ) {
                try {
                    context.startActivity(
                        Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    )
                } catch (_: Exception) {
                    Toast.makeText(context, "Open Phone Settings → Security → Extend Unlock", Toast.LENGTH_LONG).show()
                }
            }

            if (agentEnabled) {
                Spacer(Modifier.height(8.dp))
                Box(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                        .background(if (allReady) TWSuccess.copy(alpha = 0.1f) else TWError.copy(alpha = 0.1f))
                        .padding(12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        if (allReady) "✅ All set! Tap floating bubble to speak." else "⚠️ Grant all permissions above.",
                        fontSize = 13.sp, color = if (allReady) TWSuccess else TWError, textAlign = TextAlign.Center
                    )
                }
            }

            Spacer(Modifier.height(24.dp))

            }
            if (selectedFolder == "ai") {
                SectionHeader("AI & API SETTINGS", Icons.Default.Tune)
                Spacer(Modifier.height(8.dp))

                ProviderApiCard(
                    providerId = "gemini",
                    title = "Gemini API",
                    initialApiKey = geminiApiKey,
                    apiUrl = "https://aistudio.google.com/apikey",
                    onSave = { key ->
                        geminiApiKey = key
                        SecureKeyStore.saveGeminiApiKey(context, key)
                    }
                )

                ProviderApiCard(
                    providerId = "groq",
                    title = "Groq API",
                    initialApiKey = SecureKeyStore.getGroqApiKey(context) ?: "",
                    apiUrl = "https://console.groq.com/keys",
                    onSave = { key ->
                        SecureKeyStore.saveGroqApiKey(context, key)
                    }
                )

                ProviderApiCard(
                    providerId = "openrouter",
                    title = "OpenRouter API",
                    initialApiKey = SecureKeyStore.getOpenRouterApiKey(context) ?: "",
                    apiUrl = "https://openrouter.ai/keys",
                    onSave = { key ->
                        SecureKeyStore.saveOpenRouterApiKey(context, key)
                    }
                )

                Spacer(Modifier.height(12.dp))
                SectionHeader("Gemini Live Settings", Icons.Default.SettingsVoice)

                Surface(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = accent.darkCard,
                    border = BorderStroke(1.dp, accent.border)
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            "Live Model",
                            fontSize = 12.sp,
                            color = DarkOnSurfaceVariant,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(Modifier.height(6.dp))
                        ExposedDropdownMenuBox(
                            expanded = geminiModelExpanded,
                            onExpandedChange = { geminiModelExpanded = it }
                        ) {
                            OutlinedTextField(
                                value = geminiModels.find { it.first == geminiModel }?.second ?: geminiModel,
                                onValueChange = {},
                                readOnly = true,
                                trailingIcon = {
                                    ExposedDropdownMenuDefaults.TrailingIcon(expanded = geminiModelExpanded)
                                },
                                modifier = Modifier.fillMaxWidth().menuAnchor(
                                    MenuAnchorType.PrimaryNotEditable, true
                                ),
                                shape = RoundedCornerShape(12.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = TWPrimary,
                                    unfocusedBorderColor = DarkSurfaceVariant
                                )
                            )
                            ExposedDropdownMenu(
                                expanded = geminiModelExpanded,
                                onDismissRequest = { geminiModelExpanded = false }
                            ) {
                                geminiModels.forEach { (modelId, modelLabel) ->
                                    DropdownMenuItem(
                                        text = { Text(modelLabel) },
                                        onClick = {
                                            geminiModel = modelId
                                            SecureKeyStore.setGeminiLiveModel(context, modelId)
                                            geminiModelExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
                SectionHeader("Chat Model Configuration", Icons.Default.Psychology)

                SettingsRow(
                    Icons.Default.AutoAwesome,
                    "Primary Model",
                    primaryModel.ifEmpty { selectedProvider.defaultModel },
                    TWSecondary
                ) {
                    modelPickerTarget = "primary"
                    showModelPicker = true
                }

                SettingsRow(
                    Icons.Default.SwapHoriz,
                    "Fallback Model",
                    fallbackModel.ifEmpty { selectedProvider.defaultFallbackModel },
                    TWAccent
                ) {
                    modelPickerTarget = "fallback"
                    showModelPicker = true
                }
            }

            if (selectedFolder == "butler") {
            SectionHeader("Iron Man Butler Controls", Icons.Default.RecordVoiceOver)

            SwitchRow(
                icon = Icons.Default.Mic,
                title = "Always-On 'Hey TW' Wake Word",
                subtitle = "Summon TW hands-free by speaking 'Hey TW' anytime",
                checked = wakeWordEnabled,
                iconColor = TWAccent
            ) { enabled ->
                wakeWordEnabled = enabled
                SecureKeyStore.setWakeWordEnabled(context, enabled)
                Toast.makeText(context, if (enabled) "Wake word listener activated" else "Wake word deactivated", Toast.LENGTH_SHORT).show()
            }

            SwitchRow(
                icon = Icons.Default.GraphicEq,
                title = "Marvel Sci-Fi Sound Effects",
                subtitle = "HUD bootup hum, repulsor action chirp & confirmation tones",
                checked = soundEffectsEnabled,
                iconColor = TWSecondary
            ) { enabled ->
                soundEffectsEnabled = enabled
                SecureKeyStore.setSoundEffectsEnabled(context, enabled)
                if (enabled) {
                    SoundEffectsManager.playWakeSound()
                }
            }

            var smsFallback by remember { mutableStateOf(SecureKeyStore.isSmsFallbackWhenLockedEnabled(context)) }
            SwitchRow(
                icon = Icons.Default.Sms,
                title = "SMS Auto-Fallback (When Locked)",
                subtitle = "If phone is locked at scheduled WhatsApp task time, send SMS automatically",
                checked = smsFallback,
                iconColor = accent.secondary
            ) { enabled ->
                smsFallback = enabled
                SecureKeyStore.setSmsFallbackWhenLockedEnabled(context, enabled)
            }

            var runOnUnlock by remember { mutableStateOf(SecureKeyStore.isAutoRunOnUnlockEnabled(context)) }
            SwitchRow(
                icon = Icons.Default.LockOpen,
                title = "Auto-Run Pending Tasks on Unlock",
                subtitle = "Run waiting scheduled tasks automatically as soon as you unlock the phone",
                checked = runOnUnlock,
                iconColor = TWAccent
            ) { enabled ->
                runOnUnlock = enabled
                SecureKeyStore.setAutoRunOnUnlockEnabled(context, enabled)
            }

            }

            if (selectedFolder == "announce") {
                SectionHeader("Announce Controls", Icons.Default.Campaign)

                val allAnnounceOn = autoReadMsgAnnounce || callAnnounceEnabled
                SwitchRow(
                    icon = Icons.Default.VolumeUp,
                    title = "Announce Toggle (All)",
                    subtitle = "Master switch to turn both call & message voice announcements on/off",
                    checked = allAnnounceOn,
                    iconColor = accent.primary
                ) { enabled ->
                    autoReadMsgAnnounce = enabled
                    callAnnounceEnabled = enabled
                    SecureKeyStore.setAutoReadDraftEnabled(context, enabled)
                    SecureKeyStore.setIncomingCallAnnouncerEnabled(context, enabled)
                }

                Spacer(Modifier.height(6.dp))

                SwitchRow(
                    icon = Icons.Default.PhoneInTalk,
                    title = "Call Announce",
                    subtitle = "Announce incoming caller name and ask whether to answer or decline",
                    checked = callAnnounceEnabled,
                    iconColor = TWSuccess
                ) { enabled ->
                    callAnnounceEnabled = enabled
                    SecureKeyStore.setIncomingCallAnnouncerEnabled(context, enabled)
                }

                SwitchRow(
                    icon = Icons.Default.NotificationsActive,
                    title = "Message Announce",
                    subtitle = "Read incoming messages aloud using Gemini TTS (phone TTS fallback)",
                    checked = autoReadMsgAnnounce,
                    iconColor = accent.secondary
                ) { enabled ->
                    autoReadMsgAnnounce = enabled
                    SecureKeyStore.setAutoReadDraftEnabled(context, enabled)
                }
            }


            if (selectedFolder == "theme") {
                SectionHeader("Appearances", Icons.Default.Palette)

                // Live animated Arc Reactor preview
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    shape = RoundedCornerShape(18.dp),
                    color = accent.darkBg,
                    border = BorderStroke(1.5.dp, accent.primary.copy(alpha = 0.55f))
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(modifier = Modifier.size(136.dp), contentAlignment = Alignment.Center) {
                            AndroidView(
                                factory = { ctx ->
                                    ArcReactorView(ctx).apply {
                                        setCoreStyle(coreStyle)
                                        setCoreColors(accent.primaryInt, accent.secondaryInt, accent.glowInt)
                                        setState(ArcReactorView.State.LISTENING)
                                    }
                                },
                                update = { view ->
                                    view.setCoreStyle(coreStyle)
                                    view.setCoreColors(accent.primaryInt, accent.secondaryInt, accent.glowInt)
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "${coreStyle.label}  •  ${accent.name}",
                            color = accent.primary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            coreStyle.subtitle,
                            color = DarkOnSurfaceVariant,
                            fontSize = 11.sp
                        )
                    }
                }

                Spacer(Modifier.height(4.dp))
                SectionHeader("Select Core (${CoreStyle.entries.size} Designs)", Icons.Default.Adjust)
                Spacer(Modifier.height(4.dp))

                CoreStyle.entries.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        pair.forEach { style ->
                            val selected = style == coreStyle
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable {
                                        onCoreStyleChange(style)
                                        TWThemeCatalog.saveCore(context, style)
                                        Toast.makeText(context, "Core: ${style.label}", Toast.LENGTH_SHORT).show()
                                    },
                                shape = RoundedCornerShape(14.dp),
                                color = if (selected) accent.primary.copy(alpha = 0.16f) else accent.darkCard,
                                border = BorderStroke(
                                    if (selected) 1.6.dp else 1.dp,
                                    if (selected) accent.primary else accent.border
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(modifier = Modifier.size(38.dp)) {
                                        CoreMiniPreview(
                                            style = style,
                                            primary = accent.primary,
                                            secondary = accent.secondary
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            style.label,
                                            color = if (selected) accent.primary else DarkOnSurface,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1
                                        )
                                        Text(
                                            if (selected) "Active ✓" else "Tap to use",
                                            color = if (selected) TWSuccess else DarkOnSurfaceVariant,
                                            fontSize = 9.5.sp
                                        )
                                    }
                                }
                            }
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }

                Spacer(Modifier.height(14.dp))
                SectionHeader("Select Color (${TWThemeCatalog.accents.size} Themes)", Icons.Default.ColorLens)
                Spacer(Modifier.height(4.dp))

                TWThemeCatalog.accents.chunked(3).forEach { trio ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        trio.forEach { swatch ->
                            val selected = swatch.id == accent.id
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable {
                                        onAccentChange(swatch)
                                        TWThemeCatalog.saveAccent(context, swatch)
                                    },
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) swatch.primary.copy(alpha = 0.2f) else accent.darkCard,
                                border = BorderStroke(
                                    if (selected) 1.8.dp else 1.dp,
                                    if (selected) swatch.primary else accent.border
                                )
                            ) {
                                Column(
                                    modifier = Modifier.padding(vertical = 10.dp, horizontal = 6.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    // 3-color combo swatch circle (Primary + Secondary + Dark Base)
                                    Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
                                        Box(
                                            modifier = Modifier
                                                .size(20.dp)
                                                .clip(CircleShape)
                                                .background(swatch.primary)
                                                .border(1.5.dp, Color.White.copy(alpha = 0.6f), CircleShape)
                                        )
                                        Box(
                                            modifier = Modifier
                                                .size(20.dp)
                                                .clip(CircleShape)
                                                .background(swatch.secondary)
                                                .border(1.5.dp, Color.White.copy(alpha = 0.5f), CircleShape)
                                        )
                                        Box(
                                            modifier = Modifier
                                                .size(20.dp)
                                                .clip(CircleShape)
                                                .background(swatch.darkCard)
                                                .border(1.5.dp, swatch.primary.copy(alpha = 0.5f), CircleShape)
                                        )
                                    }
                                    Spacer(Modifier.height(5.dp))
                                    Text(
                                        swatch.name,
                                        color = if (selected) swatch.primary else DarkOnSurface,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                        repeat(3 - trio.size) { Spacer(Modifier.weight(1f)) }
                    }
                }

                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = {
                        onThemeChange(true)
                        onCoreStyleChange(CoreStyle.MARK_VII)
                        onAccentChange(TWThemeCatalog.accents.first())
                        TWThemeCatalog.saveDark(context, true)
                        TWThemeCatalog.saveCore(context, CoreStyle.MARK_VII)
                        TWThemeCatalog.saveAccent(context, TWThemeCatalog.accents.first())
                        Toast.makeText(context, "Default Mark VII Cyan restored", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    border = BorderStroke(1.dp, accent.primary.copy(alpha = 0.6f))
                ) {
                    Text("Reset to Default Core & Color", color = accent.primary)
                }

                Spacer(Modifier.height(10.dp))
                SectionHeader("Voice Persona", Icons.Default.Mic)

                SettingsRow(
                    Icons.Default.GraphicEq,
                    TWStrings.s(appLanguage, "assistant_voice"),
                    "Current: $geminiVoice  •  Tap to select",
                    accent.primary
                ) { showVoiceDialog = true }
            }

            if (selectedFolder == "languages") {
                SectionHeader("Languages", Icons.Default.Language)

                SettingsRow(
                    Icons.Default.Translate,
                    TWStrings.s(appLanguage, "app_language"),
                    TWStrings.appLangLabel(appLanguage),
                    accent.primary
                ) { showAppLangDialog = true }

                SettingsRow(
                    Icons.Default.RecordVoiceOver,
                    TWStrings.s(appLanguage, "spoken_language"),
                    TWStrings.spokenLangLabel(spokenLanguage),
                    accent.secondary
                ) { showSpokenLangDialog = true }

                SettingsRow(
                    Icons.Default.Sms,
                    TWStrings.s(appLanguage, "message_language"),
                    TWStrings.messageLangLabel(messageLanguage),
                    accent.glow
                ) { showMsgLangDialog = true }
            }

            if (selectedFolder == "customize") {
                SectionHeader("Customize TW", Icons.Default.Tune)

                val personalityLabel = when (personalityId) {
                    "friendly" -> "Friendly"
                    "professional" -> "Professional"
                    "concise" -> "Concise"
                    "witty" -> "Witty"
                    "caring" -> "Caring"
                    "custom" -> "Custom"
                    else -> "Butler (Jarvis)"
                }
                SettingsRow(
                    Icons.Default.Psychology,
                    "Personality",
                    "Active: $personalityLabel  •  Tap to change tone & style",
                    accent.primary
                ) { showPersonalityDialog = true }

                if (personalityId == "custom") {
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        shape = RoundedCornerShape(16.dp),
                        color = accent.darkCard,
                        border = BorderStroke(1.dp, accent.border)
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Custom Personality Prompt", color = accent.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            OutlinedTextField(
                                value = customPersonalityText,
                                onValueChange = { customPersonalityText = it },
                                placeholder = { Text("Describe how TW should talk and behave...") },
                                minLines = 3,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp)
                            )
                            Button(
                                onClick = {
                                    SecureKeyStore.setCustomPersonality(context, customPersonalityText)
                                    Toast.makeText(context, "Custom personality saved", Toast.LENGTH_SHORT).show()
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = accent.primary),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Save Personality", color = Color.Black, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                val modeLabel = when (assistantModeId) {
                    "fast" -> "Fast Direct"
                    "deep" -> "Deep Thinking"
                    "autonomous" -> "Autonomous Hands-Free"
                    "coding" -> "Coding Expert"
                    "study" -> "Study / Tutor"
                    else -> "Balanced"
                }
                SettingsRow(
                    Icons.Default.Speed,
                    "Mode",
                    "Active: $modeLabel  •  Tap to switch behavior",
                    accent.secondary
                ) { showModeDialog = true }

                Spacer(Modifier.height(10.dp))
                SectionHeader("Memory from Other Platform", Icons.Default.Memory)

                Surface(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = accent.darkCard,
                    border = BorderStroke(1.dp, accent.border)
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Paste memories exported from ChatGPT, Gemini, Claude, or any AI app. TW will remember them across Voice Live and Chat.",
                            color = DarkOnSurfaceVariant,
                            fontSize = 11.5.sp
                        )
                        OutlinedTextField(
                            value = externalMemoryText,
                            onValueChange = { externalMemoryText = it },
                            placeholder = { Text("e.g. My name is Noor. I prefer short answers in Hinglish. I am building Android apps...") },
                            minLines = 5,
                            maxLines = 10,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp)
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    SecureKeyStore.setExternalMemory(context, externalMemoryText)
                                    Toast.makeText(context, "Memory saved (${externalMemoryText.trim().length} chars)", Toast.LENGTH_SHORT).show()
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = accent.primary),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Save Memory", color = Color.Black, fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(
                                onClick = {
                                    externalMemoryText = ""
                                    SecureKeyStore.setExternalMemory(context, "")
                                    Toast.makeText(context, "Imported memory cleared", Toast.LENGTH_SHORT).show()
                                },
                                border = BorderStroke(1.dp, accent.border)
                            ) {
                                Text("Clear", color = DarkOnSurfaceVariant)
                            }
                        }
                        if (externalMemoryText.isNotBlank()) {
                            Text(
                                "${externalMemoryText.trim().length} / 4000 characters used",
                                color = accent.primary,
                                fontSize = 10.5.sp
                            )
                        }
                    }
                }
            }

            if (showPersonalityDialog) {
                TWSelectionDialog(
                    title = "Select Personality",
                    accent = accent,
                    options = listOf(
                        Triple("butler", "Butler (Jarvis)", "Calm, refined, sharp & loyal assistant"),
                        Triple("friendly", "Friendly", "Warm, cheerful & conversational"),
                        Triple("professional", "Professional", "Formal, clear & executive"),
                        Triple("concise", "Concise", "Short, direct, zero fluff"),
                        Triple("witty", "Witty", "Clever & lightly humorous"),
                        Triple("caring", "Caring", "Gentle, patient & supportive"),
                        Triple("custom", "Custom", "Write your own personality prompt")
                    ),
                    selectedId = personalityId,
                    onSelect = { chosen ->
                        personalityId = chosen
                        SecureKeyStore.setPersonality(context, chosen)
                        showPersonalityDialog = false
                    },
                    onDismiss = { showPersonalityDialog = false }
                )
            }

            if (showModeDialog) {
                TWSelectionDialog(
                    title = "Select Mode",
                    accent = accent,
                    options = listOf(
                        Triple("balanced", "Balanced", "Smart mix of speed and accuracy"),
                        Triple("fast", "Fast Direct", "Quick replies & immediate action"),
                        Triple("deep", "Deep Thinking", "Careful step-by-step reasoning"),
                        Triple("autonomous", "Autonomous Hands-Free", "Full task automation with minimal talk"),
                        Triple("coding", "Coding Expert", "Clean, production-ready code focus"),
                        Triple("study", "Study / Tutor", "Clear explanations with simple examples")
                    ),
                    selectedId = assistantModeId,
                    onSelect = { chosen ->
                        assistantModeId = chosen
                        SecureKeyStore.setAssistantMode(context, chosen)
                        showModeDialog = false
                    },
                    onDismiss = { showModeDialog = false }
                )
            }

            // Custom App-Themed Dialogs for Voice & Languages
            if (showVoiceDialog) {
                TWSelectionDialog(
                    title = TWStrings.s(appLanguage, "select_voice"),
                    accent = accent,
                    options = geminiVoices.map { v ->
                        val desc = when (v) {
                            "Puck" -> "Upbeat, crisp & energetic"
                            "Charon" -> "Calm, deep & authoritative"
                            "Kore" -> "Warm, clear & natural"
                            "Fenrir" -> "Bold, confident & steady"
                            "Aoede" -> "Expressive & smooth"
                            "Zephyr" -> "Bright, light & friendly"
                            "Leda" -> "Gentle, composed & refined"
                            else -> "Balanced assistant voice"
                        }
                        Triple(v, v, desc)
                    },
                    selectedId = geminiVoice,
                    onSelect = { chosen ->
                        geminiVoice = chosen
                        SecureKeyStore.setGeminiVoice(context, chosen)
                        showVoiceDialog = false
                        Toast.makeText(context, "Voice set to $chosen", Toast.LENGTH_SHORT).show()
                    },
                    onDismiss = { showVoiceDialog = false }
                )
            }

            if (showAppLangDialog) {
                TWSelectionDialog(
                    title = TWStrings.s(appLanguage, "app_language"),
                    accent = accent,
                    options = listOf(
                        Triple("en", "English", "Clean default English interface"),
                        Triple("hi_roman", "Hindi (Roman)", "Hindi written in English letters"),
                        Triple("bn_roman", "Bangla (Roman)", "Bangla written in English letters")
                    ),
                    selectedId = appLanguage,
                    onSelect = { chosen ->
                        onAppLanguageChange(chosen)
                        showAppLangDialog = false
                    },
                    onDismiss = { showAppLangDialog = false }
                )
            }

            if (showSpokenLangDialog) {
                TWSelectionDialog(
                    title = TWStrings.s(appLanguage, "spoken_language"),
                    accent = accent,
                    options = listOf(
                        Triple("en", "English", "Assistant speaks English"),
                        Triple("hi", "Hindi", "Assistant speaks Hindi"),
                        Triple("bn", "Bangla", "Assistant speaks Bangla"),
                        Triple("ms", "Malay (Malaysian)", "Assistant speaks Bahasa Melayu")
                    ),
                    selectedId = spokenLanguage,
                    onSelect = { chosen ->
                        spokenLanguage = chosen
                        SecureKeyStore.setSpokenLanguage(context, chosen)
                        showSpokenLangDialog = false
                    },
                    onDismiss = { showSpokenLangDialog = false }
                )
            }

            if (showMsgLangDialog) {
                TWSelectionDialog(
                    title = TWStrings.s(appLanguage, "message_language"),
                    accent = accent,
                    options = listOf(
                        Triple("en", "English", "Auto-drafts & replies in English"),
                        Triple("hi_roman", "Hindi (Roman)", "Auto-drafts in Roman Hindi"),
                        Triple("bn_roman", "Bangla (Roman)", "Auto-drafts in Roman Bangla")
                    ),
                    selectedId = messageLanguage,
                    onSelect = { chosen ->
                        messageLanguage = chosen
                        SecureKeyStore.setMessageLanguage(context, chosen)
                        showMsgLangDialog = false
                    },
                    onDismiss = { showMsgLangDialog = false }
                )
            }

            Spacer(Modifier.height(40.dp))
            Text("TW • Created by TW Noor Kamal • with Gemini Live API", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center, fontSize = 12.sp, color = DarkOnSurfaceVariant.copy(alpha = 0.5f))
            Spacer(Modifier.height(24.dp))
        }
    }

    // ===== MODEL PICKER DIALOG =====
    if (showModelPicker) {
        ModelPickerDialog(
            context = context, providerId = selectedProviderId, target = modelPickerTarget,
            onSelect = { modelId ->
                if (modelPickerTarget == "primary") {
                    primaryModel = modelId; SecureKeyStore.setProviderPrimaryModel(context, selectedProviderId, modelId)
                } else {
                    fallbackModel = modelId; SecureKeyStore.setProviderFallbackModel(context, selectedProviderId, modelId)
                }
                showModelPicker = false
            },
            onDismiss = { showModelPicker = false }
        )
    }
}

// =============================================================================
// === Reusable Components ===
// =============================================================================

@Composable
private fun ProviderApiCard(
    providerId: String,
    title: String,
    initialApiKey: String,
    apiUrl: String,
    onSave: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var apiKey by remember(providerId) { mutableStateOf(initialApiKey) }
    var connected by remember(providerId, apiKey) { mutableStateOf(false) }
    var testing by remember(providerId) { mutableStateOf(false) }

    Surface(
        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
        shape = RoundedCornerShape(16.dp),
        color = TWThemeCatalog.activeAccent.darkCard,
        border = BorderStroke(1.dp, TWThemeCatalog.activeAccent.border)
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = DarkOnSurface
            )
            Spacer(Modifier.height(8.dp))

            OutlinedTextField(
                value = apiKey,
                onValueChange = {
                    apiKey = it
                    onSave(it)
                },
                placeholder = { Text("Enter API key...") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = TWPrimary,
                    unfocusedBorderColor = DarkSurfaceVariant
                )
            )

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    modifier = Modifier.weight(1f),
                    onClick = {
                        try {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(apiUrl)).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                            )
                        } catch (_: Exception) {
                            Toast.makeText(context, "Could not open API page", Toast.LENGTH_SHORT).show()
                        }
                    }
                ) {
                    Text("Get API")
                }

                if (connected) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = TWSuccess
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Connected", color = TWSuccess, fontWeight = FontWeight.Bold)
                    }
                } else {
                    Button(
                        modifier = Modifier.weight(1f),
                        enabled = !testing && apiKey.isNotBlank(),
                        onClick = {
                            onSave(apiKey.trim())
                            scope.launch {
                                testing = true
                                connected = false
                                val models = try {
                                    GroqApiClient.fetchAvailableModels(context, providerId)
                                } catch (_: Exception) {
                                    emptyList()
                                }
                                connected = models.isNotEmpty()
                                testing = false
                                Toast.makeText(
                                    context,
                                    if (connected) "$title connected successfully"
                                    else "$title connection failed. Check the API key.",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    ) {
                        if (testing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Text("API Connect Test")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TWSelectionDialog(
    title: String,
    accent: ThemeAccent,
    options: List<Triple<String, String, String>>,
    selectedId: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            color = accent.darkBg,
            border = BorderStroke(1.5.dp, accent.primary.copy(alpha = 0.7f))
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        title.uppercase(),
                        color = accent.primary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 1.4.sp,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = DarkOnSurfaceVariant)
                    }
                }

                options.forEach { (id, label, subtitle) ->
                    val active = id == selectedId
                    Surface(
                        modifier = Modifier.fillMaxWidth().clickable { onSelect(id) },
                        shape = RoundedCornerShape(14.dp),
                        color = if (active) accent.primary.copy(alpha = 0.16f) else accent.darkCard,
                        border = BorderStroke(
                            if (active) 1.5.dp else 1.dp,
                            if (active) accent.primary else accent.border
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    label,
                                    color = if (active) accent.primary else DarkOnSurface,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(subtitle, color = DarkOnSurfaceVariant, fontSize = 11.sp)
                            }
                            if (active) {
                                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = accent.secondary, modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CoreMiniPreview(
    style: CoreStyle,
    primary: Color,
    secondary: Color
) {
    androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val r = (minOf(cx, cy) * 0.90f).coerceAtLeast(4f)
        val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = (r * 0.11f).coerceAtLeast(1.8f))

        drawCircle(color = Color(0xFF0A1220), radius = r)
        drawCircle(color = primary.copy(alpha = 0.85f), radius = r - 1f, style = stroke)

        when (style) {
            CoreStyle.MARK_VII, CoreStyle.TURBINE_16 -> {
                val n = if (style == CoreStyle.MARK_VII) 10 else 16
                val slant = if (style == CoreStyle.MARK_VII) 0.0 else 0.35
                for (i in 0 until n) {
                    val a1 = i * 2.0 * Math.PI / n
                    val a2 = a1 + slant
                    drawLine(
                        color = primary,
                        start = androidx.compose.ui.geometry.Offset(
                            cx + (r * 0.45f * kotlin.math.cos(a1)).toFloat(),
                            cy + (r * 0.45f * kotlin.math.sin(a1)).toFloat()
                        ),
                        end = androidx.compose.ui.geometry.Offset(
                            cx + (r * 0.78f * kotlin.math.cos(a2)).toFloat(),
                            cy + (r * 0.78f * kotlin.math.sin(a2)).toFloat()
                        ),
                        strokeWidth = if (n == 10) r * 0.12f else r * 0.07f
                    )
                }
            }
            CoreStyle.NANO_TRI, CoreStyle.HEX_MATRIX, CoreStyle.DIAMOND_CUT -> {
                val sides = when (style) {
                    CoreStyle.NANO_TRI -> 3
                    CoreStyle.HEX_MATRIX -> 6
                    else -> 4
                }
                val p = androidx.compose.ui.graphics.Path()
                for (i in 0 until sides) {
                    val a = i * 2.0 * Math.PI / sides - Math.PI / 2.0
                    val x = cx + (r * 0.74f * kotlin.math.cos(a)).toFloat()
                    val y = cy + (r * 0.74f * kotlin.math.sin(a)).toFloat()
                    if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
                }
                p.close()
                drawPath(p, color = primary, style = stroke)
                val p2 = androidx.compose.ui.graphics.Path()
                for (i in 0 until sides) {
                    val a = i * 2.0 * Math.PI / sides - Math.PI / 2.0 + Math.PI / sides
                    val x = cx + (r * 0.52f * kotlin.math.cos(a)).toFloat()
                    val y = cy + (r * 0.52f * kotlin.math.sin(a)).toFloat()
                    if (i == 0) p2.moveTo(x, y) else p2.lineTo(x, y)
                }
                p2.close()
                drawPath(p2, color = secondary, style = stroke)
            }
            CoreStyle.ATOM_ORBIT, CoreStyle.INFINITY_RING -> {
                drawOval(
                    color = primary,
                    topLeft = androidx.compose.ui.geometry.Offset(cx - r * 0.76f, cy - r * 0.30f),
                    size = androidx.compose.ui.geometry.Size(r * 1.52f, r * 0.60f),
                    style = stroke
                )
                drawOval(
                    color = secondary,
                    topLeft = androidx.compose.ui.geometry.Offset(cx - r * 0.30f, cy - r * 0.76f),
                    size = androidx.compose.ui.geometry.Size(r * 0.60f, r * 1.52f),
                    style = stroke
                )
            }
            CoreStyle.CROSSHAIR -> {
                drawCircle(color = primary, radius = r * 0.65f, style = stroke)
                for (i in 0 until 4) {
                    val a = i * Math.PI / 2.0
                    drawLine(
                        color = secondary,
                        start = androidx.compose.ui.geometry.Offset(
                            cx + (r * 0.42f * kotlin.math.cos(a)).toFloat(),
                            cy + (r * 0.42f * kotlin.math.sin(a)).toFloat()
                        ),
                        end = androidx.compose.ui.geometry.Offset(
                            cx + (r * 0.85f * kotlin.math.cos(a)).toFloat(),
                            cy + (r * 0.85f * kotlin.math.sin(a)).toFloat()
                        ),
                        strokeWidth = r * 0.1f
                    )
                }
            }
            CoreStyle.PULSE_WAVE -> {
                drawCircle(color = primary, radius = r * 0.74f, style = stroke)
                drawCircle(color = secondary, radius = r * 0.52f, style = stroke)
            }
            CoreStyle.STAR_NOVA -> {
                val p = androidx.compose.ui.graphics.Path()
                for (i in 0 until 16) {
                    val rad = if (i % 2 == 0) r * 0.80f else r * 0.42f
                    val a = i * Math.PI / 8.0
                    val x = cx + (rad * kotlin.math.cos(a)).toFloat()
                    val y = cy + (rad * kotlin.math.sin(a)).toFloat()
                    if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
                }
                p.close()
                drawPath(p, color = primary, style = stroke)
            }
            CoreStyle.SPLIT_SHIELD -> {
                drawArc(
                    color = primary, startAngle = -40f, sweepAngle = 110f, useCenter = false,
                    topLeft = androidx.compose.ui.geometry.Offset(cx - r * 0.72f, cy - r * 0.72f),
                    size = androidx.compose.ui.geometry.Size(r * 1.44f, r * 1.44f), style = stroke
                )
                drawArc(
                    color = secondary, startAngle = 140f, sweepAngle = 110f, useCenter = false,
                    topLeft = androidx.compose.ui.geometry.Offset(cx - r * 0.72f, cy - r * 0.72f),
                    size = androidx.compose.ui.geometry.Size(r * 1.44f, r * 1.44f), style = stroke
                )
            }
            CoreStyle.BINARY_DOTS -> {
                for (i in 0 until 12) {
                    val a = i * 2.0 * Math.PI / 12.0
                    drawCircle(
                        color = if (i % 3 == 0) secondary else primary,
                        radius = r * 0.11f,
                        center = androidx.compose.ui.geometry.Offset(
                            cx + (r * 0.68f * kotlin.math.cos(a)).toFloat(),
                            cy + (r * 0.68f * kotlin.math.sin(a)).toFloat()
                        )
                    )
                }
            }
        }
        drawCircle(color = Color.White, radius = r * 0.22f)
    }
}

@Composable
private fun SectionHeader(text: String, icon: ImageVector) {
    val active = TWThemeCatalog.activeAccent
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 12.dp, top = 8.dp)) {
        Icon(icon, null, tint = active.primary, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(text.uppercase(), fontWeight = FontWeight.Bold, fontSize = 12.sp, letterSpacing = 2.sp, color = active.primary)
    }
}

@Composable
private fun SettingsRow(icon: ImageVector, title: String, subtitle: String, iconColor: Color, onClick: () -> Unit) {
    val active = TWThemeCatalog.activeAccent
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        shape = RoundedCornerShape(16.dp),
        color = active.darkCard,
        border = BorderStroke(1.dp, active.border)
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(iconColor.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = iconColor, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.Medium, fontSize = 15.sp, color = DarkOnSurface)
                Text(subtitle, fontSize = 12.sp, color = DarkOnSurfaceVariant, maxLines = 1)
            }
            Icon(Icons.Default.ChevronRight, null, tint = DarkOnSurfaceVariant.copy(alpha = 0.5f), modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun PermissionRow(icon: ImageVector, title: String, subtitle: String, isGranted: Boolean, onClick: () -> Unit) {
    val active = TWThemeCatalog.activeAccent
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        shape = RoundedCornerShape(16.dp),
        color = active.darkCard,
        border = BorderStroke(1.dp, if (isGranted) StarkGreen.copy(alpha = 0.35f) else active.border)
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(12.dp))
                    .background(if (isGranted) StarkGreen.copy(alpha = 0.15f) else active.secondary.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center
            ) { Icon(icon, null, tint = if (isGranted) StarkGreen else active.secondary, modifier = Modifier.size(20.dp)) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.Medium, fontSize = 15.sp, color = DarkOnSurface)
                Text(subtitle, fontSize = 12.sp, color = DarkOnSurfaceVariant)
            }
            if (isGranted) {
                Box(Modifier.size(28.dp).clip(CircleShape).background(StarkGreen.copy(alpha = 0.2f)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Check, null, tint = StarkGreen, modifier = Modifier.size(16.dp))
                }
            } else {
                Box(Modifier.clip(RoundedCornerShape(8.dp)).background(active.primary).padding(horizontal = 14.dp, vertical = 6.dp)) {
                    Text("Grant", color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun SwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    iconColor: Color = TWThemeCatalog.activeAccent.primary,
    onCheckedChange: (Boolean) -> Unit
) {
    val active = TWThemeCatalog.activeAccent
    Surface(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        shape = RoundedCornerShape(16.dp),
        color = active.darkCard,
        border = BorderStroke(1.dp, active.border)
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(12.dp))
                    .background(iconColor.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, tint = iconColor, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.Medium, fontSize = 15.sp, color = DarkOnSurface)
                Text(subtitle, fontSize = 12.sp, color = DarkOnSurfaceVariant)
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = active.primary,
                    uncheckedTrackColor = DarkSurfaceVariant
                )
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelPickerDialog(context: Context, providerId: String, target: String, onSelect: (String) -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var models by remember { mutableStateOf<List<ModelInfo>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var searchQuery by remember { mutableStateOf("") }
    var showFreeOnly by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        scope.launch { isLoading = true; models = GroqApiClient.fetchAvailableModels(context, providerId); isLoading = false }
    }

    val filteredModels = models.filter { model ->
        (searchQuery.isEmpty() || model.id.contains(searchQuery, ignoreCase = true) || model.name.contains(searchQuery, ignoreCase = true)) &&
        (!showFreeOnly || model.isFree)
    }

    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(if (target == "primary") "Primary Model" else "Fallback Model") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 450.dp)) {
                OutlinedTextField(value = searchQuery, onValueChange = { searchQuery = it }, placeholder = { Text("Search models...") },
                    singleLine = true, leadingIcon = { Icon(Icons.Default.Search, null) }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp))
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = showFreeOnly, onCheckedChange = { showFreeOnly = it })
                    Text("Free only", fontSize = 14.sp)
                    Spacer(Modifier.weight(1f))
                    Text("${filteredModels.size} models", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(8.dp))
                if (isLoading) {
                    Box(Modifier.fillMaxWidth().height(100.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                } else if (filteredModels.isEmpty()) {
                    Box(Modifier.fillMaxWidth().height(100.dp), contentAlignment = Alignment.Center) {
                        Text("No models found\nCheck API key", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                        items(filteredModels) { model ->
                            Surface(onClick = { onSelect(model.id) }, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(model.name.take(40), fontWeight = FontWeight.Medium, fontSize = 13.sp, maxLines = 1)
                                        Text(model.id, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                    }
                                    if (model.isFree) {
                                        Surface(shape = RoundedCornerShape(6.dp), color = TWSuccess.copy(alpha = 0.15f)) {
                                            Text("FREE", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = TWSuccess, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        dismissButton = {}
    )
}

// =============================================================================
// === Helpers ===
// =============================================================================

private fun checkAccessibilityEnabled(context: Context): Boolean = m8.tw.noorkamal.tw.system.TWServiceLauncher.isAccessibilityEnabled(context)

private fun startBubbleService(context: Context) = m8.tw.noorkamal.tw.system.TWServiceLauncher.startBubbleService(context)

private fun stopBubbleService(context: Context) = m8.tw.noorkamal.tw.system.TWServiceLauncher.stopBubbleService(context)
