package com.charles.livecaptionn.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue

class CaptionFrameThemeTest {
    @Test fun selectedOptionsAndSecondaryTextHaveReadableContrast() {
        for (colors in listOf(CaptionFrameDarkColors, CaptionFrameLightColors)) {
            for ((ink, surface) in listOf(
                colors.primary to colors.surface,
                colors.onPrimary to colors.primary,
                colors.onPrimaryContainer to colors.primaryContainer,
                colors.onSurfaceVariant to colors.surfaceContainer
            )) {
                val a = ink.luminance()
                val b = surface.luminance()
                assertTrue((maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f) >= 4.5f)
            }
        }
    }

    @Test fun lightUsesMintAndSemanticError() {
        assertEquals(Color(0xFFF5F8F8), CaptionFrameLightColors.background)
        assertEquals(Color(0xFF172320), CaptionFrameLightColors.onBackground)
        assertEquals(Color(0xFFFFFFFF), CaptionFrameLightColors.surfaceContainer)
        assertEquals(Color(0xFFB42318), CaptionFrameLightColors.error)
    }

    @Test fun darkUsesStudioBackgroundAndReadableText() {
        assertEquals(Color(0xFF121419), CaptionFrameDarkColors.background)
        assertEquals(Color(0xFFF6F8FB), CaptionFrameDarkColors.onBackground)
        assertEquals(Color(0xFF1D2027), CaptionFrameDarkColors.surfaceContainer)
        assertEquals(Color(0xFFFF8D82), CaptionFrameDarkColors.error)
    }
}
