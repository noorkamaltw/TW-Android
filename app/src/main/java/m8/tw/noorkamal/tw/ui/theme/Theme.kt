package m8.tw.noorkamal.tw.ui.theme

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

@Composable
fun TWTheme(
    darkTheme: Boolean = true,
    accent: ThemeAccent = TWThemeCatalog.activeAccent,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) {
        darkColorScheme(
            primary = accent.primary,
            onPrimary = Color.Black,
            secondary = accent.secondary,
            onSecondary = Color.Black,
            tertiary = accent.glow,
            background = accent.darkBg,
            onBackground = DarkOnSurface,
            surface = accent.darkSurface,
            onSurface = DarkOnSurface,
            surfaceVariant = DarkSurfaceVariant,
            onSurfaceVariant = DarkOnSurfaceVariant,
            error = TWError,
            onError = Color.White
        )
    } else {
        lightColorScheme(
            primary = accent.primary,
            onPrimary = Color.Black,
            secondary = accent.secondary,
            onSecondary = Color.Black,
            tertiary = accent.glow,
            background = Color(0xFFF4F6FB),
            onBackground = Color(0xFF141824),
            surface = Color.White,
            onSurface = Color(0xFF141824),
            surfaceVariant = Color(0xFFE6EAF2),
            onSurfaceVariant = Color(0xFF566075),
            error = TWError,
            onError = Color.White
        )
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            window.statusBarColor = colorScheme.background.toArgb()
            window.navigationBarColor = colorScheme.background.toArgb()
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !darkTheme
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}
