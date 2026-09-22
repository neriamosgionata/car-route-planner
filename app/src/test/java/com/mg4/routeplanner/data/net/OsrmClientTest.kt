package com.mg4.routeplanner.data.net

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OsrmClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: OsrmClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = OsrmClient(NetClient(), baseUrl = server.url("/").toString())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `requests the documented route shape and decodes the first route`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"code":"Ok","routes":[{"distance":1000.0,"duration":60.0,"geometry":"abc"}]}""",
            ),
        )
        val route = client.route(47.0, 8.0, 48.0, 9.0)
        assertEquals(1000.0, route.distance, 1e-9)
        assertEquals("abc", route.geometry)
        val recorded = server.takeRequest()
        val path = recorded.path!!
        assertTrue(path, path.startsWith("/route/v1/car/8.0,47.0;9.0,48.0"))
        assertTrue(path, path.contains("overview=full"))
        assertTrue(path, path.contains("geometries=polyline6"))
        assertTrue(path, path.contains("steps=true"))
    }

    @Test
    fun `non-Ok code throws`() = runTest {
        server.enqueue(MockResponse().setBody("""{"code":"NoRoute","message":"no route"}"""))
        val error = runCatching { client.route(47.0, 8.0, 48.0, 9.0) }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertTrue(error!!.message!!.contains("NoRoute"))
    }

    @Test
    fun `empty route list throws even with Ok`() = runTest {
        server.enqueue(MockResponse().setBody("""{"code":"Ok","routes":[]}"""))
        val error = runCatching { client.route(47.0, 8.0, 48.0, 9.0) }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
    }

    @Test
    fun `route calls traverse the limiter`() = runTest {
        val limiter = RecordingLimiter()
        val paced = OsrmClient(NetClient(), baseUrl = server.url("/").toString(), limiter = limiter)
        server.enqueue(MockResponse().setBody("""{"code":"Ok","routes":[{"distance":1.0,"duration":1.0}]}"""))

        paced.route(47.0, 8.0, 48.0, 9.0)

        assertEquals(1, limiter.acquisitions)
    }

    @Test
    fun `clients sharing one limiter obey the combined rate`() = runTest {
        var now = 0L
        val pauses = mutableListOf<Long>()
        val shared = RateLimiter(minIntervalMs = 1000L, nowMs = { now }, pause = { ms -> pauses += ms; now += ms })
        val first = OsrmClient(NetClient(), baseUrl = server.url("/").toString(), limiter = shared)
        val second = OsrmClient(NetClient(), baseUrl = server.url("/").toString(), limiter = shared)
        val body = """{"code":"Ok","routes":[{"distance":1.0,"duration":1.0}]}"""
        server.enqueue(MockResponse().setBody(body))
        server.enqueue(MockResponse().setBody(body))

        first.route(47.0, 8.0, 48.0, 9.0)
        second.route(47.0, 8.0, 48.0, 9.0)

        assertEquals("second client must wait one interval", listOf(1000L), pauses)
    }

    @Test
    fun `table requests the documented shape and decodes null cells`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"code":"Ok","durations":[[120.0,null,60.0]],"distances":[[3000.0,null,1500.0]]}""",
            ),
        )

        val matrix = client.table(
            sources = listOf(47.0 to 8.0),
            destinations = listOf(48.0 to 9.0, 49.0 to 10.0, 50.0 to 11.0),
        )

        assertEquals(listOf(listOf(120.0, null, 60.0)), matrix.durationsSec)
        assertEquals(listOf(listOf(3000.0, null, 1500.0)), matrix.distancesM)
        val recorded = server.takeRequest()
        val url = recorded.requestUrl!!
        assertEquals(
            "/table/v1/car/8.000000,47.000000;9.000000,48.000000;10.000000,49.000000;11.000000,50.000000",
            url.encodedPath,
        )
        assertEquals("distance,duration", url.queryParameter("annotations"))
        assertEquals("0", url.queryParameter("sources"))
        assertEquals("1;2;3", url.queryParameter("destinations"))
    }

    @Test
    fun `table rejects more than the coordinate cap before any request`() = runTest {
        val sources = List(51) { i -> 40.0 + i * 0.01 to 8.0 }
        val destinations = List(50) { i -> 50.0 + i * 0.01 to 9.0 }

        val error = runCatching { client.table(sources, destinations) }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `table accepts exactly the coordinate cap`() = runTest {
        val row = List(50) { "1.0" }.joinToString(",", "[", "]")
        val matrix = List(50) { row }.joinToString(",", "[", "]")
        server.enqueue(MockResponse().setBody("""{"code":"Ok","durations":$matrix,"distances":$matrix}"""))

        val result = client.table(
            sources = List(50) { i -> 40.0 + i * 0.01 to 8.0 },
            destinations = List(50) { i -> 50.0 + i * 0.01 to 9.0 },
        )

        assertEquals(50, result.durationsSec.size)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `table calls traverse the limiter`() = runTest {
        val limiter = RecordingLimiter()
        val paced = OsrmClient(NetClient(), baseUrl = server.url("/").toString(), limiter = limiter)
        server.enqueue(MockResponse().setBody("""{"code":"Ok","durations":[[0.0]],"distances":[[0.0]]}"""))

        paced.table(sources = listOf(47.0 to 8.0), destinations = listOf(48.0 to 9.0))

        assertEquals(1, limiter.acquisitions)
    }

    @Test
    fun `table non-Ok code throws`() = runTest {
        server.enqueue(MockResponse().setBody("""{"code":"TooBig","message":"too many coordinates"}"""))
        val error = runCatching {
            client.table(sources = listOf(47.0 to 8.0), destinations = listOf(48.0 to 9.0))
        }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertTrue(error!!.message!!.contains("TooBig"))
    }
}

/** counts acquisitions so tests can assert that route/table traverse the limiter */
private class RecordingLimiter : RateLimiter() {
    var acquisitions = 0
        private set

    override suspend fun acquire() {
        acquisitions++
    }
}
