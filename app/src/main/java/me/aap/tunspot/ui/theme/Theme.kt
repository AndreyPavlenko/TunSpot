package me.aap.tunspot.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

@Immutable
data class DispatchColors(
    val topBar: Color,
    val onTopBar: Color,
    val topBarSubtle: Color,
    val band: Color,
    val bandSubtle: Color,
    val bandBorder: Color,
    val hairline: Color,
    val bannerActive: Color,
    val onBannerActive: Color,
    val bannerActiveSub: Color,
    val bannerIdle: Color,
    val onBannerIdle: Color,
    val bannerIdleSub: Color,
    val bannerWarning: Color,
    val onBannerWarning: Color,
    val bannerWarningSub: Color,
    val bannerError: Color,
    val onBannerError: Color,
    val bannerErrorSub: Color,
    val stampOkBg: Color,
    val stampOkFg: Color,
    val stampWarnBg: Color,
    val stampWarnFg: Color,
    val stampErrBg: Color,
    val stampErrFg: Color,
    val stampIdleBg: Color,
    val stampIdleFg: Color,
    val logSurface: Color,
    val onLogSurface: Color,
    val logSubtle: Color,
    val logAccent: Color,
    val onLogAccent: Color,
    val dotLive: Color,
)

private val LightDispatchColors = DispatchColors(
    topBar = Color(0xFF163A59),
    onTopBar = Color(0xFFF5F3EC),
    topBarSubtle = Color(0xFFBFD4E7),
    band = Color(0xFFFAF8F2),
    bandSubtle = Color(0xFFEFECE2),
    bandBorder = Color(0xFFC9C3B4),
    hairline = Color(0xFFDCD7C8),
    bannerActive = Color(0xFF157A54),
    onBannerActive = Color(0xFFFFFFFF),
    bannerActiveSub = Color(0xFFD7F2E7),
    bannerIdle = Color(0xFF1E354A),
    onBannerIdle = Color(0xFFF5F3EC),
    bannerIdleSub = Color(0xFFBFD3E6),
    bannerWarning = Color(0xFF8C5100),
    onBannerWarning = Color(0xFFFFFFFF),
    bannerWarningSub = Color(0xFFFDE6C2),
    bannerError = Color(0xFFB92B27),
    onBannerError = Color(0xFFFFFFFF),
    bannerErrorSub = Color(0xFFFCDAD8),
    stampOkBg = Color(0xFFD9F1E6),
    stampOkFg = Color(0xFF0E5A3D),
    stampWarnBg = Color(0xFFFCECC9),
    stampWarnFg = Color(0xFF7A4600),
    stampErrBg = Color(0xFFFADBD9),
    stampErrFg = Color(0xFF8E1C19),
    stampIdleBg = Color(0xFFE5E2D7),
    stampIdleFg = Color(0xFF333B44),
    logSurface = Color(0xFF18222C),
    onLogSurface = Color(0xFFEBF0F5),
    logSubtle = Color(0xFFA7B7C7),
    logAccent = Color(0xFF8EC0E8),
    onLogAccent = Color(0xFF0A1B2E),
    dotLive = Color(0xFF5FD4A2),
)

