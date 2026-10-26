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
        // concurrent requests make the QueueDispatcher's arrival order
        // meaningless; answer by chunk (first latitude) instead
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val lat = request.requestUrl!!.queryParameter("latitude")!!.split(",").first().toDouble()
                return if (lat < 47.05) {
                    MockResponse().setBody(elevationsBody(100, value = 1.0))
                } else {
                    MockResponse().setBody(elevationsBody(1, value = 2.0))
                }
            }
        }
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

    @Test
    fun `a 429 on one chunk retries while siblings succeed`() = runTest {
        val attempts = java.util.concurrent.atomic.AtomicInteger(0)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val lat = request.requestUrl!!.queryParameter("latitude")!!.split(",").first().toDouble()
                val index = kotlin.math.round((lat - 47.0) / 0.001).toInt() / 100
                return if (index == 1 && attempts.incrementAndGet() == 1) {
                    MockResponse().setResponseCode(429)
                } else {
                    MockResponse().setBody(elevationsBody(100, value = index.toDouble()))
                }
            }
        }

        val result = client.elevations(points(300))

        assertEquals(300, result.size)
        assertEquals(0.0, result[0], 1e-9)
        assertEquals(1.0, result[100], 1e-9)
        assertEquals(2.0, result[200], 1e-9)
        assertEquals(4, server.requestCount)
    }

    @Test
    fun `fetches chunks concurrently with a bound of four`() = runTest {
        val inFlight = java.util.concurrent.atomic.AtomicInteger(0)
        val maxInFlight = java.util.concurrent.atomic.AtomicInteger(0)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val now = inFlight.incrementAndGet()
                maxInFlight.updateAndGet { maxOf(it, now) }
                try {
                    Thread.sleep(120)
                    return MockResponse().setBody(elevationsBody(100))
                } finally {
                    inFlight.decrementAndGet()
                }
            }
        }

        val result = client.elevations(points(600))

        assertEquals(600, result.size)
        assertEquals(6, server.requestCount)
        assertTrue("max in flight ${maxInFlight.get()}", maxInFlight.get() > 1)
        assertTrue("max in flight ${maxInFlight.get()}", maxInFlight.get() <= 4)
    }

    @Test
    fun `reassembles out-of-order chunk responses by index`() = runTest {
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val lat = request.requestUrl!!.queryParameter("latitude")!!.split(",").first().toDouble()
                val index = kotlin.math.round((lat - 47.0) / 0.001).toInt() / 100
                if (index == 0) Thread.sleep(250) // let later chunks answer first
                return MockResponse().setBody(elevationsBody(100, value = index.toDouble()))
            }
        }

        val result = client.elevations(points(300))

        assertEquals(300, result.size)
        assertEquals(0.0, result[0], 1e-9)
        assertEquals(1.0, result[100], 1e-9)
        assertEquals(2.0, result[200], 1e-9)
    }
}
