package dev.wristgit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DiffFormatTest {
    @Test fun parsesHunkHeadersContextAndChangedLines() {
        val patch = """
            @@ -10,4 +12,5 @@ fun f()
             context
            -old
            +new
            +another
        """.trimIndent()
        val doc = parseDiff(patch)
        assertFalse(doc.truncated)
        assertEquals(2, doc.added)
        assertEquals(1, doc.removed)
        assertEquals(0, doc.movedBlocks)
        // 首个 hunk 从第 12 行开始，前面 1..11 行被折叠成 GAP 条。
        val rows = doc.rows
        assertEquals(DiffKind.GAP, rows[0].kind)
        assertEquals(1, rows[0].gapStart)
        assertEquals(11, rows[0].gapCount)
        val content = rows.drop(1)
        assertEquals(DiffKind.HUNK, content[0].kind)
        assertEquals("@@ -10,4 +12,5 @@ fun f()", content[0].text)
        assertEquals(DiffKind.CONTEXT, content[1].kind)
        assertEquals(10, content[1].oldNo)
        assertEquals(12, content[1].newNo)
        assertEquals("context", content[1].text)
        assertEquals(DiffKind.REMOVED, content[2].kind)
        assertEquals(11, content[2].oldNo)
        assertEquals(0, content[2].newNo)
        assertEquals("old", content[2].text)
        assertEquals(DiffKind.ADDED, content[3].kind)
        assertEquals(0, content[3].oldNo)
        assertEquals(13, content[3].newNo)
        assertEquals("new", content[3].text)
        assertEquals(DiffKind.ADDED, content[4].kind)
        assertEquals(14, content[4].newNo)
        assertEquals("another", content[4].text)
    }

    @Test fun restartsNumberingForEachHunkAndIgnoresNoNewlineMarker() {
        val patch = "@@ -1,2 +1,2 @@\n a\n-b\n+c\n@@ -40,2 +40,3 @@\n d\n+e\n\\ No newline at end of file\n"
        val doc = parseDiff(patch)
        val hunks = doc.rows.filter { it.kind == DiffKind.HUNK }
        assertEquals(2, hunks.size)
        val added = doc.rows.first { it.kind == DiffKind.ADDED && it.text == "e" }
        assertEquals(41, added.newNo)
        assertEquals(DiffKind.REMOVED, doc.rows.first { it.text == "b" }.kind)
        assertEquals(2, doc.added)
        assertEquals(1, doc.removed)
    }

    @Test fun blankContextLineAdvancesBothLineNumbers() {
        val patch = "@@ -5,3 +5,3 @@\n a\n \n+b\n"
        val doc = parseDiff(patch)
        val context = doc.rows.first { it.kind == DiffKind.CONTEXT && it.text.isEmpty() }
        assertEquals(6, context.oldNo)
        assertEquals(6, context.newNo)
        val added = doc.rows.first { it.kind == DiffKind.ADDED }
        assertEquals(7, added.newNo)
    }

    @Test fun marksMovedBlockOnBothEnds() {
        val patch = """
            @@ -1,5 +1,3 @@
             fun oldPlace() {
            -    val a = 1
            -    val b = 2
            -    compute(a, b)
             }
            @@ -20,3 +18,6 @@
                 return
            +    val a = 1
            +    val b = 2
            +    compute(a, b)
             }
        """.trimIndent()
        val doc = parseDiff(patch)
        assertEquals(1, doc.movedBlocks)
        val source = doc.rows.first { it.kind == DiffKind.MOVE_SOURCE }
        assertEquals(3, source.movedLines)
        assertEquals(19, source.targetLine)
        val target = doc.rows.first { it.kind == DiffKind.MOVE_TARGET }
        assertEquals(3, target.movedLines)
        assertEquals(2, target.targetLine)
        val sourceIndex = doc.rows.indexOf(source)
        val targetIndex = doc.rows.indexOf(target)
        assertTrue(doc.rows[sourceIndex + 1].kind == DiffKind.REMOVED)
        assertTrue(doc.rows[targetIndex + 1].kind == DiffKind.ADDED)
        assertTrue(targetIndex > sourceIndex)
        // 移动块两端的代码行全部标蓝，其余行（包括上下文）不标。
        val movedRows = doc.rows.filter { it.moved }
        assertEquals(6, movedRows.size)
        assertEquals(listOf("val a = 1", "val b = 2", "compute(a, b)", "val a = 1", "val b = 2", "compute(a, b)"),
            movedRows.map { it.text.trim() })
        assertTrue(doc.rows.none { it.kind == DiffKind.CONTEXT && it.moved })
        assertTrue(doc.rows.none { it.kind == DiffKind.HUNK && it.moved })
    }

    @Test fun treatsIndentChangesAsMove() {
        val patch = """
            @@ -1,4 +1,2 @@
            -        run("alpha")
            -        run("beta")
             keep()
            @@ -30,2 +28,4 @@
            +    run("alpha")
            +    run("beta")
        """.trimIndent()
        val doc = parseDiff(patch)
        assertEquals(1, doc.movedBlocks)
        val target = doc.rows.first { it.kind == DiffKind.MOVE_TARGET }
        assertEquals(1, target.targetLine)
    }

    @Test fun doesNotMarkUnrelatedOrTrivialBlocksAsMoved() {
        val unrelated = "@@ -1,2 +1,2 @@\n-alpha()\n+beta()\n"
        assertEquals(0, parseDiff(unrelated).movedBlocks)
        // 纯括号或短语句在重排时很常见，不应被当成移动。
        val braces = "@@ -1,3 +1,3 @@\n-}\n-}\n+}\n+}\n"
        assertEquals(0, parseDiff(braces).movedBlocks)
        val short = "@@ -1,2 +1,2 @@\n-return\n+return\n"
        assertEquals(0, parseDiff(short).movedBlocks)
    }

    @Test fun treatsLongSingleLineAsMoveWhenContentMatches() {
        val patch = "@@ -1,2 +1,2 @@\n-    refreshSessionToken(client, scope)\n+    refreshSessionToken(client, scope)\n"
        val doc = parseDiff(patch)
        assertEquals(1, doc.movedBlocks)
        assertEquals(1, doc.rows.first { it.kind == DiffKind.MOVE_SOURCE }.movedLines)
    }

    @Test fun truncatesRowsAndReportsFlag() {
        val patch = "@@ -1,10 +1,10 @@\n" + (1..10).joinToString("\n") { "+line $it" }
        val doc = parseDiff(patch, maxRows = 4)
        assertTrue(doc.truncated)
        assertEquals(4, doc.rows.size)
        assertEquals(10, doc.added)
        assertEquals(0, doc.removed)
    }

    @Test fun emptyOrNonDiffInputYieldsEmptyDocument() {
        val empty = parseDiff("")
        assertTrue(empty.rows.isEmpty())
        assertEquals(0, empty.added)
        assertEquals(0, empty.removed)
        assertEquals(0, empty.movedBlocks)
        assertFalse(empty.truncated)
        val raw = parseDiff("diff --git a/x b/x\n--- a/x\n+++ b/x\n")
        assertTrue(raw.rows.isEmpty())
    }

    @Test fun createsGapsBeforeFirstHunkAndBetweenHunks() {
        val patch = """
            @@ -10,4 +10,4 @@
             ctx1
            -old
            +new
             ctx2
             ctx3
            @@ -40,2 +40,2 @@
             ctx4
            -a
            +b
        """.trimIndent()
        val doc = parseDiff(patch)
        val gaps = doc.rows.filter { it.kind == DiffKind.GAP }
        assertEquals(2, gaps.size)
        assertEquals(1, gaps[0].gapStart)
        assertEquals(9, gaps[0].gapCount)
        assertEquals(0, gaps[0].oldOffset)
        assertEquals(14, gaps[1].gapStart)
        assertEquals(26, gaps[1].gapCount)
        assertEquals(0, gaps[1].oldOffset)
        assertEquals(41, doc.tailAfter)
        assertEquals(0, doc.tailOffset)
    }

    @Test fun gapsDisabledLeavesRowsUntouched() {
        val patch = "@@ -10,2 +10,2 @@\n a\n-b\n+c\n@@ -40,2 +40,2 @@\n a\n-b\n+c\n"
        val doc = parseDiff(patch, gaps = false)
        assertTrue(doc.rows.none { it.kind == DiffKind.GAP })
        assertEquals(0, doc.tailAfter)
    }

    @Test fun gapOffsetTracksDeletedLines() {
        val patch = """
            @@ -5,3 +5,2 @@
            -x
             ctxA
             ctxB
            @@ -30,2 +29,2 @@
             ctxC
             ctxD
        """.trimIndent()
        val doc = parseDiff(patch)
        val gaps = doc.rows.filter { it.kind == DiffKind.GAP }
        assertEquals(2, gaps.size)
        assertEquals(1, gaps[0].gapStart)
        assertEquals(4, gaps[0].gapCount)
        val gap = gaps[1]
        assertEquals(7, gap.gapStart)
        assertEquals(22, gap.gapCount)
        assertEquals(1, gap.oldOffset)
        assertEquals(30, doc.tailAfter)
        assertEquals(1, doc.tailOffset)

        val lines = (1..40).map { "line $it" }
        val expanded = expandDiff(doc, lines, setOf(gap.gapStart))
        val inserted = expanded.rows.filter { it.kind == DiffKind.CONTEXT && it.text.startsWith("line ") }
        assertEquals(22, inserted.size)
        assertEquals(7, inserted.first().newNo)
        assertEquals(8, inserted.first().oldNo)
        assertEquals("line 7", inserted.first().text)
        assertEquals(28, inserted.last().newNo)
        assertEquals(29, inserted.last().oldNo)
        // 文件加载后，末尾补出尾部隐藏段。
        val tail = expanded.rows.last()
        assertEquals(DiffKind.GAP, tail.kind)
        assertEquals(31, tail.gapStart)
        assertEquals(10, tail.gapCount)
        assertEquals(1, tail.oldOffset)
    }

    @Test fun expandsTailGapWhenTapped() {
        val patch = "@@ -10,2 +10,2 @@\n a\n-b\n+c\n"
        val lines = (1..30).map { "line $it" }
        val base = parseDiff(patch)
        val withTail = expandDiff(base, lines, setOf(1))
        // 首段展开 → 出现尾部 GAP
        val tail = withTail.rows.last()
        assertEquals(DiffKind.GAP, tail.kind)
        assertEquals(12, tail.gapStart)
        assertEquals(19, tail.gapCount)

        val full = expandDiff(base, lines, setOf(1, tail.gapStart))
        assertTrue(full.rows.none { it.kind == DiffKind.GAP })
        // 9 行开头隐藏段 + 19 行末尾隐藏段；patch 自带的 a/c 行不是 "line " 前缀。
        val added = full.rows.count { it.kind == DiffKind.CONTEXT && it.text.startsWith("line ") }
        assertEquals(9 + 19, added)
        val lastContext = full.rows.last()
        assertEquals(30, lastContext.newNo)
        assertEquals(30, lastContext.oldNo)
        assertEquals("line 30", lastContext.text)
    }

    @Test fun expansionRespectsRowLimit() {
        val patch = "@@ -10,2 +10,2 @@\n a\n-b\n+c\n"
        val base = parseDiff(patch, maxRows = 100)
        val lines = (1..200).map { "line $it" }
        val expanded = expandDiff(base, lines, setOf(1), maxRows = 5)
        assertTrue(expanded.truncated)
        assertEquals(5, expanded.rows.size)
    }

    @Test fun expandWithoutFileReturnsOriginalDocument() {
        val patch = "@@ -10,2 +10,2 @@\n a\n-b\n+c\n"
        val base = parseDiff(patch)
        assertSame(base, expandDiff(base, null, setOf(1)))
    }
}