private val DarkDispatchColors = DispatchColors(
    topBar = Color(0xFF142638),
    onTopBar = Color(0xFFEDF2F7),
    topBarSubtle = Color(0xFF9EB6CC),
    band = Color(0xFF192029),
    bandSubtle = Color(0xFF202935),
    bandBorder = Color(0xFF313E4D),
    hairline = Color(0xFF283442),
    bannerActive = Color(0xFF125C40),
    onBannerActive = Color(0xFFECFBF4),
    bannerActiveSub = Color(0xFFADE8CF),
    bannerIdle = Color(0xFF1E3044),
    onBannerIdle = Color(0xFFEDF2F7),
    bannerIdleSub = Color(0xFFA6BED6),
    bannerWarning = Color(0xFF704200),
    onBannerWarning = Color(0xFFFFF4E3),
    bannerWarningSub = Color(0xFFF9D59B),
    bannerError = Color(0xFF8C1F1C),
    onBannerError = Color(0xFFFFECEB),
    bannerErrorSub = Color(0xFFF7B9B7),
    stampOkBg = Color(0xFF143B2C),
    stampOkFg = Color(0xFF7AE3B6),
    stampWarnBg = Color(0xFF3E2B0D),
    stampWarnFg = Color(0xFFF6C468),
    stampErrBg = Color(0xFF451817),
    stampErrFg = Color(0xFFF99D9A),
    stampIdleBg = Color(0xFF27313D),
    stampIdleFg = Color(0xFFC4D0DC),
    logSurface = Color(0xFF0C1117),
    onLogSurface = Color(0xFFE6EDF3),
    logSubtle = Color(0xFF93A5B8),
    logAccent = Color(0xFF7DB4E8),
    onLogAccent = Color(0xFF0A1B2E),
    dotLive = Color(0xFF5FD4A2),
)

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF163A59),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD6E4F2),
    onPrimaryContainer = Color(0xFF0E263B),
    secondary = Color(0xFF157A54),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD9F1E6),
    onSecondaryContainer = Color(0xFF0C4831),
    tertiary = Color(0xFF8C5100),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFCECC9),
    onTertiaryContainer = Color(0xFF573100),
    error = Color(0xFFB92B27),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFADBD9),
    onErrorContainer = Color(0xFF781512),
    background = Color(0xFFF5F3EC),
    onBackground = Color(0xFF181C20),
    surface = Color(0xFFF5F3EC),
    onSurface = Color(0xFF181C20),
    surfaceVariant = Color(0xFFEAE6DA),
    onSurfaceVariant = Color(0xFF47505A),
    outline = Color(0xFF7B776B),
    outlineVariant = Color(0xFFC9C3B4),
    surfaceContainerLowest = Color(0xFFFAF8F2),
    surfaceContainerLow = Color(0xFFF5F3EC),
    surfaceContainer = Color(0xFFEFECE2),
    surfaceContainerHigh = Color(0xFFEAE6DA),
    surfaceContainerHighest = Color(0xFFE2DDD0),
)

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF7DB4E8),
    onPrimary = Color(0xFF0A2136),
    primaryContainer = Color(0xFF1B3B59),
    onPrimaryContainer = Color(0xFFD6E8FA),
    secondary = Color(0xFF5FD4A2),
    onSecondary = Color(0xFF063321),
    secondaryContainer = Color(0xFF144230),
    onSecondaryContainer = Color(0xFFC4F5DF),
    tertiary = Color(0xFFF2B44B),
    onTertiary = Color(0xFF3B2300),
    tertiaryContainer = Color(0xFF4E3104),
    onTertiaryContainer = Color(0xFFFEE2B3),
    error = Color(0xFFF27B77),
    onError = Color(0xFF4F0B09),
    errorContainer = Color(0xFF6B1613),
    onErrorContainer = Color(0xFFFCDAD8),
    background = Color(0xFF11151B),
    onBackground = Color(0xFFEDF2F7),
    surface = Color(0xFF11151B),
    onSurface = Color(0xFFEDF2F7),
    surfaceVariant = Color(0xFF232C37),
    onSurfaceVariant = Color(0xFFA7B6C6),
    outline = Color(0xFF5B6B7D),
    outlineVariant = Color(0xFF313E4D),
    surfaceContainerLowest = Color(0xFF0C1015),
    surfaceContainerLow = Color(0xFF161C24),
    surfaceContainer = Color(0xFF192029),
    surfaceContainerHigh = Color(0xFF202935),
    surfaceContainerHighest = Color(0xFF283342),
)

val TabularMono = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontFeatureSettings = "tnum",
)

private val TunSpotTypography = Typography(
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.25).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 10.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.5.sp,
    ),
)

val LocalDispatchColors = staticCompositionLocalOf { LightDispatchColors }

object DispatchTheme {
    val colors: DispatchColors
        @Composable get() = LocalDispatchColors.current
}

@Composable
fun TunSpotTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val dispatchColors = if (darkTheme) DarkDispatchColors else LightDispatchColors
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    CompositionLocalProvider(LocalDispatchColors provides dispatchColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = TunSpotTypography,
            content = content,
        )
    }
}
