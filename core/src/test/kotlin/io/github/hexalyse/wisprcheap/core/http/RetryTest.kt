package io.github.hexalyse.wisprcheap.core.http

import io.github.hexalyse.wisprcheap.core.pipeline.Harness
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import okhttp3.Request
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class RetryTest {
    private val h = Harness()

    @AfterTest
    fun close() = h.close()

    private fun fetch(): String = runBlocking {
        Http.withRetries("Test", retryTimeouts = false, log = {}) {
            Http.fetch(h.http, Request.Builder().url(h.url).build(), 2_000, "Test")
        }
    }

    private fun respond(code: Int, body: String, retryAfter: String? = null) = h.server.enqueue(
        MockResponse.Builder().code(code).body(body).apply { retryAfter?.let { addHeader("Retry-After", it) } }.build(),
    )

    @Test
    fun givesUpAfterThreeAttempts() {
        repeat(4) { respond(500, "broken") }
        assertEquals(500, assertFailsWith<HttpStatusException> { fetch() }.code)
        assertEquals(3, h.server.requestCount)
    }

    @Test
    fun errorsThatWaitingDoesNotFixFailAtOnce() {
        respond(401, "bad key")
        respond(429, """{"error":{"code":"insufficient_quota"}}""")
        respond(429, "slow down", retryAfter = "60")
        respond(429, "slow down", retryAfter = "99999999")
        repeat(4) { i ->
            assertFailsWith<HttpStatusException> { fetch() }
            assertEquals(i + 1, h.server.requestCount)
        }
    }

    @Test
    fun waitsAsLongAsTheServerAsks() {
        fun delay(seconds: Long?) = Http.retryDelayMs(HttpStatusException(429, "", temporary = true, retryAfterMs = seconds?.times(1000)), 1, false)
        assertEquals(400, delay(null))
        assertEquals(400, delay(0))
        assertEquals(3000, delay(3))
        assertNull(delay(6))
    }

    @Test
    fun timeoutsAreRetriedOnceWhenAsked() {
        val timeout = NetworkException("timeout", timeout = true)
        assertEquals(400, Http.retryDelayMs(timeout, 1, retryTimeouts = true))
        assertNull(Http.retryDelayMs(timeout, 2, retryTimeouts = true))
        assertNull(Http.retryDelayMs(timeout, 1, retryTimeouts = false))
        assertEquals(1200, Http.retryDelayMs(NetworkException("reset"), 2, retryTimeouts = false))
    }
}
