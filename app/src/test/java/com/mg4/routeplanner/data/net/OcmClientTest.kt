package com.mg4.routeplanner.data.net

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OcmClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: OcmClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = OcmClient(NetClient(), apiKey = "test-key", baseUrl = server.url("/").toString())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    /** one OCM POI with a single connection */
    private fun poi(
        id: Long,
        lat: Double = 47.0,
        lon: Double = 8.0,
        power: Double? = 150.0,
        connector: String? = "CCS (Type 2)",
        operational: Boolean? = true,
    ): String {
        val addr = """{"Title":"P$id","Latitude":$lat,"Longitude":$lon}"""
        val conn = """{"ConnectionType":${if (connector == null) "null" else """{"Title":"$connector"}"""},""" +
            """"PowerKW":${power ?: "null"},"StatusType":${if (operational == null) "null" else """{"IsOperational":$operational}"""}}"""
        return """{"ID":$id,"AddressInfo":$addr,"Connections":[$conn]}"""
    }

    private fun enqueue(vararg pois: String) {
        server.enqueue(MockResponse().setBody("[${pois.joinToString(",")}]"))
    }

    @Test
    fun `requests the documented OCM shape`() = runTest {
        enqueue(poi(1))
        client.nearby(47.0, 8.0, radiusKm = 30.0, limit = 500)
        val path = server.takeRequest().path!!
        assertTrue(path, path.startsWith("/api/v3/poi?"))
        assertTrue(path, path.contains("key=test-key"))
        assertTrue(path, path.contains("distance=30.0"))
        assertTrue(path, path.contains("distanceunit=KM"))
        assertTrue(path, path.contains("maxresults=500"))
    }

    @Test
    fun `keeps a valid CCS charger at the requested power`() = runTest {
        enqueue(poi(1))
        val result = client.nearby(47.0, 8.0, radiusKm = 30.0)
        val charger = result.chargers.single()
        assertEquals(1L, charger.id)
        assertEquals(150.0, charger.powerKw, 1e-9)
        assertEquals("CCS (Type 2)", charger.connector)
        assertEquals(true, charger.isOperational)
        assertEquals(1, result.rawCount)
    }

    @Test
    fun `drops POIs without an address`() = runTest {
        server.enqueue(MockResponse().setBody("""[{"ID":9,"Connections":[]}]"""))
        val result = client.nearby(47.0, 8.0, radiusKm = 30.0)
        assertTrue(result.chargers.isEmpty())
        assertEquals(1, result.rawCount)
    }

    @Test
    fun `drops connections without power or connector type`() = runTest {
        enqueue(
            poi(1, power = null),
            poi(2, connector = null),
        )
        val result = client.nearby(47.0, 8.0, radiusKm = 30.0)
        assertTrue(result.chargers.isEmpty())
        assertEquals(2, result.rawCount)
    }

    @Test
    fun `fast-only drops non-CCS connectors but keeps them when disabled`() = runTest {
        enqueue(poi(1, connector = "Type 2", power = 22.0))
        enqueue(poi(1, connector = "Type 2", power = 22.0))
        assertTrue(client.nearby(47.0, 8.0, radiusKm = 30.0, minPowerKw = 0.0).chargers.isEmpty())
        val withAc = client.nearby(47.0, 8.0, radiusKm = 30.0, minPowerKw = 0.0, fastOnly = false)
        assertEquals("Type 2", withAc.chargers.single().connector)
    }

    @Test
    fun `drops connections below the minimum power`() = runTest {
        enqueue(poi(1, power = 40.0))
        assertTrue(client.nearby(47.0, 8.0, radiusKm = 30.0, minPowerKw = 50.0).chargers.isEmpty())
    }

    @Test
    fun `drops POIs beyond the radius`() = runTest {
        enqueue(poi(1, lat = 48.5, lon = 8.0)) // ~166 km north
        assertTrue(client.nearby(47.0, 8.0, radiusKm = 30.0).chargers.isEmpty())
    }

    @Test
    fun `a null status still yields a non-operational charger`() = runTest {
        enqueue(poi(1, operational = null))
        val charger = client.nearby(47.0, 8.0, radiusKm = 30.0).chargers.single()
        assertEquals(false, charger.isOperational)
    }

    @Test
    fun `best connector prefers operational then power`() = runTest {
        val body = """
            [{"ID":5,"AddressInfo":{"Title":"Multi","Latitude":47.0,"Longitude":8.0},
              "Connections":[
                {"ConnectionType":{"Title":"CCS (Type 2)"},"PowerKW":50.0,"StatusType":{"IsOperational":false}},
                {"ConnectionType":{"Title":"CCS (Type 2)"},"PowerKW":150.0,"StatusType":{"IsOperational":true}}
              ]}]
        """.trimIndent()
        server.enqueue(MockResponse().setBody(body))
        assertEquals(150.0, client.nearby(47.0, 8.0, radiusKm = 30.0).chargers.single().powerKw, 1e-9)
    }

    @Test
    fun `an equal-rank connector tie is not asserted deterministically`() = runTest {
        val body = """
            [{"ID":6,"AddressInfo":{"Title":"Tie","Latitude":47.0,"Longitude":8.0},
              "Connections":[
                {"ConnectionType":{"Title":"CCS (Type 1)"},"PowerKW":100.0,"StatusType":{"IsOperational":true}},
                {"ConnectionType":{"Title":"CCS (Type 2)"},"PowerKW":100.0,"StatusType":{"IsOperational":true}}
              ]}]
        """.trimIndent()
        server.enqueue(MockResponse().setBody(body))
        val connector = client.nearby(47.0, 8.0, radiusKm = 30.0).chargers.single().connector
        assertTrue(connector, connector in setOf("CCS (Type 1)", "CCS (Type 2)"))
    }

    @Test
    fun `rawCount counts pre-filter results`() = runTest {
        enqueue(
            poi(1),
            poi(2, power = null),
            poi(3, lat = 48.5, lon = 8.0),
        )
        val result = client.nearby(47.0, 8.0, radiusKm = 30.0)
        assertEquals(1, result.chargers.size)
        assertEquals(3, result.rawCount)
    }

    @Test
    fun `filters are applied before sorting`() = runTest {
        enqueue(
            poi(1, power = 150.0),
            poi(2, power = 350.0),
        )
        val result = client.nearby(47.0, 8.0, radiusKm = 30.0)
        assertEquals(listOf(350.0, 150.0), result.chargers.map { it.powerKw })
    }

    @Test
    fun `empty payload yields an empty result`() = runTest {
        server.enqueue(MockResponse().setBody("[]"))
        val result = client.nearby(47.0, 8.0, radiusKm = 30.0)
        assertTrue(result.chargers.isEmpty())
        assertEquals(0, result.rawCount)
    }

    @Test
    fun `blank API key throws before any request`() = runTest {
        val noKey = OcmClient(NetClient(), apiKey = "", baseUrl = server.url("/").toString())
        val error = runCatching { noKey.nearby(47.0, 8.0, radiusKm = 30.0) }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertEquals(0, server.requestCount)
    }
}
