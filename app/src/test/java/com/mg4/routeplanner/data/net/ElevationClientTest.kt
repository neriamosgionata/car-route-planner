package com.mg4.routeplanner.data.net

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ElevationClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: ElevationClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = ElevationClient(NetClient(), baseUrl = server.url("/").toString())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun elevationsBody(count: Int, value: Double = 1.0): String =
        """{"elevation":[${List(count) { value.toString() }.joinToString(",")}]}"""

    private fun points(n: Int): List<Pair<Double, Double>> =
        (0 until n).map { 47.0 + it * 0.001 to 8.0 }

    @Test
    fun `up to one hundred points fit in a single request`() = runTest {
        server.enqueue(MockResponse().setBody(elevationsBody(100)))
        val result = client.elevations(points(100))
        assertEquals(100, result.size)
        assertEquals(1, server.requestCount)
        val path = server.takeRequest().path!!
        assertTrue(path, path.startsWith("/v1/elevation?"))
        assertTrue(path, path.contains("latitude="))
        assertTrue(path, path.contains("longitude="))
    }

    @Test
    fun `chunks requests at one hundred points and preserves order`() = runTest {
        server.enqueue(MockResponse().setBody(elevationsBody(100, value = 1.0)))
        server.enqueue(MockResponse().setBody(elevationsBody(1, value = 2.0)))
        val result = client.elevations(points(101))
        assertEquals(101, result.size)
        assertEquals(1.0, result.first(), 1e-9)
        assertEquals(2.0, result.last(), 1e-9)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `retry layering gives four HTTP attempts per chunk`() = runTest {
        repeat(4) { server.enqueue(MockResponse().setResponseCode(429)) }
        val error = runCatching { client.elevations(points(1)) }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        // two ElevationClient passes x two NetClient transport attempts
        assertEquals(4, server.requestCount)
    }

    @Test
    fun `error payload throws without retrying`() = runTest {
        server.enqueue(MockResponse().setBody("""{"error":true,"reason":"out of range"}"""))
        val error = runCatching { client.elevations(points(1)) }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertEquals(1, server.requestCount)
    }
}
