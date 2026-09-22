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
}
