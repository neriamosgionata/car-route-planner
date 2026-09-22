package com.mg4.routeplanner.data.net

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WeatherClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: WeatherClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = WeatherClient(NetClient(), baseUrl = server.url("/").toString())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `requests the forecast shape and parses current values`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"current":{"temperature_2m":7.5,"wind_speed_10m":12.0,"wind_direction_10m":200.0}}""",
            ),
        )
        val resp = client.current(47.0, 8.0)
        assertEquals(7.5, resp.current?.temperature_2m!!, 1e-9)
        assertEquals(12.0, resp.current?.wind_speed_10m!!, 1e-9)
        assertEquals(200.0, resp.current?.wind_direction_10m!!, 1e-9)
        val path = server.takeRequest().path!!
        assertTrue(path, path.startsWith("/v1/forecast?"))
        assertTrue(path, path.contains("latitude=47.0"))
        assertTrue(path, path.contains("longitude=8.0"))
        assertTrue(path, path.contains("current=temperature_2m,wind_speed_10m,wind_direction_10m"))
        assertTrue(path, path.contains("forecast_days=1"))
    }

    @Test
    fun `a response without a wind direction decodes it as null`() = runTest {
        server.enqueue(
            MockResponse().setBody("""{"current":{"temperature_2m":7.5,"wind_speed_10m":12.0}}"""),
        )
        val resp = client.current(47.0, 8.0)
        assertEquals(12.0, resp.current?.wind_speed_10m!!, 1e-9)
        assertNull(resp.current?.wind_direction_10m)
    }
}
