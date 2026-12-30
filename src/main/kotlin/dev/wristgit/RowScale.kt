package dev.wristgit

/** Keep long rows at full size while any part crosses the center of the dial. */
internal fun rowScale(top: Int, bottom: Int, center: Float, height: Int): Float {
    if (height <= 0 || bottom - top >= height * .8f) return 1f
    val distance = maxOf(top - center, center - bottom, 0f)
    val edge = ((distance / height - .12f) / .38f).coerceIn(0f, 1f)
    return 1f - (1f - LayoutMetrics.curveScaleFloor) * edge * edge
}
