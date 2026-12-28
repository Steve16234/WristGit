package dev.wristgit

import org.junit.Assert.assertEquals
import org.junit.Test

class RouteTest {
    companion object {
        init { TestTexts.install() }
    }

    @Test fun enabledPrefersDirectAndOnlyRetriesReads() {
        val health = RouteHealth(clock = { 1_000L })
        assertEquals(listOf(Route.DIRECT, Route.RELAY), health.plan("api.github.com", retryable = true))
        assertEquals(listOf(Route.DIRECT), health.plan("api.github.com", retryable = false))
        assertEquals(listOf(Route.DIRECT), GitHub.routePlan("api.github.com", retryable = true))
    }

    @Test fun directFailureMovesHostToRelayUntilCooldown() {
        var now = 1_000L
        val health = RouteHealth(clock = { now }, cooldown = 60_000L)
        health.record("api.github.com", Route.DIRECT, success = false)
        assertEquals(listOf(Route.RELAY, Route.DIRECT), health.plan("api.github.com", retryable = true))
        assertEquals(listOf(Route.RELAY), health.plan("api.github.com", retryable = false))
        assertEquals(listOf(Route.DIRECT, Route.RELAY),
            health.plan("avatars.githubusercontent.com", retryable = true))
        now += 59_999
        assertEquals(listOf(Route.RELAY, Route.DIRECT), health.plan("api.github.com", retryable = true))
        now += 1
        assertEquals(listOf(Route.DIRECT, Route.RELAY), health.plan("api.github.com", retryable = true))
    }

    @Test fun reapplyingSameRelayKeepsRouteHealthButNewConfigResetsIt() {
        val token = "cd".repeat(32)
        val first = RelayConfig.parse("relay-a.example:443", "ab".repeat(32), token)
        val second = RelayConfig.parse("relay-b.example:443", "ef".repeat(32), token)
        try {
            GitHub.configureRelay(true, first)
            GitHub.recordRoute("api.github.com", Route.DIRECT, success = false)
            assertEquals(listOf(Route.RELAY, Route.DIRECT), GitHub.routePlan("api.github.com", retryable = true))
            // Returning from login or opening settings must not forget the failed direct route.
            GitHub.configureRelay(true, first)
            assertEquals(listOf(Route.RELAY, Route.DIRECT), GitHub.routePlan("api.github.com", retryable = true))
            GitHub.configureRelay(true, second)
            assertEquals(listOf(Route.DIRECT, Route.RELAY), GitHub.routePlan("api.github.com", retryable = true))
        } finally {
            GitHub.configureRelay(false, null)
        }
    }

    @Test fun failuresAndSuccessesOnlyTrackDirectRoute() {
        var now = 1_000L
        val health = RouteHealth(clock = { now }, cooldown = 60_000L)
        health.record("api.github.com", Route.DIRECT, success = false)
        health.record("api.github.com", Route.RELAY, success = true)
        assertEquals(listOf(Route.RELAY, Route.DIRECT), health.plan("api.github.com", retryable = true))
        health.record("api.github.com", Route.DIRECT, success = true)
        assertEquals(listOf(Route.DIRECT, Route.RELAY), health.plan("api.github.com", retryable = true))
        health.record("api.github.com", Route.RELAY, success = false)
        assertEquals(listOf(Route.DIRECT, Route.RELAY), health.plan("api.github.com", retryable = true))
        health.record("api.github.com", Route.DIRECT, success = false)
        health.reset()
        assertEquals(listOf(Route.DIRECT, Route.RELAY), health.plan("api.github.com", retryable = true))
    }
}
