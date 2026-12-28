package dev.wristgit

import org.junit.Assert.assertEquals
import org.junit.Test

class PreferencesTest {
    companion object {
        init { TestTexts.install() }
    }

    private val queries = Queries("android", "stars", "best", 10, "open", "updated")

    @Test fun missingOrObsoleteValuesFallBackToDefaults() {
        assertEquals(Palette.GITHUB_LIGHT, Options.palette.resolve("retired"))
        assertEquals(Palette.GITHUB, Options.palette.resolve("GITHUB"))
        assertEquals(Palette.GITHUB_LIGHT, Options.palette.resolve(null))
        assertEquals(Palette.PINK, Options.palette.resolve("PINK"))
        assertEquals(10, Options.limit.resolve(null))
        assertEquals(10, Options.limit.resolve("999"))
        assertEquals(true, Options.swipe.resolve("bad"))
        assertEquals(false, Options.swipe.resolve("false"))
        assertEquals(20, Options.limit.resolve("20"))
        assertEquals(Palette.MINT, Options.palette.resolve("MINT"))
    }

    @Test fun darkModeDefaultsToGitHubAndRestoresCustomColors() {
        assertEquals(Palette.GITHUB, switchedPalette(Palette.GITHUB_LIGHT, null))
        assertEquals(Palette.GITHUB, switchedPalette(Palette.GITHUB_LIGHT, "retired"))
        assertEquals(Palette.GITHUB, switchedPalette(Palette.GITHUB_LIGHT, "GITHUB_LIGHT"))
        for (dark in Palette.values().filterNot { it == Palette.GITHUB_LIGHT }) {
            val light = switchedPalette(dark, null)
            assertEquals(Palette.GITHUB_LIGHT, light)
            assertEquals(dark, switchedPalette(light, dark.name))
        }
    }

    @Test fun searchLeavesBestMatchImplicitAndEscapesUserInput() {
        assertEquals("/search/repositories?q=C%2B%2B+%26+topic%3Awatch+is%3Apublic&per_page=10",
            queries.search("C++ & topic:watch"))
    }

    @Test fun discoveryAndSearchHaveIndependentSortOrders() {
        val custom = queries.copy(topic = "wear-os", discoverSort = "updated", searchSort = "forks", limit = 20)
        assertEquals("/search/repositories?q=topic%3Awear-os+is%3Apublic&sort=updated&per_page=20", custom.discover())
        assertEquals("/search/repositories?q=wear+is%3Apublic&sort=forks&per_page=20", custom.search("wear"))
    }

    @Test fun issuesAndPullRequestsApplyStateOrderAndLimit() {
        assertEquals("/search/issues?q=repo%3Aa%2Fb+is%3Aissue+is%3Aopen&sort=updated&per_page=10",
            queries.issues("a/b", false))
        assertEquals("/search/issues?q=repo%3Aa%2Fb+is%3Apr+is%3Aclosed&sort=comments&per_page=5",
            queries.copy(issueState = "closed", issueSort = "comments", limit = 5).issues("a/b", true))
        assertEquals("/search/issues?q=repo%3Aa%2Fb+is%3Apr&sort=updated&per_page=10",
            queries.copy(issueState = "all").issues("a/b", true))
    }
}
