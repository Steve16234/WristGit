package dev.wristgit

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class LanguagesTest {
    @Test fun sortsByBytesAndComputesPercents() {
        val shares = languageShares(JSONObject("""{"Java":2000,"Kotlin":7000,"HTML":1000}"""))
        assertEquals(listOf("Kotlin", "Java", "HTML"), shares.map { it.name })
        assertEquals(70f, shares[0].percent, 0.01f)
        assertEquals(20f, shares[1].percent, 0.01f)
        assertEquals(10f, shares[2].percent, 0.01f)
        assertEquals(languageColor("Kotlin"), shares[0].color)
    }

    @Test fun mergesLanguagesBeyondLimitIntoOther() {
        val shares = languageShares(JSONObject("""{"A":500,"B":300,"C":100,"D":100}"""), max = 2)
        assertEquals(listOf("A", "B", OTHER_LANGUAGE), shares.map { it.name })
        assertEquals(50f, shares[0].percent, 0.01f)
        assertEquals(20f, shares[2].percent, 0.01f)
        assertEquals(languageColor(OTHER_LANGUAGE), shares[2].color)
        assertEquals(100f, shares.sumOf { it.percent.toDouble() }.toFloat(), 0.05f)
    }

    @Test fun ignoresEmptyAndNonPositiveValues() {
        assertTrue(languageShares(JSONObject()).isEmpty())
        assertTrue(languageShares(JSONObject("""{"Python":0,"Rust":-4}""")).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { languageShares(JSONObject(), 0) }
    }

    @Test fun knownColorsAndGrayFallback() {
        assertEquals(0xFFA97BFF.toInt(), languageColor("Kotlin"))
        assertEquals(0xFF3572A5.toInt(), languageColor("Python"))
        assertEquals(0xFF8B949E.toInt(), languageColor("NotARealLanguage"))
        assertEquals(0xFF8B949E.toInt(), languageColor(OTHER_LANGUAGE))
    }
}
