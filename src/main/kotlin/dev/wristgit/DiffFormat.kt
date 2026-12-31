package dev.wristgit

/**
 * GitHub 风格 unified diff 的解析结果与移动块识别。
 * 只依赖纯 Kotlin，方便在 JVM 单测里断言行号与移动关系。
 */
internal enum class DiffKind { HUNK, CONTEXT, ADDED, REMOVED, MOVE_SOURCE, MOVE_TARGET, GAP }

internal data class DiffRow(
    val kind: DiffKind,
    val oldNo: Int = 0,
    val newNo: Int = 0,
    val text: String = "",
    /** 移动提示对应的行号：删除块指向新位置，新增块指向旧位置。 */
    val targetLine: Int = 0,
    /** 移动提示涉及的代码行数。 */
    val movedLines: Int = 0,
    /** 该行属于被识别为“整块移动”的代码块（渲染为 GitHub 的蓝色高亮）。 */
    val moved: Boolean = false,
    /** GAP：被折叠的隐藏段在新文件中的起始行号（从 1 起）。 */
    val gapStart: Int = 0,
    /** GAP：被折叠的行数。 */
    val gapCount: Int = 0,
    /** GAP：旧文件行号 − 新文件行号 的偏移。 */
    val oldOffset: Int = 0
)

internal data class DiffDocument(
    val rows: List<DiffRow>,
    val added: Int,
    val removed: Int,
    val movedBlocks: Int,
    val truncated: Boolean,
    /** 最后一个 hunk 覆盖到的新文件行号（从 1 起），用于文件加载后补尾部隐藏段。 */
    val tailAfter: Int = 0,
    /** 文件末尾未改动区域的旧/新行号偏移。 */
    val tailOffset: Int = 0
)

internal const val DIFF_MAX_ROWS = 400

private val HUNK = Regex("^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@")

