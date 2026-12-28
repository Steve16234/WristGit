package dev.wristgit

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RepositoryTest {
    companion object {
        init { TestTexts.install() }
    }

    @Test fun pathAndBranchAreEncodedSeparately() {
        assertEquals("/repos/a/b/contents/x%20y/a%23%2B.kt?ref=fix%2Fone",
            contentsPath("a/b", "x y/a#+.kt", "fix/one"))
        assertEquals("/repos/a/b/contents", contentsPath("a/b", "", null))
        assertThrows(IllegalArgumentException::class.java) { contentsPath("a/b", "../x", null) }
    }

    @Test fun upstreamOnlyForValidForks() {
        assertEquals("up/stream", parseUpstream(JSONObject("""{"fork":true,"parent":{"full_name":"up/stream"}}""")))
        assertNull(parseUpstream(JSONObject("""{"fork":false,"parent":{"full_name":"up/stream"}}""")))
        assertNull(parseUpstream(JSONObject("""{"fork":true}""")))
        assertEquals("up/stream", parseUpstream(JSONObject("""{"fork":true,"parent":{"full_name":""},
            "source":{"full_name":"up/stream"}}""")))
        assertNull(parseUpstream(JSONObject("""{"fork":true,"parent":{"full_name":"../evil"}}""")))
        assertNull(parseUpstream(JSONObject("""{"fork":true,"parent":{"full_name":"onlyowner"}}""")))
        assertNull(parseUpstream(JSONObject("""{"fork":true,"parent":{"full_name":"a/b c"}}""")))
    }

    @Test fun forkInfoCarriesUpstreamBranchAndPush() {
        fun json(push: Boolean = true, branch: String = "main", fork: Boolean = true) = JSONObject()
            .put("fork", fork)
            .put("parent", JSONObject().put("full_name", "up/stream"))
            .put("default_branch", branch)
            .put("permissions", JSONObject().put("push", push))
        val info = parseFork(json(), "me/fork")!!
        assertEquals("up/stream", info.upstream)
        assertEquals("main", info.branch)
        assertTrue(info.canPush)
        assertNull(parseFork(json(), "up/stream"))
        assertNull(parseFork(json(fork = false), "me/fork"))
        assertFalse(parseFork(json(push = false), "me/fork")!!.canPush)
        val maintain = JSONObject().put("fork", true)
            .put("parent", JSONObject().put("full_name", "up/stream"))
            .put("default_branch", "../bad")
            .put("permissions", JSONObject().put("maintain", true))
        val invalidBranch = parseFork(maintain, "me/fork")!!
        assertEquals("", invalidBranch.branch)
        assertTrue(invalidBranch.canPush)
        val noPermissions = JSONObject().put("fork", true)
            .put("parent", JSONObject().put("full_name", "up/stream"))
            .put("default_branch", "main")
        assertFalse(parseFork(noPermissions, "me/fork")!!.canPush)
    }

    @Test fun foldersBeforeFilesAndNullUrls() {
        val items = parseDirectory(JSONArray("""[
            {"name":"a","path":"a","type":"file","size":5},
            {"name":"z","path":"z","type":"dir","download_url":null}
        ]"""))
        assertEquals(listOf("z", "a"), items.map { it.name })
        assertEquals("", items.first().url)
    }

    @Test fun decodeMarkdownAndRejectBinary() {
        val data = JSONObject("""{"name":"README.MD","type":"file","path":"README.MD",
            "encoding":"base64","size":4,"content":"IyBB\nCg=="}""")
        val file = parseSource(data)
        assertTrue(file.markdown)
        assertEquals("# A\n", file.text)
        assertNull(parseSource(data.put("content", "AA==")).text)
        assertNull(parseSource(data.put("size", 999999).put("content", "invalid")).text)
    }

    @Test fun assetsAndSourceArchivesRemainDistinct() {
        val release = parseRelease("a/b", JSONObject("""{
            "tag_name":"v1","name":null,"prerelease":true,
            "assets":[{"name":"app.apk","size":125,"browser_download_url":"https://github.com/a/b/releases/download/v1/app.apk"}],
            "zipball_url":"https://api.github.com/repos/a/b/zipball/v1"
        }"""))
        assertEquals("v1", release.name)
        assertTrue(release.prerelease)
        assertTrue(release.assets.single().valid())
        assertEquals("b-v1.zip", release.archives.single().filename())
    }

    @Test fun safeDownloadsAndLinks() {
        assertFalse(Download("x","https://github.com.example.org/foo").valid())
        assertFalse(Download("x","https://github.com@evil.org/foo").valid())
        assertFalse(Download("x","http://github.com/foo").valid())
        assertFalse(Download("x","https://raw.githubusercontent.com/file?token=x").valid())
        assertFalse('/' in Download("../x", "").filename())
        assertNull(webLink(null, "javascript:alert(1)"))
        assertNull(webLink(null, "file:///etc/hosts"))
    }

    @Test fun paginateWithoutLosingCharacters() {
        val text = "x\n".repeat(81) + "a".repeat(14000)
        val parts = sourceChunks(text)
        assertEquals(81, parts[1].startLine)
        assertEquals(text, parts.joinToString("") { it.value })
    }
}
