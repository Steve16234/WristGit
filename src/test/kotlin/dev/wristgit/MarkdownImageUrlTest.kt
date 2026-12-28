package dev.wristgit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    @Test fun hostRules() {
        assertFalse(imageHostAllowed("localhost"))
        assertFalse(imageHostAllowed("device.local"))
        assertFalse(imageHostAllowed("192.168.1.2"))
        assertFalse(imageHostAllowed("[::1]"))
        assertFalse(imageHostAllowed("a:b"))
    }
}
