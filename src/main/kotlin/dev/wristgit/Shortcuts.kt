package dev.wristgit

internal data class Shortcut(val id: String, val label: String, val icon: Int, val action: () -> Unit)

internal fun shortcutOrder(ids: List<String>, pinned: List<String>): List<String> =
    (pinned.filter { it in ids }.distinct().take(2) + ids).distinct()

internal fun togglePin(pinned: List<String>, id: String): List<String> =
    if (id in pinned) pinned - id else (listOf(id) + pinned).distinct().take(2)

internal fun fitsPair(width: Int, gap: Int, required: Int): Boolean =
    width - gap >= required * 2