/** 把 GitHub files[].patch 解析成逐行模型，并标注整块被移动的代码。 */
internal fun parseDiff(patch: String, maxRows: Int = DIFF_MAX_ROWS, gaps: Boolean = true): DiffDocument {
    val lines = patch.replace("\r\n", "\n").replace('\r', '\n').split('\n').toMutableList()
    if (lines.isNotEmpty() && lines.last().isEmpty()) lines.removeAt(lines.lastIndex)

    val entries = mutableListOf<DiffEntry>()
    val blocks = mutableListOf<DiffBlock>()
    val hunks = mutableListOf<HunkInfo>()
    var inHunk = false
    var remaining = 0
    var oldNo = 0
    var newNo = 0
    var current: DiffBlock? = null

    for (raw in lines) {
        if (raw.startsWith("@@")) {
            current = null
            val match = HUNK.find(raw) ?: continue
            inHunk = true
            oldNo = match.groupValues[1].toIntOrNull() ?: 0
            newNo = match.groupValues[3].toIntOrNull() ?: 0
            val oldCount = match.groupValues[2].toIntOrNull() ?: 1
            val newCount = match.groupValues[4].toIntOrNull() ?: 1
            remaining = oldCount + newCount
            entries.add(DiffEntry(DiffKind.HUNK, 0, 0, raw))
            hunks.add(HunkInfo(entries.lastIndex, oldNo, oldCount, newNo, newCount))
            continue
        }
        if (!inHunk) continue
        if (raw.startsWith("\\")) continue
        // hunk 声明的行数用完后，其余内容（如多文件 diff 的 ---/+++ 头）一律忽略。
        if (remaining <= 0) {
            inHunk = false
            current = null
            continue
        }
        when {
            raw.startsWith("+") -> {
                var block = current
                if (block == null || block.kind != DiffKind.ADDED) {
                    block = DiffBlock(DiffKind.ADDED).also {
                        it.firstEntry = entries.size
                        blocks.add(it)
                    }
                    current = block
                }
                val text = raw.substring(1)
                block.lines.add(text)
                if (block.newStart == 0) block.newStart = newNo
                entries.add(DiffEntry(DiffKind.ADDED, 0, newNo, text))
                newNo++
                remaining--
            }
            raw.startsWith("-") -> {
                var block = current
                if (block == null || block.kind != DiffKind.REMOVED) {
                    block = DiffBlock(DiffKind.REMOVED).also {
                        it.firstEntry = entries.size
                        blocks.add(it)
                    }
                    current = block
                }
                val text = raw.substring(1)
                block.lines.add(text)
                if (block.oldStart == 0) block.oldStart = oldNo
                entries.add(DiffEntry(DiffKind.REMOVED, oldNo, 0, text))
                oldNo++
                remaining--
            }
            raw.startsWith(" ") || raw.isEmpty() -> {
                current = null
                val text = if (raw.isEmpty()) "" else raw.substring(1)
                entries.add(DiffEntry(DiffKind.CONTEXT, oldNo, newNo, text))
                oldNo++
                newNo++
                remaining -= 2
            }
            else -> current = null
        }
    }

    // 每个 hunk 之前若有新文件行被省略，生成一段 GAP（蓝色可点击展开条）。
    val gapRows = mutableMapOf<Int, DiffRow>()
    var tailAfter = 0
    var tailOffset = 0
    if (gaps) {
        var prev: HunkInfo? = null
        for (hunk in hunks) {
            if (hunk.newStart > 0 && hunk.newCount > 0) {
                val gapStart: Int
                val gapCount: Int
                if (prev == null) {
                    gapStart = 1
                    gapCount = hunk.newStart - 1
                } else if (prev.newCount > 0 && prev.newStart > 0) {
                    gapStart = prev.newStart + prev.newCount
                    gapCount = hunk.newStart - gapStart
                } else {
                    gapStart = 0
                    gapCount = 0
                }
                if (gapCount > 0) {
                    gapRows[hunk.entryIndex] = DiffRow(DiffKind.GAP, gapStart = gapStart,
                        gapCount = gapCount, oldOffset = hunk.oldStart - hunk.newStart)
                }
            }
            if (hunk.newCount > 0 && hunk.newStart > 0) {
                val end = hunk.newStart + hunk.newCount - 1
                if (end > tailAfter) {
                    tailAfter = end
                    tailOffset = (hunk.oldStart + hunk.oldCount) - (hunk.newStart + hunk.newCount)
                }
            }
            prev = hunk
        }
    }

    val paired = matchMoves(blocks)
    val notes = mutableMapOf<Int, DiffRow>()
    val movedEntries = mutableSetOf<Int>()
    for ((removeIndex, addIndex) in paired) {
        val remove = blocks[removeIndex]
        val add = blocks[addIndex]
        val count = remove.lines.count { it.isNotBlank() }
        if (remove.firstEntry in entries.indices) {
            notes[remove.firstEntry] = DiffRow(DiffKind.MOVE_SOURCE, targetLine = add.newStart, movedLines = count)
        }
        if (add.firstEntry in entries.indices) {
            notes[add.firstEntry] = DiffRow(DiffKind.MOVE_TARGET, targetLine = remove.oldStart, movedLines = count)
        }
        // 移动块两端的代码行整块标蓝，和 GitHub 的 moved-lines 高亮一致。
        for (block in listOf(remove, add)) {
            for (i in block.firstEntry until block.firstEntry + block.lines.size) movedEntries.add(i)
        }
    }

    val rows = ArrayList<DiffRow>(entries.size + notes.size + gapRows.size)
    var added = 0
    var removed = 0
    for ((index, entry) in entries.withIndex()) {
        gapRows[index]?.let { rows.add(it) }
        notes[index]?.let { rows.add(it) }
        when (entry.kind) {
            DiffKind.ADDED -> added++
            DiffKind.REMOVED -> removed++
            else -> {}
        }
        rows.add(DiffRow(entry.kind, entry.oldNo, entry.newNo, entry.text, moved = index in movedEntries))
    }
    val truncated = rows.size > maxRows
    return DiffDocument(if (truncated) rows.subList(0, maxRows) else rows, added, removed,
        paired.size, truncated, if (gaps) tailAfter else 0, if (gaps) tailOffset else 0)
}

