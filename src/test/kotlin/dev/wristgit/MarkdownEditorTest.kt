package dev.wristgit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownEditorTest {
    companion object {
        init { TestTexts.install() }
    }

    @Test fun inlineMarkersWrapSelectionAndInsertAtCursor() {
        assertEquals(MarkdownEdit("h**ell**o", 8, 8), applyMarkdown("hello", 1, 4, MarkdownAction.Bold))
        assertEquals(MarkdownEdit("h*ell*o", 6, 6), applyMarkdown("hello", 1, 4, MarkdownAction.Italic))
        assertEquals(MarkdownEdit("h~~ell~~o", 8, 8), applyMarkdown("hello", 1, 4, MarkdownAction.Strike))
        assertEquals(MarkdownEdit("h`ell`o", 6, 6), applyMarkdown("hello", 1, 4, MarkdownAction.Code))

        assertEquals(MarkdownEdit("hello****", 7, 7), applyMarkdown("hello", 5, 5, MarkdownAction.Bold))
        assertEquals(MarkdownEdit("hello**", 6, 6), applyMarkdown("hello", 5, 5, MarkdownAction.Italic))
        assertEquals(MarkdownEdit("hello~~~~", 7, 7), applyMarkdown("hello", 5, 5, MarkdownAction.Strike))
        assertEquals(MarkdownEdit("hello``", 6, 6), applyMarkdown("hello", 5, 5, MarkdownAction.Code))

        assertEquals(MarkdownEdit("h**ell**o", 8, 8), applyMarkdown("hello", 4, 1, MarkdownAction.Bold))
        assertEquals(MarkdownEdit("hello****", 7, 7), applyMarkdown("hello", 99, 99, MarkdownAction.Bold))
    }

    @Test fun codeBlockAndLinks() {
        assertEquals(MarkdownEdit("```\nkotlin\n```", 14, 14),
            applyMarkdown("kotlin", 0, 6, MarkdownAction.CodeBlock))
        assertEquals(MarkdownEdit("```\n\n```", 4, 4), applyMarkdown("", 0, 0, MarkdownAction.CodeBlock))

        assertEquals(MarkdownEdit("see [docs]()", 11, 11), applyMarkdown("see docs", 4, 8, MarkdownAction.Link))
        assertEquals(MarkdownEdit("[]()", 1, 1), applyMarkdown("", 0, 0, MarkdownAction.Link))
        assertEquals(MarkdownEdit("![]()", 2, 2), applyMarkdown("", 0, 0, MarkdownAction.Image))
        assertEquals(MarkdownEdit("![pic]()", 7, 7), applyMarkdown("pic", 0, 3, MarkdownAction.Image))
    }

    @Test fun headingsAndQuotesApplyToCurrentOrSelectedLines() {
        assertEquals(MarkdownEdit("# hello", 5, 5), applyMarkdown("hello", 3, 3, MarkdownAction.Heading))
        assertEquals(MarkdownEdit("## title", 4, 4), applyMarkdown("# title", 3, 3, MarkdownAction.Heading))
        assertEquals(MarkdownEdit("###### title", 7, 7), applyMarkdown("###### title", 7, 7, MarkdownAction.Heading))
        assertEquals(MarkdownEdit("# a\n# b", 0, 7), applyMarkdown("a\nb", 0, 3, MarkdownAction.Heading))

        assertEquals(MarkdownEdit("> a\n> b", 0, 7), applyMarkdown("a\nb", 0, 3, MarkdownAction.Quote))
        assertEquals(MarkdownEdit("> a", 2, 2), applyMarkdown("a", 0, 0, MarkdownAction.Quote))
        assertEquals(MarkdownEdit("> a", 3, 3), applyMarkdown("> a", 3, 3, MarkdownAction.Quote))
        assertEquals(MarkdownEdit("> a\n> \n> b", 0, 10), applyMarkdown("a\n\nb", 0, 4, MarkdownAction.Quote))
    }

    @Test fun listsAndTaskItemsPrefixEachLineOnce() {
        assertEquals(MarkdownEdit("- a\n- b", 0, 7), applyMarkdown("a\nb", 0, 3, MarkdownAction.Bullet))
        assertEquals(MarkdownEdit("- item", 6, 6), applyMarkdown("item", 4, 4, MarkdownAction.Bullet))
        assertEquals(MarkdownEdit("- item", 6, 6), applyMarkdown("- item", 6, 6, MarkdownAction.Bullet))
        assertEquals(MarkdownEdit("* item", 6, 6), applyMarkdown("* item", 6, 6, MarkdownAction.Bullet))

        assertEquals(MarkdownEdit("1. a\n2. b", 0, 9), applyMarkdown("a\nb", 0, 3, MarkdownAction.Ordered))
        assertEquals(MarkdownEdit("1. todo", 7, 7), applyMarkdown("todo", 4, 4, MarkdownAction.Ordered))
        assertEquals(MarkdownEdit("1. first", 8, 8), applyMarkdown("1. first", 8, 8, MarkdownAction.Ordered))

        assertEquals(MarkdownEdit("- [ ] todo", 10, 10), applyMarkdown("todo", 4, 4, MarkdownAction.Task))
        assertEquals(MarkdownEdit("- [x] done", 10, 10), applyMarkdown("- [x] done", 10, 10, MarkdownAction.Task))
        assertEquals(MarkdownEdit("- [ ] a\n- [ ] b", 0, 15), applyMarkdown("a\nb", 0, 3, MarkdownAction.Task))
    }

    @Test fun dividerStaysOnItsOwnLine() {
        assertEquals(MarkdownEdit("---", 3, 3), applyMarkdown("", 0, 0, MarkdownAction.Divider))
        assertEquals(MarkdownEdit("hello\n---", 9, 9), applyMarkdown("hello", 5, 5, MarkdownAction.Divider))
        assertEquals(MarkdownEdit("---\nhello", 4, 4), applyMarkdown("hello", 0, 0, MarkdownAction.Divider))
        assertEquals(MarkdownEdit("a\n---\nb", 5, 5), applyMarkdown("a\nb", 1, 1, MarkdownAction.Divider))
    }

    @Test fun previewStopsAtTheSharedMarkdownLimit() {
        assertEquals(MarkdownPreview("hello", false), markdownPreviewContent("hello"))
        val exact = "x".repeat(MD_LIMIT)
        assertEquals(MarkdownPreview(exact, false), markdownPreviewContent(exact))
        val large = "y".repeat(MD_LIMIT + 5)
        val preview = markdownPreviewContent(large)
        assertEquals(MD_LIMIT, preview.text.length)
        assertTrue(preview.truncated)
    }
}
