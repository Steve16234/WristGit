package dev.wristgit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownImageUrlTest {

    companion object {
        init { TestTexts.install() }
    }

    private val readme = "https://raw.githubusercontent.com/owner/repo/main/docs/README.md"

    @Test fun resolvesRelativeImagesAgainstBase() {
        assertEquals(
            "https://raw.githubusercontent.com/owner/repo/main/docs/demo.png",
            markdownImageUrl(readme, "demo.png")
        )
        assertEquals(
            "https://raw.githubusercontent.com/owner/repo/main/screens/1.png",
            markdownImageUrl(readme, "../screens/1.png")
        )
        assertNull(markdownImageUrl(null, "demo.png"))
    }

    @Test fun acceptsAbsoluteHttpsAndRewritesGithubBlobUrls() {
        assertEquals(
            "https://raw.githubusercontent.com/owner/repo/main/demo.png",
            markdownImageUrl(null, "https://github.com/owner/repo/blob/main/demo.png")
        )
        assertEquals(
            "https://raw.githubusercontent.com/owner/repo/main/demo.png",
            markdownImageUrl(null, "https://github.com/owner/repo/raw/main/demo.png")
        )
        assertEquals(
            "https://user-images.githubusercontent.com/1/demo.png",
            markdownImageUrl(null, "https://user-images.githubusercontent.com/1/demo.png")
        )
        assertEquals(
            "https://shields.io/badge/a-b-green",
            markdownImageUrl(null, "https://shields.io/badge/a-b-green")
        )
        assertEquals(
            "https://example.com/a%20b.png",
            markdownImageUrl(null, "https://example.com/a b.png")
        )
    }

    @Test fun rejectsUnsafeDestinations() {
        assertNull(markdownImageUrl(null, "http://example.com/a.png"))
        assertNull(markdownImageUrl(null, "file:///etc/passwd"))
        assertNull(markdownImageUrl(null, "javascript:alert(1)"))
        assertNull(markdownImageUrl(null, "https://user:pass@example.com/a.png"))
        assertNull(markdownImageUrl(null, "https://localhost/a.png"))
        assertNull(markdownImageUrl(null, "https://127.0.0.1/a.png"))
        assertNull(markdownImageUrl(null, "https://example.com:8443/a.png"))
        assertNull(markdownImageUrl(null, ""))
    }

    @Test fun rewritesGithubSiteRelativeImagePaths() {
        assertEquals(
            "https://raw.githubusercontent.com/owner/repo/main/png/%E6%8E%A8%E8%8D%90.png",
            markdownImageUrl(readme, "/owner/repo/raw/main/png/推荐.png")
        )
        assertEquals(
            "https://raw.githubusercontent.com/owner/repo/main/demo.png",
            markdownImageUrl(readme, "/owner/repo/blob/main/demo.png")
        )
        assertEquals(
            "https://raw.githubusercontent.com/owner/repo/main/demo.png?raw=true",
            markdownImageUrl(readme, "/owner/repo/raw/main/demo.png?raw=true")
        )
    }

    @Test fun convertsHtmlImagesToMarkdown() {
        val html = """<div align="center">
  <a href="/owner/repo/blob/main/png/a.png"><img src="/owner/repo/raw/main/png/推荐.png" width="32%" alt="推荐页"></a>
  <img src='https://example.com/a b.png?x=1&amp;y=2' alt="a]b">
  <img data-src="https://wrong.example/x.png">
</div>"""
        val markdown = markdownHtmlImages(html)
        assertTrue(markdown.contains("![推荐页](/owner/repo/raw/main/png/推荐.png)"))
        assertTrue(markdown.contains("![a\\]b](<https://example.com/a b.png?x=1&y=2>)"))
        assertFalse(markdown.contains("wrong.example"))
        assertFalse(markdown.contains("<img"))
        assertEquals("plain text", markdownHtmlImages("plain text"))
    }

    @Test fun hostRules() {
        assertFalse(imageHostAllowed("localhost"))
        assertFalse(imageHostAllowed("device.local"))
        assertFalse(imageHostAllowed("192.168.1.2"))
        assertFalse(imageHostAllowed("[::1]"))
        assertFalse(imageHostAllowed("a:b"))
    }
}
