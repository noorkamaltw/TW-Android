package m8.tw.noorkamal.tw.ui

import m8.tw.noorkamal.tw.AgentSettingsScreen
import androidx.compose.ui.window.Dialog
import android.app.Activity
import android.media.projection.MediaProjectionManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import m8.tw.noorkamal.tw.service.ScreenShareService
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import m8.tw.noorkamal.tw.DashboardChatBridge
import m8.tw.noorkamal.tw.audio.SoundEffectsManager
import m8.tw.noorkamal.tw.receiver.TWDeviceAdminReceiver
import m8.tw.noorkamal.tw.security.SecureKeyStore
import m8.tw.noorkamal.tw.service.TWNotificationListenerService
import m8.tw.noorkamal.tw.system.TWServiceLauncher
import m8.tw.noorkamal.tw.system.ShizukuBridge
import m8.tw.noorkamal.tw.system.SystemTelemetry
import m8.tw.noorkamal.tw.ui.theme.*
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.*

/**
 * StarkDashboardScreen — Authentic Iron Man Holographic Command Deck.
 *
 * Visual Features:
 * - Real-time Mark armor diagnostic HUD telemetry
 * - Interactive central Arc Reactor with rotating electromagnetic coils
 * - Live telemetry matrix (Battery, Thermals, RAM, Neural Link, ADB Shell)
 * - 8-Node Authority Matrix with luminous status beacons
 * - Tactical Action Deck (Voice link, Optic scan, Lockdown, Protocols)
 */
