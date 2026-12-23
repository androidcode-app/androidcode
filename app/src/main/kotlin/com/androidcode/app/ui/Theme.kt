package com.androidcode.app.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.androidcode.app.data.Prefs

private val Light = lightColorScheme(
    primary = Color(0xFF006D3B), onPrimary = Color.White,
    primaryContainer = Color(0xFF98F7B5), onPrimaryContainer = Color(0xFF00210E),
    secondary = Color(0xFF4F6353), secondaryContainer = Color(0xFFD1E8D4), onSecondaryContainer = Color(0xFF0C1F13),
    tertiary = Color(0xFF3A646F), tertiaryContainer = Color(0xFFBEEAF6),
    background = Color(0xFFF6FBF4), surface = Color(0xFFF6FBF4),
    surfaceVariant = Color(0xFFDDE5DB), onSurfaceVariant = Color(0xFF414941),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF0F5EE),
    surfaceContainer = Color(0xFFEAEFE8), surfaceContainerHigh = Color(0xFFE5EAE3),
    surfaceContainerHighest = Color(0xFFDFE4DD),
)
private val Dark = darkColorScheme(
    primary = Color(0xFF3DDC84), onPrimary = Color(0xFF00391B),
    primaryContainer = Color(0xFF00522A), onPrimaryContainer = Color(0xFF98F7B5),
    secondary = Color(0xFFB5CCB9), secondaryContainer = Color(0xFF374B3C), onSecondaryContainer = Color(0xFFD1E8D4),
    tertiary = Color(0xFFA2CEDA), tertiaryContainer = Color(0xFF214C57),
    background = Color(0xFF0D1420), surface = Color(0xFF0D1420),
    surfaceVariant = Color(0xFF3A4350), onSurfaceVariant = Color(0xFFBFC8D2),
    surfaceContainerLowest = Color(0xFF080D16), surfaceContainerLow = Color(0xFF131B28),
    surfaceContainer = Color(0xFF17202E), surfaceContainerHigh = Color(0xFF212A38),
    surfaceContainerHighest = Color(0xFF2C3543),
)

val seeds = listOf(
    0xFF4285F4.toInt() to "Blue",
    0xFF00897B.toInt() to "Teal",
    0xFF3DDC84.toInt() to "Android green",
    0xFF7CB342.toInt() to "Green",
    0xFFF9AB00.toInt() to "Yellow",
    0xFFF57C00.toInt() to "Orange",
    0xFFE53935.toInt() to "Red",
    0xFFD81B60.toInt() to "Pink",
    0xFF8E24AA.toInt() to "Purple",
    0xFF5E35B1.toInt() to "Indigo",
    0xFF6D4C41.toInt() to "Brown",
    0xFF78909C.toInt() to "Grey",
)

val styles = listOf("tonal" to "Tonal spot", "vibrant" to "Vibrant", "expressive" to "Expressive", "neutral" to "Neutral",
    "fidelity" to "Fidelity", "rainbow" to "Rainbow", "fruit" to "Fruit salad", "mono" to "Monochrome")

fun schemeOf(seed: Int, style: String, dark: Boolean): androidx.compose.material3.ColorScheme {
    val hct = com.google.android.material.color.utilities.Hct.fromInt(seed)
    val s: com.google.android.material.color.utilities.DynamicScheme = when (style) {
        "vibrant" -> com.google.android.material.color.utilities.SchemeVibrant(hct, dark, 0.0)
        "expressive" -> com.google.android.material.color.utilities.SchemeExpressive(hct, dark, 0.0)
        "neutral" -> com.google.android.material.color.utilities.SchemeNeutral(hct, dark, 0.0)
        "fidelity" -> com.google.android.material.color.utilities.SchemeFidelity(hct, dark, 0.0)
        "rainbow" -> com.google.android.material.color.utilities.SchemeRainbow(hct, dark, 0.0)
        "fruit" -> com.google.android.material.color.utilities.SchemeFruitSalad(hct, dark, 0.0)
        "mono" -> com.google.android.material.color.utilities.SchemeMonochrome(hct, dark, 0.0)
        else -> com.google.android.material.color.utilities.SchemeTonalSpot(hct, dark, 0.0)
    }
    val m = com.google.android.material.color.utilities.MaterialDynamicColors()
    fun c(d: com.google.android.material.color.utilities.DynamicColor) = Color(d.getArgb(s))
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = c(m.primary()), onPrimary = c(m.onPrimary()),
        primaryContainer = c(m.primaryContainer()), onPrimaryContainer = c(m.onPrimaryContainer()),
        inversePrimary = c(m.inversePrimary()),
        secondary = c(m.secondary()), onSecondary = c(m.onSecondary()),
        secondaryContainer = c(m.secondaryContainer()), onSecondaryContainer = c(m.onSecondaryContainer()),
        tertiary = c(m.tertiary()), onTertiary = c(m.onTertiary()),
        tertiaryContainer = c(m.tertiaryContainer()), onTertiaryContainer = c(m.onTertiaryContainer()),
        background = c(m.background()), onBackground = c(m.onBackground()),
        surface = c(m.surface()), onSurface = c(m.onSurface()),
        surfaceVariant = c(m.surfaceVariant()), onSurfaceVariant = c(m.onSurfaceVariant()),
        surfaceTint = c(m.surfaceTint()),
        inverseSurface = c(m.inverseSurface()), inverseOnSurface = c(m.inverseOnSurface()),
        error = c(m.error()), onError = c(m.onError()),
        errorContainer = c(m.errorContainer()), onErrorContainer = c(m.onErrorContainer()),
        outline = c(m.outline()), outlineVariant = c(m.outlineVariant()),
        scrim = c(m.scrim()),
        surfaceBright = c(m.surfaceBright()), surfaceDim = c(m.surfaceDim()),
        surfaceContainer = c(m.surfaceContainer()), surfaceContainerHigh = c(m.surfaceContainerHigh()),
        surfaceContainerHighest = c(m.surfaceContainerHighest()), surfaceContainerLow = c(m.surfaceContainerLow()),
        surfaceContainerLowest = c(m.surfaceContainerLowest()),
    )
}

@Composable
fun AppTheme(prefs: Prefs, content: @Composable () -> Unit) {
    val dark = when (prefs.theme) {
        "light" -> false
        "dark" -> true
        else -> isSystemInDarkTheme()
    }
    val context = LocalContext.current
    val picked = androidx.compose.runtime.remember(prefs.dynamic, prefs.seed, prefs.style, dark) {
        when {
            prefs.dynamic && Build.VERSION.SDK_INT >= 31 ->
                if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            prefs.dynamic -> if (dark) Dark else Light
            else -> runCatching { schemeOf(prefs.seed, prefs.style, dark) }.getOrElse { if (dark) Dark else Light }
        }
    }
    val colours = if (dark && prefs.amoled) picked.copy(
        background = Color.Black, surface = Color.Black, surfaceContainerLowest = Color.Black,
        surfaceContainerLow = Color(0xFF0B0B0B), surfaceContainer = Color(0xFF121212),
        surfaceContainerHigh = Color(0xFF1A1A1A), surfaceContainerHighest = Color(0xFF222222),
    ) else picked
    MaterialTheme(colorScheme = colours, content = content)
}
