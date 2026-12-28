package dev.wristgit

import org.junit.Assert.*
import org.junit.Test

class BuiltInRelayTest {
    companion object {
        init { TestTexts.install() }
    }

    private val syntheticToken = "cd".repeat(32)

    @Test fun builtInRelayConfigRequiresInjectedToken() {
        val config = BuiltInRelay.config(syntheticToken.uppercase())
        assertNotNull(config)
        config!!
        assertEquals("154.222.27.191", config.host)
        assertEquals(14312, config.port)
        assertEquals("154.222.27.191:14312", config.address)
        assertEquals("1a84d774f76ba1ce728c60314eb8dea6008a1a7cb15cff7d939b515418165b20", config.fingerprint)
        assertEquals(syntheticToken, config.token)
        assertFalse(config.toString().contains(syntheticToken))
        for (invalid in listOf("", " ", "x".repeat(64), "a".repeat(63), "g".repeat(64))) {
            assertNull(BuiltInRelay.config(invalid))
        }
    }

    @Test fun relaySourceKeepsExplicitChoiceAndMigratesExistingCustomLine() {
        assertEquals(RelaySource.BUILT_IN, RelaySource.fromStored(null, false))
        assertEquals(RelaySource.CUSTOM, RelaySource.fromStored(null, true))
        assertEquals(RelaySource.BUILT_IN, RelaySource.fromStored("builtin", true))
        assertEquals(RelaySource.CUSTOM, RelaySource.fromStored("custom", false))
        assertEquals(RelaySource.BUILT_IN, RelaySource.fromStored("unexpected", false))
        assertEquals(RelaySource.CUSTOM, RelaySource.fromStored("unexpected", true))
    }
}
