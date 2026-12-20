package com.charles.livecaptionn.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

internal val CaptionFrameLightColors = lightColorScheme(
    primary = Color(0xFF00775F),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD3F6EB),
    onPrimaryContainer = Color(0xFF004638),
    secondary = Color(0xFF43645B),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD9EEE8),
    onSecondaryContainer = Color(0xFF133D34),
    tertiary = Color(0xFF375C71),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD7EAF7),
    onTertiaryContainer = Color(0xFF123748),
    error = Color(0xFFB42318),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFEBE9),
    onErrorContainer = Color(0xFF721C17),
    background = Color(0xFFF5F8F8),
    onBackground = Color(0xFF172320),
    surface = Color(0xFFF5F8F8),
    onSurface = Color(0xFF172320),
    surfaceVariant = Color(0xFFE3EDEB),
    onSurfaceVariant = Color(0xFF485D58),
    outline = Color(0xFF748681),
    outlineVariant = Color(0xFFCDDCD8),
    inverseSurface = Color(0xFF1D262B),
    inverseOnSurface = Color(0xFFF6F8FB),
    inversePrimary = Color(0xFF35D5AD),
    surfaceDim = Color(0xFFE2EAE8),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF0F4F3),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFEAF0EF),
    surfaceContainerHighest = Color(0xFFDFEBE8),
    surfaceTint = Color(0xFF00775F)
)

internal val CaptionFrameDarkColors = darkColorScheme(
    primary = Color(0xFF35D5AD),
    onPrimary = Color(0xFF07261F),
    primaryContainer = Color(0xFF153D37),
    onPrimaryContainer = Color(0xFF7EF4D2),
    secondary = Color(0xFFA3DCCB),
    onSecondary = Color(0xFF07372C),
    secondaryContainer = Color(0xFF23423E),
    onSecondaryContainer = Color(0xFFC4F4E6),
    tertiary = Color(0xFFA7C9EA),
    onTertiary = Color(0xFF103149),
    tertiaryContainer = Color(0xFF214561),
    onTertiaryContainer = Color(0xFFD5E9FF),
    error = Color(0xFFFF8D82),
    onError = Color(0xFF410002),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF121419),
    onBackground = Color(0xFFF6F8FB),
    surface = Color(0xFF121419),
    onSurface = Color(0xFFF6F8FB),
    surfaceVariant = Color(0xFF272C34),
    onSurfaceVariant = Color(0xFFB7C1CF),
    outline = Color(0xFF84929F),
    outlineVariant = Color(0xFF363E48),
    inverseSurface = Color(0xFFF6F8FB),
    inverseOnSurface = Color(0xFF172320),
    inversePrimary = Color(0xFF00775F),
    surfaceDim = Color(0xFF0F1116),
    surfaceBright = Color(0xFF3A404A),
    surfaceContainerLowest = Color(0xFF0B0D11),
    surfaceContainerLow = Color(0xFF181B21),
    surfaceContainer = Color(0xFF1D2027),
    surfaceContainerHigh = Color(0xFF252A33),
    surfaceContainerHighest = Color(0xFF2F3640),
    surfaceTint = Color(0xFF35D5AD)
)

private val CaptionShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun CaptionFrameTheme(darkTheme: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (darkTheme) CaptionFrameDarkColors else CaptionFrameLightColors,
        shapes = CaptionShapes,
        content = content
    )
}
