package dev.wristgit

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class UpdateTest {
    companion object {
        init { TestTexts.install() }
    }

    private fun release(
        tag: String,
        assets: List<Pair<String, String>>,
        body: String = "notes",
        name: String = "WristGit ${tag.removePrefix("v")}",
        draft: Boolean = false,
        prerelease: Boolean = false
    ): JSONObject {
        val array = JSONArray()
        assets.forEach { (assetName, url) ->
            array.put(JSONObject().put("name", assetName).put("browser_download_url", url).put("size", 1234))
        }
        return JSONObject().put("tag_name", tag).put("name", name).put("body", body)
            .put("draft", draft).put("prerelease", prerelease).put("assets", array)
    }

    private fun apk(version: String) = "WristGit-$version.apk" to
        "https://github.com/Steve16234/WristGit/releases/download/v$version/WristGit-$version.apk"

    @Test fun comparesVersionsNumerically() {
        assertTrue(isNewerVersion("v0.5.0", "0.4.0"))
        assertTrue(isNewerVersion("0.10.0", "0.9.9"))
        assertTrue(isNewerVersion("v1.0", "0.9.9"))
        assertTrue(isNewerVersion("v0.4.1", "0.4.0"))
        assertTrue(isNewerVersion("v0.5.0-beta", "0.4.0"))
        assertTrue(isNewerVersion("v0.5.0.1", "0.5.0"))
        assertFalse(isNewerVersion("v0.4.0", "0.4.0"))
        assertFalse(isNewerVersion("v0.4.0", "0.4.0-builtin"))
        assertFalse(isNewerVersion("v0.4.0", "0.4.1"))
        assertFalse(isNewerVersion("v0.4", "0.4.0"))
        assertEquals(0, compareVersions("v0.4", "0.4.0"))
        assertNull(compareVersions("nightly", "0.4.0"))
        assertNull(compareVersions("v0.5.0", ""))
        assertFalse(isNewerVersion("", "0.4.0"))
        assertFalse(isNewerVersion("v0.5.0", ""))
        assertEquals(listOf(0, 4, 0), versionParts(" V0.4.0-builtin "))
        assertNull(versionParts("v"))
        assertNull(versionParts("v0..1"))
        assertNull(versionParts("v-1.2"))
    }

    @Test fun picksNewerReleaseWithDownloadableApk() {
        val update = latestReleaseUpdate(release("v0.5.0", listOf("checksums.txt" to
            "https://github.com/Steve16234/WristGit/releases/download/v0.5.0/checksums.txt", apk("0.5.0"))),
            "0.4.0")
        assertNotNull(update)
        assertEquals("0.5.0", update!!.version)
        assertEquals("WristGit 0.5.0", update.title)
        assertEquals("notes", update.notes)
        assertEquals("WristGit-0.5.0.apk", update.assetName)
        assertEquals(1234L, update.assetSize)
        assertEquals("https://github.com/Steve16234/WristGit/releases/download/v0.5.0/WristGit-0.5.0.apk",
            update.assetUrl)
        // A local preview build of the same release is not newer.
        assertNull(latestReleaseUpdate(release("v0.4.0", listOf(apk("0.4.0"))), "0.4.0-builtin"))
    }

    @Test fun ignoresOlderDraftPrereleaseAndIncompleteReleases() {
        assertNull(latestReleaseUpdate(release("v0.4.0", listOf(apk("0.4.0"))), "0.4.0"))
        assertNull(latestReleaseUpdate(release("v0.3.9", listOf(apk("0.3.9"))), "0.4.0"))
        assertNull(latestReleaseUpdate(release("v0.5.0", listOf(apk("0.5.0")), draft = true), "0.4.0"))
        assertNull(latestReleaseUpdate(release("v0.5.0", listOf(apk("0.5.0")), prerelease = true), "0.4.0"))
        assertNull(latestReleaseUpdate(release("v0.5.0", listOf("source.zip" to
            "https://github.com/Steve16234/WristGit/archive/v0.5.0.zip")), "0.4.0"))
        assertNull(latestReleaseUpdate(release("v0.5.0", emptyList()), "0.4.0"))
        assertNull(latestReleaseUpdate(release("v0.5.0", listOf("WristGit-0.5.0.apk" to
            "https://evil.example/WristGit-0.5.0.apk")), "0.4.0"))
        val noAssets = JSONObject().put("tag_name", "v0.5.0").put("draft", false)
        assertNull(latestReleaseUpdate(noAssets, "0.4.0"))
        assertNull(latestReleaseUpdate(JSONObject().put("tag_name", "").put("assets", JSONArray()), "0.4.0"))
    }

    @Test fun prefersUpdateServerThenGithubFallback() {
        val info = latestReleaseUpdate(release("v0.5.0", listOf(apk("0.5.0"))), "0.4.0")!!
        val sources = updateDownloadSources(info)
        assertEquals(2, sources.size)
        assertEquals("https://154.222.27.191:14313/update/WristGit-0.5.0.apk", sources[0].url)
        assertTrue(sources[0].pinned)
        assertEquals(info.assetUrl, sources[1].url)
        assertFalse(sources[1].pinned)
        val fingerprint = BuiltInUpdate.fingerprint()
        assertNotNull(fingerprint)
        assertEquals(64, fingerprint!!.length)
        assertTrue(fingerprint.matches(Regex("[0-9a-f]{64}")))
        assertNull(BuiltInUpdate.url("bad/version"))
        assertNull(BuiltInUpdate.url(""))
        assertNull(BuiltInUpdate.url("../etc"))
        assertEquals("https://154.222.27.191:14313/update/WristGit-0.5.0.apk", BuiltInUpdate.url(" 0.5.0 "))
    }

    @Test fun limitsReleaseNotesAndFallsBackToTagName() {
        val longNotes = "n".repeat(5000)
        val update = latestReleaseUpdate(release("v0.6.0", listOf(apk("0.6.0")), body = longNotes, name = ""),
            "0.4.0")!!
        assertEquals(1202, update.notes.length)
        assertTrue(update.notes.endsWith("\n…"))
        assertEquals("WristGit 0.6.0", update.title)
    }
}