/**
 * 按用户点击展开的隐藏段生成新文档。
 * [expanded] 是已展开段的起始新行号；[fileLines] 是完整的新文件内容（按行）。
 * 文件加载后还会补上文件末尾的隐藏段；展开后行数超限时仍按 [maxRows] 截断。
 */
internal fun expandDiff(doc: DiffDocument, fileLines: List<String>?, expanded: Set<Int>,
                        maxRows: Int = DIFF_MAX_ROWS): DiffDocument {
    if (fileLines == null || expanded.isEmpty()) return doc
    val out = ArrayList<DiffRow>(doc.rows.size + 32)
    for (row in doc.rows) {
        if (row.kind != DiffKind.GAP || row.gapStart !in expanded) {
            out.add(row)
            continue
        }
        val from = row.gapStart - 1
        val to = minOf(from + row.gapCount, fileLines.size)
        if (from < 0 || from >= to) {
            out.add(row)
            continue
        }
        for (i in from until to) {
            val newNo = i + 1
            out.add(DiffRow(DiffKind.CONTEXT, oldNo = newNo + row.oldOffset, newNo = newNo, text = fileLines[i]))
        }
    }
    if (doc.tailAfter > 0 && fileLines.size > doc.tailAfter) {
        val start = doc.tailAfter + 1
        if (start in expanded) {
            for (i in doc.tailAfter until fileLines.size) {
                val newNo = i + 1
                out.add(DiffRow(DiffKind.CONTEXT, oldNo = newNo + doc.tailOffset, newNo = newNo,
                    text = fileLines[i]))
            }
        } else {
            out.add(DiffRow(DiffKind.GAP, gapStart = start, gapCount = fileLines.size - doc.tailAfter,
                oldOffset = doc.tailOffset))
        }
    }
    val truncated = out.size > maxRows
    return doc.copy(rows = if (truncated) out.subList(0, maxRows) else out,
        truncated = doc.truncated || truncated)
}

private class DiffEntry(val kind: DiffKind, val oldNo: Int, val newNo: Int, val text: String)

private class HunkInfo(
    val entryIndex: Int,
    val oldStart: Int,
    val oldCount: Int,
    val newStart: Int,
    val newCount: Int
)

private class DiffBlock(val kind: DiffKind) {
    val lines = mutableListOf<String>()
    var firstEntry = -1
    var oldStart = 0
    var newStart = 0
}

private fun normalize(lines: List<String>): String {
    val trimmed = lines.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }
    return trimmed.joinToString("\n") { it.trim() }
}

private fun isMovable(key: String): Boolean {
    if (key.isEmpty()) return false
    val meaningful = key.split('\n').filter { it.isNotEmpty() }
    if (meaningful.none { line -> line.any { it.isLetterOrDigit() } }) return false
    return meaningful.size >= 2 || key.length >= 12
}

/** 删除块与新增块内容一致（忽略行首尾空白）时视为移动，返回（删除块, 新增块）下标对。 */
private fun matchMoves(blocks: List<DiffBlock>): List<Pair<Int, Int>> {
    val adds = mutableMapOf<String, ArrayDeque<Int>>()
    for ((index, block) in blocks.withIndex()) {
        if (block.kind != DiffKind.ADDED) continue
        val key = normalize(block.lines)
        if (!isMovable(key)) continue
        adds.getOrPut(key) { ArrayDeque() }.addLast(index)
    }
    if (adds.isEmpty()) return emptyList()
    val pairs = mutableListOf<Pair<Int, Int>>()
    for ((index, block) in blocks.withIndex()) {
        if (block.kind != DiffKind.REMOVED) continue
        val queue = adds[normalize(block.lines)] ?: continue
        val target = queue.removeFirstOrNull() ?: continue
        pairs.add(index to target)
    }
    return pairs
}
