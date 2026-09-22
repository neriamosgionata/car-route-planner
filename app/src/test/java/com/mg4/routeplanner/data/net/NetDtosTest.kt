package com.mg4.routeplanner.data.net

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetDtosTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `OSRM response decodes routes legs steps and maneuvers`() {
        val body = """
            {"code":"Ok","extra":"ignored","routes":[{
              "distance":12345.6,"duration":789.0,"geometry":"abc",
              "legs":[{"distance":12345.6,"duration":789.0,"steps":[{
                "distance":10.0,"duration":1.0,"geometry":"g",
                "maneuver":{"type":"turn","modifier":"left","location":[8.0,47.0]},
                "name":"Main St"}]}]
            }]}
        """.trimIndent()
        val resp = json.decodeFromString(OsrmResponse.serializer(), body)
        assertEquals("Ok", resp.code)
        assertNull(resp.message)
        val route = resp.routes.single()
        assertEquals(12345.6, route.distance, 1e-9)
        assertEquals(789.0, route.duration, 1e-9)
        val step = route.legs.single().steps.single()
        assertEquals("Main St", step.name)
        assertEquals("turn", step.maneuver?.type)
        assertEquals(listOf(8.0, 47.0), step.maneuver?.location)
    }

    @Test
    fun `OSRM error response decodes the message and empty routes`() {
        val resp = json.decodeFromString(
            OsrmResponse.serializer(),
            """{"code":"NoRoute","message":"no route found"}""",
        )
        assertEquals("NoRoute", resp.code)
        assertEquals("no route found", resp.message)
        assertTrue(resp.routes.isEmpty())
    }

    @Test
    fun `elevation response decodes values and the error flag`() {
        val ok = json.decodeFromString(ElevationResponse.serializer(), """{"elevation":[100.0,101.5]}""")
        assertEquals(listOf(100.0, 101.5), ok.elevation)
        assertTrue(!ok.error)

        val bad = json.decodeFromString(
            ElevationResponse.serializer(),
            """{"error":true,"reason":"out of range"}""",
        )
        assertTrue(bad.error)
        assertEquals("out of range", bad.reason)
        assertTrue(bad.elevation.isEmpty())
    }

    @Test
    fun `weather response decodes current values`() {
        val resp = json.decodeFromString(
            WeatherResponse.serializer(),
            """{"current":{"temperature_2m":12.5,"wind_speed_10m":30.0}}""",
        )
        assertEquals(12.5, resp.current?.temperature_2m!!, 1e-9)
        assertEquals(30.0, resp.current?.wind_speed_10m!!, 1e-9)
    }

    @Test
    fun `weather response decodes the wind direction`() {
        val resp = json.decodeFromString(
            WeatherResponse.serializer(),
            """{"current":{"temperature_2m":12.5,"wind_speed_10m":30.0,"wind_direction_10m":225.0}}""",
        )
        assertEquals(225.0, resp.current?.wind_direction_10m!!, 1e-9)
    }

    @Test
    fun `weather response tolerates a missing wind direction`() {
        val resp = json.decodeFromString(
            WeatherResponse.serializer(),
            """{"current":{"temperature_2m":12.5,"wind_speed_10m":30.0}}""",
        )
        assertEquals(30.0, resp.current?.wind_speed_10m!!, 1e-9)
        assertNull(resp.current?.wind_direction_10m)
    }

    @Test
    fun `weather response tolerates a missing current block`() {
        val resp = json.decodeFromString(WeatherResponse.serializer(), """{"latitude":47.0}""")
        assertNull(resp.current)
    }

    @Test
    fun `OCM POI decodes nested address connection and status`() {
        val body = """
            {"ID":123,
             "AddressInfo":{"Title":"Motorway Charger","Latitude":47.1,"Longitude":8.2},
             "Connections":[{
               "ConnectionType":{"Title":"CCS (Type 2)"},
               "PowerKW":150.0,
               "StatusType":{"IsOperational":true}
             }]}
        """.trimIndent()
        val poi = json.decodeFromString(OcmPoi.serializer(), body)
        assertEquals(123L, poi.ID)
        assertEquals("Motorway Charger", poi.AddressInfo?.Title)
        val conn = poi.Connections.single()
        assertEquals("CCS (Type 2)", conn.ConnectionType?.Title)
        assertEquals(150.0, conn.PowerKW!!, 1e-9)
        assertEquals(true, conn.StatusType?.IsOperational)
    }

    @Test
    fun `OCM POI tolerates missing optional blocks`() {
        val poi = json.decodeFromString(OcmPoi.serializer(), """{"ID":7}""")
        assertNull(poi.AddressInfo)
        assertTrue(poi.Connections.isEmpty())
    }

    @Test
    fun `OCM list payload decodes`() {
        val list = json.decodeFromString(
            ListSerializer(OcmPoi.serializer()),
            """[{"ID":1},{"ID":2}]""",
        )
        assertEquals(listOf(1L, 2L), list.map { it.ID })
    }

    @Test
    fun `Nominatim result decodes and defaults missing fields`() {
        val r = json.decodeFromString(
            NominatimResult.serializer(),
            """{"name":"Zurich","display_name":"Zurich, Switzerland","lat":"47.37","lon":"8.54"}""",
        )
        assertEquals("Zurich", r.name)
        assertEquals("47.37", r.lat)

        val empty = json.decodeFromString(NominatimResult.serializer(), """{}""")
        assertEquals("", empty.name)
        assertEquals("", empty.lat)
    }
}
