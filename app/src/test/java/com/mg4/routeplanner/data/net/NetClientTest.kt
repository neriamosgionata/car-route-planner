package com.mg4.routeplanner.data.net

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class NetClientTest {

    private lateinit var server: MockWebServer
    private val net = NetClient()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun url() = server.url("/test").toString()

    private suspend fun call() = net.getJson(url(), ElevationResponse.serializer())

    @Test
    fun `decodes a 200 response`() = runTest {
        server.enqueue(MockResponse().setBody("""{"elevation":[1.0,2.0]}"""))
        val result = call()
        assertEquals(listOf(1.0, 2.0), result.elevation)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `throws immediately on 400 without retrying`() = runTest {
        server.enqueue(MockResponse().setResponseCode(400))
        val error = runCatching { call() }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertTrue(error!!.message!!.contains("HTTP 400"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `retries exactly once on 429 then fails`() = runTest {
        server.enqueue(MockResponse().setResponseCode(429))
        server.enqueue(MockResponse().setResponseCode(429))
        val error = runCatching { call() }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `recovers when the retry succeeds`() = runTest {
        server.enqueue(MockResponse().setResponseCode(429))
        server.enqueue(MockResponse().setBody("""{"elevation":[3.0]}"""))
        assertEquals(listOf(3.0), call().elevation)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `retries exactly once on a 5xx then fails`() = runTest {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setResponseCode(503))
        val error = runCatching { call() }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `malformed JSON propagates the serialization failure`() = runTest {
        server.enqueue(MockResponse().setBody("not json at all"))
        val error = runCatching { call() }.exceptionOrNull()
        assertNotNull(error)
        assertTrue(error is SerializationException)
        assertEquals(1, server.requestCount)
    }
}
