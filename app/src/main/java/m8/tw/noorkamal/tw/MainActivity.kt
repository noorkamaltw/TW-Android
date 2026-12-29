package m8.tw.noorkamal.tw

import m8.tw.noorkamal.tw.task.TaskScheduler

import m8.tw.noorkamal.tw.ui.ChatPage

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.animation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import m8.tw.noorkamal.tw.system.ShizukuBridge
import m8.tw.noorkamal.tw.service.FloatingBubbleService
import m8.tw.noorkamal.tw.ui.StarkDashboardScreen
import m8.tw.noorkamal.tw.ui.theme.*

class MainActivity : ComponentActivity() {

    companion object {
        @Volatile
        var isAppForeground: Boolean = true
            private set
    }

    override fun onStart() {
        super.onStart()
        isAppForeground = true
        FloatingBubbleService.onAppVisibilityChanged(true)
    }

    override fun onStop() {
        isAppForeground = false
        FloatingBubbleService.onAppVisibilityChanged(false)
        super.onStop()
    }

    private val startupPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { /* Permissions applied; user can proceed immediately without digging into Settings. */ }

    private fun requestMissingRuntimePermissions() {
        val needed = buildList {
            listOf(
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.CAMERA,
                Manifest.permission.CALL_PHONE,
                Manifest.permission.READ_PHONE_STATE,
                Manifest.permission.READ_CALL_LOG,
                Manifest.permission.ANSWER_PHONE_CALLS,
                Manifest.permission.READ_CONTACTS,
                Manifest.permission.SEND_SMS
            ).forEach { perm ->
                if (ContextCompat.checkSelfPermission(this@MainActivity, perm) != PackageManager.PERMISSION_GRANTED) {
                    add(perm)
                }
            }
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (needed.isNotEmpty()) {
            startupPermissionLauncher.launch(needed.toTypedArray())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TaskScheduler.reschedulePending(this)

        // Initialize Shizuku ADB & Root Shell Bridge
        ShizukuBridge.init()
        requestMissingRuntimePermissions()

        enableEdgeToEdge()
        setContent {
            val initial = remember { TWThemeCatalog.load(this) }
            val darkThemeState = remember { mutableStateOf(initial.first) }
            val coreStyleState = remember { mutableStateOf(initial.second) }
            val accentState = remember { mutableStateOf(initial.third) }
            val appLangState = remember {
                mutableStateOf(m8.tw.noorkamal.tw.security.SecureKeyStore.getAppLanguage(this))
            }
            TWTheme(darkTheme = darkThemeState.value, accent = accentState.value) {
                StarkMainScreen(
                    isDarkTheme = darkThemeState.value,
                    onThemeChange = { enabled ->
                        darkThemeState.value = enabled
                        TWThemeCatalog.saveDark(this, enabled)
                    },
                    coreStyle = coreStyleState.value,
                    onCoreStyleChange = { core ->
                        coreStyleState.value = core
                        TWThemeCatalog.saveCore(this, core)
                    },
                    accent = accentState.value,
                    onAccentChange = { acc ->
                        accentState.value = acc
                        TWThemeCatalog.saveAccent(this, acc)
                    },
                    appLanguage = appLangState.value,
                    onAppLanguageChange = { lang ->
                        appLangState.value = lang
                        m8.tw.noorkamal.tw.security.SecureKeyStore.setAppLanguage(this, lang)
                    }
                )
            }
        }
    }
}

@Composable
fun StarkMainScreen(
    isDarkTheme: Boolean,
    onThemeChange: (Boolean) -> Unit,
    coreStyle: CoreStyle,
    onCoreStyleChange: (CoreStyle) -> Unit,
    accent: ThemeAccent,
    onAccentChange: (ThemeAccent) -> Unit,
    appLanguage: String,
    onAppLanguageChange: (String) -> Unit
) {
    // 0 = Command Deck, 1 = Full-Screen Settings, 2 = Chat / Task / Coding
    var currentTab by remember { mutableIntStateOf(0) }
    var settingsStartFolder by remember { mutableStateOf<String?>(null) }

    BackHandler(enabled = currentTab != 0) {
        currentTab = 0
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {}
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = paddingValues.calculateBottomPadding())
        ) {
            AnimatedContent(
                targetState = currentTab,
                transitionSpec = {
                    if (targetState > initialState) {
                        slideInHorizontally { width -> width } + fadeIn() togetherWith
                                slideOutHorizontally { width -> -width } + fadeOut()
                    } else {
                        slideInHorizontally { width -> -width } + fadeIn() togetherWith
                                slideOutHorizontally { width -> width } + fadeOut()
                    }
                },
                label = "deckTabTransition"
            ) { tab ->
                when (tab) {
                    0 -> StarkDashboardScreen(
                        onNavigateToProtocols = { settingsStartFolder = "authority"; currentTab = 1 },
                        onNavigateToSettings = { settingsStartFolder = null; currentTab = 1 },
                        onNavigateToSettingsFolder = { folder -> settingsStartFolder = folder; currentTab = 1 },
                        onNavigateToChat = { currentTab = 2 },
                        isDarkTheme = isDarkTheme,
                        onThemeChange = onThemeChange,
                        coreStyle = coreStyle,
                        onCoreStyleChange = onCoreStyleChange,
                        accent = accent,
                        onAccentChange = onAccentChange,
                        appLanguage = appLanguage
                    )
                    1 -> AgentSettingsScreen(
                        onBack = { settingsStartFolder = null; currentTab = 0 },
                        isDarkTheme = isDarkTheme,
                        onThemeChange = onThemeChange,
                        coreStyle = coreStyle,
                        onCoreStyleChange = onCoreStyleChange,
                        accent = accent,
                        onAccentChange = onAccentChange,
                        appLanguage = appLanguage,
                        onAppLanguageChange = onAppLanguageChange,
                        initialFolder = settingsStartFolder
                    )
                    2 -> ChatPage(
                        onBack = { currentTab = 0 },
                        accent = accent,
                        appLanguage = appLanguage
                    )
                }
            }
        }
    }
}