@Composable
fun StarkDashboardScreen(
    onNavigateToProtocols: () -> Unit,
    onNavigateToSettings: () -> Unit,
    onNavigateToSettingsFolder: (String) -> Unit = { onNavigateToSettings() },
    onNavigateToChat: () -> Unit,
    isDarkTheme: Boolean,
    onThemeChange: (Boolean) -> Unit,
    coreStyle: CoreStyle = TWThemeCatalog.activeCoreStyle,
    onCoreStyleChange: (CoreStyle) -> Unit = {},
    accent: ThemeAccent = TWThemeCatalog.activeAccent,
    onAccentChange: (ThemeAccent) -> Unit = {},
    appLanguage: String = "en"
) {
    val context = LocalContext.current
    var isCameraActive by remember { mutableStateOf(false) }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        isCameraActive = granted
        if (!granted) {
            Toast.makeText(context, "Camera permission is required", Toast.LENGTH_SHORT).show()
        }
    }


    var isScreenSharing by remember { mutableStateOf(ScreenShareService.isRunning) }

    val screenShareLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val serviceIntent = Intent(context, ScreenShareService::class.java).apply {
                action = ScreenShareService.ACTION_START
                putExtra(ScreenShareService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenShareService.EXTRA_DATA, data)
            }
            try {
                ContextCompat.startForegroundService(context, serviceIntent)
            } catch (e: Exception) {
                Toast.makeText(context, "Could not start screen sharing: ${e.message}", Toast.LENGTH_LONG).show()
            }
        } else {
            Toast.makeText(context, "Screen sharing permission was not granted", Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            isScreenSharing = ScreenShareService.isRunning
            delay(500)
        }
    }

    val chatMessages by DashboardChatBridge.messages.collectAsState()
    val coreStatus by DashboardChatBridge.coreStatus.collectAsState()
    val chatScrollState = rememberScrollState()

    LaunchedEffect(chatMessages.size) {
        val wasNearBottom = chatScrollState.maxValue - chatScrollState.value < 100
        if (wasNearBottom) {
            withFrameNanos { }
            chatScrollState.animateScrollTo(chatScrollState.maxValue)
        }
    }

    // Keep Initialize button status updated
    var isBubbleActive by remember { mutableStateOf(TWServiceLauncher.isBubbleRunning()) }

    LaunchedEffect(Unit) {
        while (true) {
            isBubbleActive = TWServiceLauncher.isBubbleRunning()
            delay(1000)
        }
    }

    // Authorities check
    val hasShizuku = ShizukuBridge.hasShizukuPermission()
    val hasAdmin = TWDeviceAdminReceiver.isDeviceAdminActive(context)
    val hasAccessibility = TWServiceLauncher.isAccessibilityEnabled(context)
    val hasOverlay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Settings.canDrawOverlays(context) else true
    val hasAudio = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val hasNotifs = TWNotificationListenerService.isNotificationAccessGranted(context)
    val hasTelecom = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
    val hasCamera = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    val authoritiesGrantedCount = listOf(hasShizuku, hasAdmin, hasAccessibility, hasOverlay, hasAudio, hasNotifs, hasTelecom, hasCamera).count { it }

    val infiniteTransition = rememberInfiniteTransition(label = "hudPulse")
    val gridAlpha by infiniteTransition.animateFloat(
        initialValue = 0.03f,
        targetValue = 0.08f,
        animationSpec = infiniteRepeatable(tween(3000, easing = LinearEasing), RepeatMode.Reverse),
        label = "gridAlpha"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .background(if (isDarkTheme) accent.darkBg else MaterialTheme.colorScheme.background)
            .drawBehind {
                // Subtle holographic grid lines
                val step = 40.dp.toPx()
                for (x in 0..(size.width / step).toInt()) {
                    drawLine(
                        color = accent.primary.copy(alpha = gridAlpha),
                        start = Offset(x * step, 0f),
                        end = Offset(x * step, size.height),
                        strokeWidth = 1f
                    )
                }
                for (y in 0..(size.height / step).toInt()) {
                    drawLine(
                        color = accent.primary.copy(alpha = gridAlpha),
                        start = Offset(0f, y * step),
                        end = Offset(size.width, y * step),
                        strokeWidth = 1f
                    )
                }
            }
            .imePadding()
            .padding(horizontal = 20.dp, vertical = 16.dp)
    ) {
        // =====================================================================
// === 1. TOP TW STATUS HEADER ===
        // =====================================================================
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(accent.darkCard)
                        .border(2.dp, accent.primary, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(39.dp)
                            .border(1.dp, accent.secondary, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "TW",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Black,
                            fontStyle = FontStyle.Italic,
                            color = accent.primary,
                            letterSpacing = (-1).sp
                        )
                    }
                    Text(
                        text = "♛",
                        fontSize = 11.sp,
                        color = accent.secondary,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 2.dp, y = (-3).dp)
                    )
                }

                Spacer(Modifier.width(10.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "TW NOOR KAMAL",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Black,
                        fontStyle = FontStyle.Italic,
                        letterSpacing = 0.4.sp,
                        color = accent.primary,
                        maxLines = 1,
                        softWrap = false
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "PERSONAL AI SYSTEM",
                        fontSize = 8.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.3.sp,
                        color = accent.secondary,
                        maxLines = 1,
                        softWrap = false
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = "MADE BY TW NOOR KAMAL",
                        fontSize = 7.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 0.8.sp,
                        color = DarkOnSurfaceVariant,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onNavigateToSettings,
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = "Settings",
                        tint = accent.primary,
                        modifier = Modifier.size(24.dp)
                    )
                }
                IconButton(
                    onClick = { Toast.makeText(context, "Profile section coming in a future update", Toast.LENGTH_SHORT).show() },
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.AccountCircle,
                        contentDescription = "Profile",
                        tint = accent.secondary,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }
        }

        Spacer(Modifier.height(24.dp))


        // =====================================================================
        // === 2. CENTERPIECE: HOLOGRAPHIC ARC REACTOR CORE ===
        // =====================================================================
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(
                    Brush.radialGradient(
                        colors = listOf(accent.darkSurface, accent.darkCard, accent.darkBg),
                        radius = 600f
                    )
                )
                .border(1.dp, accent.border, RoundedCornerShape(24.dp))
                .padding(vertical = 28.dp, horizontal = 20.dp),
            contentAlignment = Alignment.Center
        ) {
            if (isCameraActive) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(240.dp)
                        .clip(RoundedCornerShape(16.dp))
                ) {
                    TwCameraPreview(modifier = Modifier.fillMaxSize())
                }
            } else {
Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                // Interactive Arc Reactor View
                Box(
                    modifier = Modifier
                        .size(170.dp)
                        .clickable {
                            SoundEffectsManager.playWakeSound()
                            if (!isBubbleActive) {
                                TWServiceLauncher.startBubbleService(context)
                                DashboardChatBridge.updateCoreStatus("LISTENING")
                                isBubbleActive = true
                                Toast.makeText(context, "Arc Reactor Engaged, Sir", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, "TW is actively listening, Sir", Toast.LENGTH_SHORT).show()
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    AndroidView(
                        factory = { ctx ->
                            ArcReactorView(ctx).apply {
                                setCoreStyle(coreStyle)
                                setCoreColors(accent.primaryInt, accent.secondaryInt, accent.glowInt)
                                setState(if (isBubbleActive) ArcReactorView.State.LISTENING else ArcReactorView.State.IDLE)
                            }
                        },
                        update = { view ->
                            view.setCoreStyle(coreStyle)
                            view.setCoreColors(accent.primaryInt, accent.secondaryInt, accent.glowInt)
                            view.setState(if (isBubbleActive) ArcReactorView.State.LISTENING else ArcReactorView.State.IDLE)
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }

                Spacer(Modifier.height(18.dp))

                Text(
                    text = if (isBubbleActive) coreStatus else TWStrings.s(appLanguage, "tap_init"),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 2.sp,
                    color = if (isBubbleActive) accent.primary else accent.secondary
                )

                Spacer(Modifier.height(4.dp))

                Text(
                    text = if (isBubbleActive) TWStrings.s(appLanguage, "awaiting_cmd") else TWStrings.s(appLanguage, "tap_activate"),
                    fontSize = 12.sp,
                    color = DarkOnSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                Spacer(Modifier.height(16.dp))

                 
            }
            }
        }

Spacer(Modifier.height(20.dp))


        

        Spacer(Modifier.height(14.dp))

        // Dashboard conversation display
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            shape = RoundedCornerShape(18.dp),
            color = accent.darkCard.copy(alpha = 0.98f),
            border = BorderStroke(1.dp, accent.border)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(chatScrollState)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (chatMessages.isEmpty()) {
                    Text(
                        "YOUR CONVERSATION WITH TW WILL APPEAR HERE",
                        modifier = Modifier.fillMaxWidth().padding(vertical = 45.dp),
                        color = DarkOnSurfaceVariant,
                        fontSize = 10.sp,
                        textAlign = TextAlign.Center
                    )
                } else {
                    chatMessages.forEach { message ->
                        val isUser = message.sender.equals("You", ignoreCase = true)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
                        ) {
                            Surface(
                                modifier = Modifier.fillMaxWidth(0.88f),
                                shape = RoundedCornerShape(12.dp),
                                color = if (isUser) accent.primary.copy(alpha = 0.12f)
                                        else accent.darkBg,
                                border = BorderStroke(
                                    1.dp,
                                    if (isUser) accent.primary.copy(alpha = 0.35f)
                                    else accent.border
                                )
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(
                                        if (isUser) "YOU" else "TW",
                                        color = if (isUser) accent.primary else accent.secondary,
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        message.text,
                                        color = Color.White,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        var showSettingsStrip by remember { mutableStateOf(false) }
        var selectedDashboardSetting by remember { mutableStateOf<String?>(null) }

        AnimatedVisibility(
            visible = showSettingsStrip,
            enter = expandVertically(expandFrom = Alignment.Bottom) + fadeIn(tween(220)),
            exit = shrinkVertically(shrinkTowards = Alignment.Bottom) + fadeOut(tween(160))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .background(
                            Brush.horizontalGradient(
                                listOf(Color.Transparent, accent.primary, accent.secondary, accent.primary, Color.Transparent)
                            )
                        )
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(vertical = 7.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val categories = listOf(
                        Triple("authority", "Authority", Icons.Default.Shield),
                        Triple("ai", "AI Engine & API", Icons.Default.Bolt),
                        Triple("butler", "Butler", Icons.Default.RecordVoiceOver),
                        Triple("theme", "Appearances", Icons.Default.Palette),
                        Triple("customize", "Customize TW", Icons.Default.Tune)
                    )

                    categories.forEach { (key, label, symbol) ->
                        Surface(
                            onClick = { onNavigateToSettingsFolder(key) },
                            shape = RoundedCornerShape(12.dp),
                            color = accent.darkCard,
                            border = BorderStroke(1.dp, accent.primary.copy(alpha = 0.45f))
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 15.dp, vertical = 9.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    symbol,
                                    contentDescription = label,
                                    tint = accent.primary,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(Modifier.height(5.dp))
                                Text(
                                    label,
                                    color = DarkOnSurface,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center
        ) {
            IconButton(
                onClick = { showSettingsStrip = !showSettingsStrip }
            ) {
                Icon(
                    Icons.Default.Tune,
                    contentDescription = "Settings",
                    tint = accent.secondary,
                    modifier = Modifier.size(25.dp)
                )
            }
        }

        // Settings strip opens full-screen directly (no cramped popup dialog)
        Spacer(Modifier.height(4.dp))

        // Bottom navigation: HOME | CHAT | MIC | CAMERA | LIVE
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = accent.darkCard.copy(alpha = 0.98f),
            border = BorderStroke(1.dp, accent.border)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Surface(
                    onClick = {
                        chatScrollState.dispatchRawDelta(-chatScrollState.value.toFloat())
                    },
                    modifier = Modifier.weight(1f),
                    color = Color.Transparent,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(vertical = 7.dp)) {
                        Icon(Icons.Default.Home, "Home", tint = accent.primary, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.height(4.dp))
                        Text("HOME", fontSize = 8.sp, fontWeight = FontWeight.Bold, color = accent.primary)
                    }
                }

                Surface(
                    onClick = onNavigateToChat,
                    modifier = Modifier.weight(1f),
                    color = Color.Transparent,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(vertical = 7.dp)) {
                        Icon(Icons.Default.Chat, "Chat", tint = accent.primary, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.height(4.dp))
                        Text("CHAT", fontSize = 8.sp, fontWeight = FontWeight.Bold, color = accent.primary)
                    }
                }

                Surface(
                    onClick = {
                        SoundEffectsManager.playWakeSound()
                        if (isBubbleActive) {
                            TWServiceLauncher.stopBubbleService(context)
                            SecureKeyStore.setAgentEnabled(context, false)
                            DashboardChatBridge.updateCoreStatus("TAP TO INITIALIZE")
                            isBubbleActive = false
                        } else {
                            TWServiceLauncher.startBubbleService(context)
                            SecureKeyStore.setAgentEnabled(context, true)
                            DashboardChatBridge.updateCoreStatus("LISTENING")
                            isBubbleActive = true
                        }
                    },
                    modifier = Modifier.size(58.dp),
                    shape = CircleShape,
                    color = if (isBubbleActive) accent.primary.copy(alpha = 0.20f) else accent.secondary.copy(alpha = 0.16f),
                    border = BorderStroke(2.dp, if (isBubbleActive) accent.primary else accent.secondary)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Default.Mic,
                            "Toggle microphone",
                            tint = if (isBubbleActive) accent.primary else accent.secondary,
                            modifier = Modifier.size(29.dp)
                        )
                    }
                }

                Surface(
                    onClick = {
                        if (isCameraActive) {
                            isCameraActive = false
                        } else if (
                            ContextCompat.checkSelfPermission(
                                context, Manifest.permission.CAMERA
                            ) == PackageManager.PERMISSION_GRANTED
                        ) {
                            isCameraActive = true
                        } else {
                            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                        }
                    },
                    modifier = Modifier.weight(1f),
                    color = Color.Transparent,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(vertical = 7.dp)) {
                        Icon(Icons.Default.CameraAlt, "Camera", tint = accent.primary, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.height(4.dp))
                        Text(if (isCameraActive) "STOP" else "CAMERA", fontSize = 8.sp, fontWeight = FontWeight.Bold, color = accent.primary)
                    }
                }

                Surface(
                    onClick = {
                        if (isScreenSharing) {
                            val stopIntent = Intent(context, ScreenShareService::class.java).apply {
                                action = ScreenShareService.ACTION_STOP
                            }
                            context.startService(stopIntent)
                            isScreenSharing = false
                        } else {
                            val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                            screenShareLauncher.launch(manager.createScreenCaptureIntent())
                        }
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    color = Color.Transparent
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(vertical = 7.dp)
                    ) {
                        Icon(
                            Icons.Default.ScreenShare,
                            "Live screen sharing",
                            tint = if (isScreenSharing) accent.secondary else accent.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            if (isScreenSharing) "STOP LIVE" else "LIVE",
                            fontSize = 8.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isScreenSharing) accent.secondary else accent.primary
                        )
                    }
                }
            }
        }
        if (isScreenSharing) {
            Text(
                "SCREEN SHARING ACTIVE",
                modifier = Modifier.fillMaxWidth().padding(top = 5.dp),
                textAlign = TextAlign.Center,
                color = accent.primary,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold
            )
        }


        Spacer(Modifier.height(24.dp))
    
}
}

// =============================================================================
// === High-Tech HUD Components ===
// =============================================================================

@Composable
private fun TelemetryCard(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    label: String,
    value: String,
    detail: String,
    accentColor: Color
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = TWThemeCatalog.activeAccent.darkCard,
        border = BorderStroke(1.dp, TWThemeCatalog.activeAccent.border)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(accentColor.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(icon, null, tint = accentColor, modifier = Modifier.size(16.dp))
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = label,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    color = DarkOnSurfaceVariant
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = value,
                fontFamily = FontFamily.Monospace,
                fontSize = 17.sp,
                fontWeight = FontWeight.ExtraBold,
                color = DarkOnSurface
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = detail,
                fontSize = 11.sp,
                color = DarkOnSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun AuthorityPill(
    modifier: Modifier = Modifier,
    label: String,
    isActive: Boolean
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = if (isActive) StarkGreen.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.05f),
        border = BorderStroke(1.dp, if (isActive) StarkGreen.copy(alpha = 0.4f) else Color.White.copy(alpha = 0.1f))
    ) {
        Row(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(if (isActive) StarkGreen else StarkGold)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.5.sp,
                color = if (isActive) DarkOnSurface else DarkOnSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun TacticalButton(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    title: String,
    subtitle: String,
    tint: Color,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = TWThemeCatalog.activeAccent.darkCard,
        border = BorderStroke(1.dp, tint.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(tint.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column {
                Text(title, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp, letterSpacing = 1.sp, color = DarkOnSurface)
                Text(subtitle, fontSize = 10.sp, color = DarkOnSurfaceVariant)
            }
        }
    }
}


@Composable
private fun TwCameraPreview(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val previewView = remember {
        androidx.camera.view.PreviewView(context).apply {
            scaleType = androidx.camera.view.PreviewView.ScaleType.FILL_CENTER
            implementationMode = androidx.camera.view.PreviewView.ImplementationMode.COMPATIBLE
        }
    }

    DisposableEffect(previewView, lifecycleOwner) {
        val future = androidx.camera.lifecycle.ProcessCameraProvider.getInstance(context)
        var provider: androidx.camera.lifecycle.ProcessCameraProvider? = null

        future.addListener({
            runCatching {
                provider = future.get()
                val preview = androidx.camera.core.Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                provider?.unbindAll()
                provider?.bindToLifecycle(
                    lifecycleOwner,
                    androidx.camera.core.CameraSelector.DEFAULT_BACK_CAMERA,
                    preview
                )
            }.onFailure {
                android.util.Log.e("TWCamera", "Camera preview failed", it)
            }
        }, ContextCompat.getMainExecutor(context))

        onDispose {
            runCatching { provider?.unbindAll() }
        }
    }

    AndroidView(factory = { previewView }, modifier = modifier)
}
