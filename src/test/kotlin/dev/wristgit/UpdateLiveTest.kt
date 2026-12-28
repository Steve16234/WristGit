package dev.wristgit

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Opt-in live check of the update feed and asset download. Runs only when
 * WRISTGIT_LIVE_TEST is set; uses no GitHub credentials.
 */
class UpdateLiveTest {
    companion object {
        init { TestTexts.install() }
    }

    @Test fun releaseFeedYieldsDownloadableApk() {
        if (System.getenv("WRISTGIT_LIVE_TEST").orEmpty().isBlank()) return
        val release = GitHub.get("/repos/Steve16234/WristGit/releases/latest", "")
        // Pretend to be an older version so the current release looks like an update.
        val update = latestReleaseUpdate(release, "9.0.0") ?: latestReleaseUpdate(release, "0.0.1")
        assertNotNull("latest release should expose an APK asset", update)
        val info = update!!
        assertTrue(info.version.isNotBlank())
        assertTrue(info.assetName.endsWith(".apk"))
        assertTrue(info.assetUrl.startsWith("https://"))
        assertTrue(downloadUrlAllowed(info.assetUrl))
        openDownload(info.assetUrl, "").use { response ->
            assertEquals(200, response.connection.responseCode)
            var total = 0L
            response.connection.inputStream.use { input ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                }
            }
            assertTrue("downloaded ${total} bytes", total > 100_000)
            if (info.assetSize > 0) assertEquals(info.assetSize, total)
        }
    }
}
