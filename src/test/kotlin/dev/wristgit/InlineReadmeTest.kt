package dev.wristgit

import org.junit.Assert.*
import org.junit.Test

class InlineReadmeTest {
    companion object {
        init { TestTexts.install() }
    }

    private fun preview(content: String?) =
        SourceFile(Entry("README.md", "README.md", "file", 0, ""), content, null).readmePreview()

    @Test fun preservesMarkdownAndHandlesEmptyFiles() {
        assertNull(preview(null))
        assertNull(preview("  \n"))
        assertEquals("# 标题\n\n内容", preview("# 标题\n\n内容"))
    }

    @Test fun limitsUtf8WithoutSplittingMultibyteCharacters() {
        val prefix = "a".repeat(MD_LIMIT - 1)
        assertEquals(prefix, preview(prefix + "文"))
        assertEquals(prefix + "a", preview(prefix + "a文"))
    }
}
