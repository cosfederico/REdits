package com.redits.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight

object Tone {
    val Bg = Color.Black
    val Panel = Color(0xFF121212)
    val Raised = Color(0xFF1F1F1F)
    val Line = Color(0xFF2E2E2E)
    val Text = Color.White
    val Dim = Color(0xFF9A9A9A)
    val Caption = Color(0xFF8E7BFF)
    val Layer = Color(0xFF3F7BFF)
    val Audio = Color(0xFF1FC8A9)
    val Cut = Color(0xFFFF4668)
    val Scene = Color(0xFFFFC23D)
    val Beat = Color(0xFF39E6C3)
}

@OptIn(ExperimentalTextApi::class)
@Composable
fun REditsTheme(content: @Composable () -> Unit) {
    val assets = LocalContext.current.assets
    val family = FontFamily(
        listOf(400, 500, 600, 700).map {
            Font("fonts/Figtree.ttf", assets, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it)))
        },
    )
    fun TextStyle.ui() = copy(fontFamily = family)
    val base = Typography()
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color.White, onPrimary = Color.Black,
            primaryContainer = Tone.Raised, onPrimaryContainer = Color.White,
            secondary = Color.White, onSecondary = Color.Black,
            secondaryContainer = Tone.Raised, onSecondaryContainer = Color.White,
            background = Tone.Bg, onBackground = Tone.Text,
            surface = Tone.Bg, onSurface = Tone.Text,
            surfaceVariant = Tone.Raised, onSurfaceVariant = Tone.Dim,
            surfaceContainerLowest = Tone.Bg, surfaceContainerLow = Tone.Panel, surfaceContainer = Tone.Panel,
            surfaceContainerHigh = Tone.Panel, surfaceContainerHighest = Tone.Raised,
            outline = Tone.Line, outlineVariant = Tone.Line, error = Tone.Cut,
        ),
        typography = Typography(
            headlineMedium = base.headlineMedium.ui().copy(fontWeight = FontWeight.Bold),
            titleLarge = base.titleLarge.ui().copy(fontWeight = FontWeight.Bold),
            titleMedium = base.titleMedium.ui().copy(fontWeight = FontWeight.SemiBold),
            titleSmall = base.titleSmall.ui(),
            bodyLarge = base.bodyLarge.ui(), bodyMedium = base.bodyMedium.ui(), bodySmall = base.bodySmall.ui(),
            labelLarge = base.labelLarge.ui().copy(fontWeight = FontWeight.SemiBold),
            labelMedium = base.labelMedium.ui(), labelSmall = base.labelSmall.ui(),
        ),
    ) { CompositionLocalProvider(LocalContentColor provides Tone.Text, content = content) }
}
