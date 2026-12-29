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

/** Build the MD3 role map anchored to WristGit's original GitHub palette. */
internal fun md3Colors(palette: Palette, day: Boolean): Md3Colors {
    val accent = palette.accent
    val light = palette.light
    val ink = if (day) WHITE else 0xff07150b.toInt()
    val primaryText = if (day) 0xff1f2328.toInt() else 0xffe6edf3.toInt()
    val muted = if (day) 0xff59636e.toInt() else 0xffa0acb8.toInt()
    val border = if (day) 0xffd1d9e0.toInt() else 0xff30363d.toInt()
    val tone = if (day) 0xfff6f8fa.toInt()
        else if (palette == Palette.GITHUB) 0xff12261e.toInt()
        else (0xff shl 24) or
            ((((accent ushr 16) and 0xff) / 5) shl 16) or
            ((((accent ushr 8) and 0xff) / 5) shl 8) or
            ((accent and 0xff) / 5)
    val selectedFill = if (day) 0xffddf4ff.toInt() else accent
    return Md3Colors(
        primary = accent,
        onPrimary = ink,
        primaryContainer = selectedFill,
        onPrimaryContainer = if (day) 0xff0969da.toInt() else ink,
        secondary = light,
        onSecondary = ink,
        secondaryContainer = tone,
        onSecondaryContainer = if (day) primaryText else light,
        tertiary = light,
        onTertiaryContainer = primaryText,
        surface = if (day) WHITE else BLACK,
        surfaceDim = if (day) 0xfff6f8fa.toInt() else 0xff0d1117.toInt(),
        surfaceBright = if (day) WHITE else 0xff161b22.toInt(),
        surfaceContainerLowest = if (day) WHITE else 0xff0d1117.toInt(),
        surfaceContainerLow = tone,
        surfaceContainer = if (day) tone else BLACK,
        surfaceContainerHigh = if (day) WHITE else 0xff161b22.toInt(),
        surfaceContainerHighest = if (day) 0xfff6f8fa.toInt() else 0xff21262d.toInt(),
        onSurface = primaryText,
        onSurfaceVariant = muted,
        outline = border,
        outlineVariant = border,
        inverseSurface = if (day) 0xff1f2328.toInt() else 0xffe6edf3.toInt(),
        inverseOnSurface = if (day) WHITE else 0xff0d1117.toInt(),
        error = if (day) 0xffcf222e.toInt() else 0xfff85149.toInt(),
        onError = if (day) WHITE else 0xff0d1117.toInt(),
        errorContainer = if (day) 0xfff9dedc.toInt() else 0xff8c1d18.toInt(),
        onErrorContainer = if (day) 0xff410e0b.toInt() else 0xffffdaf2.toInt(),
        scrim = 0x52000000
    )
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
