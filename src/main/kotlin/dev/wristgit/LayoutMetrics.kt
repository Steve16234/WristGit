package dev.wristgit

/**
 * 手表端「人人可用」排版下限（sp / dp）。
 * 字号与点击热区集中在此处，避免各页面各写一套导致小按钮和小字回流。
 */
internal object LayoutMetrics {
    const val minText = 12
    const val bodyText = 14
    const val titleText = 15
    const val minTap = 48
    const val chipTap = 44
    const val headerBackTap = 44
    const val tabHeight = 40
    const val tabHeightRound = 36
    const val tileHeight = 58
    const val tileHeightCompact = 54
    const val rowGap = 6
    const val rowGapCompact = 4
    const val curveAlphaFloor = 0.78f
    const val curveScaleFloor = 0.86f
}
