package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.model.AppThemeMode

private val MyTunnelDarkScheme = darkColorScheme(
    primary = DarkAccent,
    onPrimary = DarkOnAccent,
    primaryContainer = Color(0xFF0C3B2F),
    onPrimaryContainer = DarkAccent,
    secondary = UploadAccent,
    onSecondary = Color(0xFF061E38),
    secondaryContainer = Color(0xFF172C46),
    onSecondaryContainer = UploadAccent,
    tertiary = StatusReconnecting,
    background = DarkBackground,
    onBackground = DarkText,
    surface = DarkCard,
    onSurface = DarkText,
    surfaceVariant = DarkCardElevated,
    onSurfaceVariant = DarkGrey,
    outline = DarkBorder,
    outlineVariant = DarkBorder,
    error = StatusError,
    onError = Color.White
)

private val MyTunnelWhiteScheme = androidx.compose.material3.lightColorScheme(
    primary = WhiteAccent,
    onPrimary = WhiteOnAccent,
    primaryContainer = Color(0xFFD8F5EC),
    onPrimaryContainer = Color(0xFF054B38),
    secondary = Color(0xFF2563EB),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDBEAFE),
    onSecondaryContainer = Color(0xFF1E3A8A),
    tertiary = Color(0xFFD97706),
    background = WhiteBackground,
    onBackground = WhiteText,
    surface = WhiteCard,
    onSurface = WhiteText,
    surfaceVariant = WhiteCardElevated,
    onSurfaceVariant = WhiteGrey,
    outline = WhiteBorder,
    outlineVariant = WhiteBorder,
    error = Color(0xFFDC2626),
    onError = Color.White
)

private val MyTunnelPixelFallbackScheme = darkColorScheme(
    primary = PixelAccent,
    onPrimary = Color(0xFF003247),
    primaryContainer = Color(0xFF0C4159),
    onPrimaryContainer = PixelAccent,
    secondary = PixelSecondary,
    onSecondary = Color(0xFF003828),
    background = PixelBackground,
    onBackground = DarkText,
    surface = PixelCard,
    onSurface = DarkText,
    surfaceVariant = Color(0xFF222730),
    onSurfaceVariant = DarkGrey,
    outline = PixelBorder,
    outlineVariant = PixelBorder,
    error = StatusError,
    onError = Color.White
)

val MyTunnelShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

data class TunnelExtendedColors(
    val border: Color,
    val isDark: Boolean
)

val LocalTunnelColors = staticCompositionLocalOf {
    TunnelExtendedColors(border = DarkBorder, isDark = true)
}

@Composable
fun MyTunnelTheme(
    themeMode: AppThemeMode = AppThemeMode.DARK,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val systemDark = isSystemInDarkTheme()
    val (colorScheme, extended) = when (themeMode) {
        AppThemeMode.DARK -> MyTunnelDarkScheme to TunnelExtendedColors(DarkBorder, isDark = true)
        AppThemeMode.WHITE -> MyTunnelWhiteScheme to TunnelExtendedColors(WhiteBorder, isDark = false)
        AppThemeMode.PIXEL -> {
            val scheme = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (systemDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            } else {
                MyTunnelPixelFallbackScheme
            }
            val border = scheme.outlineVariant
            scheme to TunnelExtendedColors(border, isDark = systemDark || Build.VERSION.SDK_INT < Build.VERSION_CODES.S)
        }
    }

    CompositionLocalProvider(LocalTunnelColors provides extended) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = MyTunnelShapes,
            content = content
        )
    }
}
