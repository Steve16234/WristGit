package dev.wristgit

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RelayDownloadsTest {
    companion object {
        init { TestTexts.install() }
    }

    @Test fun relayAllowsOnlyGithubHosts() {
        for (host in listOf("api.github.com", "github.com", "avatars.githubusercontent.com",
            "release-assets.githubusercontent.com", "raw.githubusercontent.com", "codeload.github.com",
            "objects.githubusercontent.com", "pipelines.actions.githubusercontent.com",
            "results-receiver.actions.githubusercontent.com", "productionresultssa12.blob.core.windows.net")) {
            assertTrue(host, relayHostAllowed(host))
        }
        for (host in listOf("example.com", "avatars.githubusercontent.com.evil.org",
            "release-assets.githubusercontent.com.evil.org", "raw.githubusercontent.com.evil.org",
            "codeload.github.com.evil.org", "github.com.evil.org")) {
            assertFalse(host, relayHostAllowed(host))
        }
    }

    @Test fun downloadUrlsStayOnGithubHosts() {
        for (url in listOf(
            "https://github.com/a/b/releases/download/v1/app.apk",
            "https://api.github.com/repos/a/b/actions/artifacts/1/zip",
            "https://release-assets.githubusercontent.com/github-production-release-asset/x",
            "https://raw.githubusercontent.com/a/b/main/x.txt",
            "https://codeload.github.com/a/b/legacy.zip/refs/tags/v1",
            "https://objects.githubusercontent.com/x",
            "https://pipelines.actions.githubusercontent.com/x",
            "https://productionresultssa3.blob.core.windows.net/x",
        )) assertTrue(url, downloadUrlAllowed(url))
        for (url in listOf(
            "http://github.com/a/b", "https://example.com/a.zip",
            "https://github.com@evil.org/a.zip", "https://avatars.githubusercontent.com/u/1",
            "https://release-assets.githubusercontent.com:8443/x",
            "https://github.com/a.zip#frag", "not a url",
        )) assertFalse(url, downloadUrlAllowed(url))
    }

    @Test fun artifactDownloadKeepsApiUrlAndToken() {
        val item = JSONObject().put("name", "build-output").put("size_in_bytes", 2048)
            .put("archive_download_url", "https://api.github.com/repos/a/b/actions/artifacts/7/zip")
        val download = artifactDownload(item, "token")!!
        assertEquals("build-output.zip", download.name)
        assertEquals("https://api.github.com/repos/a/b/actions/artifacts/7/zip", download.url)
        assertEquals("token", download.token)
        assertEquals(2048L, download.size)
        assertNull(artifactDownload(item.put("archive_download_url", "https://evil.example/zip"), "token"))
        assertNull(artifactDownload(item.put("archive_download_url", ""), "token"))
        assertEquals("artifact.zip", artifactDownload(JSONObject().put("archive_download_url",
            "https://api.github.com/repos/a/b/actions/artifacts/8/zip"), "t")!!.name)
    }

    @Test fun downloadFailuresAreReadable() {
        assertEquals("登录已失效，请重新登录", downloadError(401))
        assertEquals("无权下载该文件", downloadError(403))
        assertEquals("文件不存在或已删除", downloadError(404))
        assertEquals("文件已过期", downloadError(410))
        assertEquals("请求过多，请稍后再试", downloadError(429))
        assertEquals("下载失败（HTTP 500）", downloadError(500))
    }
}
