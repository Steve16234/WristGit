package dev.wristgit

import org.junit.Assert.*
import org.junit.Test

class AvatarsTest {
    companion object {
        init { TestTexts.install() }
    }

    @Test fun buildsSizeLimitedAvatarUrl() {
        assertEquals("https://avatars.githubusercontent.com/u/9919?v=4&s=128",
            avatarRequestUrl("https://avatars.githubusercontent.com/u/9919?v=4"))
        assertEquals("https://avatars.githubusercontent.com/u/9919?s=128",
            avatarRequestUrl("https://avatars.githubusercontent.com/u/9919"))
        assertEquals("https://avatars.githubusercontent.com/u/9919?v=4&s=128",
            avatarRequestUrl("https://avatars.githubusercontent.com/u/9919?v=4&s=32", 128))
        assertEquals("https://avatars.githubusercontent.com/Steve16234?s=128",
            avatarRequestUrl("https://avatars.githubusercontent.com/Steve16234", 128))
    }

    @Test fun rejectsNonAvatarHostsAndUnsafeUrls() {
        for (url in listOf(
            "",
            "http://avatars.githubusercontent.com/u/9919",
            "https://evil.example/u/9919",
            "https://avatars.githubusercontent.com.evil.example/u/9919",
            "https://user:pass@avatars.githubusercontent.com/u/9919",
            "https://avatars.githubusercontent.com:8443/u/9919",
            "https://avatars.githubusercontent.com/u/9919#frag",
            "not a url",
        )) assertNull(url, avatarRequestUrl(url))
        assertNull(avatarRequestUrl("https://avatars.githubusercontent.com/u/9919", 0))
        assertNull(avatarRequestUrl("https://avatars.githubusercontent.com/u/9919", 1024))
    }

    @Test fun derivesPublicAvatarFromLogin() {
        assertEquals("https://avatars.githubusercontent.com/Steve16234?s=128", avatarForLogin("Steve16234"))
        assertEquals("https://avatars.githubusercontent.com/some-user?s=128", avatarForLogin(" some-user ", 128))
        for (login in listOf("", "a/b", "a b", "a".repeat(40), "../etc")) assertNull(login, avatarForLogin(login))
    }
}
