package dev.wristgit

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Build
import kotlin.math.abs
import kotlin.math.roundToInt

private const val WHITE = 0xffffffff.toInt()
private const val BLACK = 0xff000000.toInt()

/** Blend two ARGB colors in sRGB space; Kept pure so tonal palettes are unit-testable on the JVM. */
internal fun mixColor(a: Int, b: Int, amount: Float): Int {
    val t = amount.coerceIn(0f, 1f)
    fun channel(shift: Int): Int {
        val from = (a ushr shift) and 0xff
        val to = (b ushr shift) and 0xff
        return (from + (to - from) * t).roundToInt().coerceIn(0, 255)
    }
    return (0xff shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}

/** WCAG relative luminance of an opaque sRGB color. */
internal fun relativeLuminance(color: Int): Float {
    fun linear(value: Int): Float {
        val c = value / 255f
        return if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
    }
    return 0.2126f * linear((color ushr 16) and 0xff) +
        0.7152f * linear((color ushr 8) and 0xff) +
        0.0722f * linear(color and 0xff)
}

private fun Float.pow(exponent: Float): Float = java.lang.Math.pow(this.toDouble(), exponent.toDouble()).toFloat()

internal fun contrastRatio(a: Int, b: Int): Float {
    val light = maxOf(relativeLuminance(a), relativeLuminance(b))
    val dark = minOf(relativeLuminance(a), relativeLuminance(b))
    return (light + 0.05f) / (dark + 0.05f)
}

/** Rotate hue while keeping saturation and value, used to derive the MD3 tertiary tonal palette. */
internal fun rotateHue(color: Int, degrees: Float): Int {
    val r = (color ushr 16) and 0xff
    val g = (color ushr 8) and 0xff
    val b = color and 0xff
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val delta = max - min
    var hue = 0f
    if (delta != 0) {
        hue = when (max) {
            r -> ((g - b).toFloat() / delta) % 6f
            g -> (b - r).toFloat() / delta + 2f
            else -> (r - g).toFloat() / delta + 4f
        }
        hue = (hue * 60f + degrees) % 360f
        if (hue < 0f) hue += 360f
    }
    val saturation = if (max == 0) 0f else delta.toFloat() / max
    val value = max.toFloat() / 255f
    val chroma = value * saturation
    val x = chroma * (1f - abs(((hue / 60f) % 2f) - 1f))
    val m = value - chroma
    val (rr, gg, bb) = when ((hue / 60f).toInt()) {
        0 -> Triple(chroma, x, 0f)
        1 -> Triple(x, chroma, 0f)
        2 -> Triple(0f, chroma, x)
        3 -> Triple(0f, x, chroma)
        4 -> Triple(x, 0f, chroma)
        else -> Triple(chroma, 0f, x)
    }
    fun byte(v: Float) = ((v + m) * 255f).roundToInt().coerceIn(0, 255)
    return (0xff shl 24) or (byte(rr) shl 16) or (byte(gg) shl 8) or byte(bb)
}

/** Find a tone of [color] near [targetLuminance] by blending toward black and white. */
internal fun tonal(color: Int, targetLuminance: Float): Int {
    val dark = mixColor(color, BLACK, 0.94f)
    val light = mixColor(color, WHITE, 0.94f)
    var lo = 0f
    var hi = 1f
    repeat(14) {
        val mid = (lo + hi) / 2f
        if (relativeLuminance(mixColor(dark, light, mid)) < targetLuminance) lo = mid else hi = mid
    }
    return mixColor(dark, light, (lo + hi) / 2f)
}

/** Material Design 3 tonal color roles derived from the user's chosen palette. */
internal data class Md3Colors(
    val primary: Int,
    val onPrimary: Int,
    val primaryContainer: Int,
    val onPrimaryContainer: Int,
    val secondary: Int,
    val onSecondary: Int,
    val secondaryContainer: Int,
    val onSecondaryContainer: Int,
    val tertiary: Int,
    val onTertiaryContainer: Int,
    val surface: Int,
    val surfaceDim: Int,
    val surfaceBright: Int,
    val surfaceContainerLowest: Int,
    val surfaceContainerLow: Int,
    val surfaceContainer: Int,
    val surfaceContainerHigh: Int,
    val surfaceContainerHighest: Int,
    val onSurface: Int,
    val onSurfaceVariant: Int,
    val outline: Int,
    val outlineVariant: Int,
    val inverseSurface: Int,
    val inverseOnSurface: Int,
    val error: Int,
    val onError: Int,
    val errorContainer: Int,
    val onErrorContainer: Int,
    val scrim: Int
)

/** Build the complete MD3 tonal scheme for [palette] in light or dark mode. */
internal fun md3Colors(palette: Palette, day: Boolean): Md3Colors {
    val seed = palette.accent
    val mutedSeed = mixColor(seed, if (day) 0xff49454f.toInt() else 0xffcac4d0.toInt(), 0.55f)
    val tertiarySeed = rotateHue(seed, 36f)
    return if (day) {
        val neutral = mixColor(0xfffdf7ff.toInt(), seed, 0.03f)
        Md3Colors(
            primary = tonal(seed, 0.13f),
            onPrimary = 0xffffffff.toInt(),
            primaryContainer = mixColor(0xfffdf7ff.toInt(), seed, 0.17f),
            onPrimaryContainer = tonal(seed, 0.09f),
            secondary = tonal(mutedSeed, 0.16f),
            onSecondary = 0xffffffff.toInt(),
            secondaryContainer = mixColor(0xfffdf7ff.toInt(), mutedSeed, 0.16f),
            onSecondaryContainer = tonal(mutedSeed, 0.10f),
            tertiary = tonal(tertiarySeed, 0.14f),
            onTertiaryContainer = tonal(tertiarySeed, 0.10f),
            surface = neutral,
            surfaceDim = mixColor(0xffe6e0e9.toInt(), seed, 0.05f),
            surfaceBright = 0xfffdf7ff.toInt(),
            surfaceContainerLowest = 0xffffffff.toInt(),
            surfaceContainerLow = mixColor(0xfffdf7ff.toInt(), seed, 0.025f),
            surfaceContainer = mixColor(0xfffdf7ff.toInt(), seed, 0.055f),
            surfaceContainerHigh = mixColor(0xfffdf7ff.toInt(), seed, 0.09f),
            surfaceContainerHighest = mixColor(0xfffdf7ff.toInt(), seed, 0.13f),
            onSurface = mixColor(0xff1d1b20.toInt(), seed, 0.06f),
            onSurfaceVariant = mixColor(0xff49454f.toInt(), seed, 0.06f),
            outline = mixColor(0xff79747e.toInt(), seed, 0.06f),
            outlineVariant = mixColor(0xffcac4d0.toInt(), seed, 0.05f),
            inverseSurface = mixColor(0xff313033.toInt(), seed, 0.05f),
            inverseOnSurface = mixColor(0xfff4eff4.toInt(), seed, 0.03f),
            error = 0xffb3261e.toInt(),
            onError = 0xffffffff.toInt(),
            errorContainer = 0xfff9dedc.toInt(),
            onErrorContainer = 0xff410e0b.toInt(),
            scrim = 0x52000000
        )
    } else {
        val neutral = mixColor(0xff141218.toInt(), seed, 0.035f)
        Md3Colors(
            primary = tonal(seed, 0.62f),
            onPrimary = 0xff08120b.toInt(),
            primaryContainer = tonal(seed, 0.15f),
            onPrimaryContainer = tonal(seed, 0.95f),
            secondary = tonal(mutedSeed, 0.60f),
            onSecondary = 0xff08120b.toInt(),
            secondaryContainer = tonal(mutedSeed, 0.15f),
            onSecondaryContainer = tonal(mutedSeed, 0.94f),
            tertiary = tonal(tertiarySeed, 0.62f),
            onTertiaryContainer = tonal(tertiarySeed, 0.86f),
            surface = neutral,
            surfaceDim = mixColor(0xff141218.toInt(), seed, 0.025f),
            surfaceBright = mixColor(0xff211f26.toInt(), seed, 0.04f),
            surfaceContainerLowest = 0xff0f0d13.toInt(),
            surfaceContainerLow = mixColor(0xff1d1b20.toInt(), seed, 0.035f),
            surfaceContainer = mixColor(0xff211f26.toInt(), seed, 0.045f),
            surfaceContainerHigh = mixColor(0xff2b2930.toInt(), seed, 0.055f),
            surfaceContainerHighest = mixColor(0xff36343b.toInt(), seed, 0.065f),
            onSurface = mixColor(0xffe6e0e9.toInt(), seed, 0.06f),
            onSurfaceVariant = mixColor(0xffcac4d0.toInt(), seed, 0.06f),
            outline = mixColor(0xff938f99.toInt(), seed, 0.08f),
            outlineVariant = mixColor(0xff49454f.toInt(), seed, 0.08f),
            inverseSurface = mixColor(0xffe6e0e9.toInt(), seed, 0.04f),
            inverseOnSurface = mixColor(0xff313033.toInt(), seed, 0.05f),
            error = 0xfff2b8b5.toInt(),
            onError = 0xff410e0b.toInt(),
            errorContainer = 0xff8c1d18.toInt(),
            onErrorContainer = 0xffffdaf2.toInt(),
            scrim = 0x52000000
        )
    }
}

/** MD3 shape scale tuned for watch screens (dp), plus the user's typography and motion settings. */
internal data class Md3Theme(
    val colors: Md3Colors,
    val day: Boolean,
    val font: Float,
    val compact: Boolean,
    val haptics: Boolean,
    val round: Boolean,
    val radiusSmall: Int = 8,
    val radiusMedium: Int = 14,
    val radiusLarge: Int = 18,
    val radiusExtraLarge: Int = 24
) {
    val primary get() = colors.primary
    val onPrimary get() = colors.onPrimary
    val primaryContainer get() = colors.primaryContainer
    val onPrimaryContainer get() = colors.onPrimaryContainer
    val secondaryContainer get() = colors.secondaryContainer
    val onSecondaryContainer get() = colors.onSecondaryContainer
    val tertiary get() = colors.tertiary
    val surface get() = colors.surface
    val surfaceContainerLowest get() = colors.surfaceContainerLowest
    val surfaceContainerLow get() = colors.surfaceContainerLow
    val surfaceContainer get() = colors.surfaceContainer
    val surfaceContainerHigh get() = colors.surfaceContainerHigh
    val surfaceContainerHighest get() = colors.surfaceContainerHighest
    val onSurface get() = colors.onSurface
    val onSurfaceVariant get() = colors.onSurfaceVariant
    val outline get() = colors.outline
    val outlineVariant get() = colors.outlineVariant
    val error get() = colors.error
    val onError get() = colors.onError
    val errorContainer get() = colors.errorContainer
    val onErrorContainer get() = colors.onErrorContainer

    fun shape(context: Context, fill: Int, radius: Int, stroke: Int? = null, strokeWidth: Int = 1) =
        GradientDrawable().apply {
            setColor(fill)
            val density = context.resources.displayMetrics.density
            cornerRadius = radius * density
            if (stroke != null) setStroke((strokeWidth * density).roundToInt().coerceAtLeast(1), stroke)
        }
}

internal fun md3Theme(context: Context): Md3Theme {
    val prefs = Preferences(context)
    val palette = prefs[Options.palette]
    return Md3Theme(
        colors = md3Colors(palette, palette == Palette.GITHUB_LIGHT),
        day = palette == Palette.GITHUB_LIGHT,
        font = prefs[Options.font] / 100f,
        compact = prefs[Options.compact],
        haptics = prefs[Options.haptics],
        round = Build.VERSION.SDK_INT >= 23 && context.resources.configuration.isScreenRound
    )
}
