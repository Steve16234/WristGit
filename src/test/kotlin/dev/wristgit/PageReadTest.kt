package dev.wristgit

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class PageReadTest {
    private fun complete(result: Result<Int>, markerPresent: Boolean, latest: Boolean) =
        mutableListOf<String>().apply {
            result.completePageRead(markerPresent, latest,
                { add("remove") }, { add("file $it") }, { add("retry") })
        }

    @Test fun backFromFile20To19DiscardsBothOutcomesForFile21() {
        // The local move resets the body, but the page still has the same request ID.
        for (result in listOf(Result.success(21), Result.failure(IOException()))) {
            assertEquals(emptyList<String>(), complete(result, markerPresent = false, latest = true))
        }
    }

    @Test fun doubleTapRetiresOnlyTheOlderLoadingRow() {
        assertEquals(listOf("remove"), complete(Result.failure(IOException()), true, false))
    }

    @Test fun currentRequestShowsFileOrRetryAfterRemovingLoader() {
        assertEquals(listOf("remove", "file 21"), complete(Result.success(21), true, true))
        assertEquals(listOf("remove", "retry"), complete(Result.failure(IOException()), true, true))
    }
}
