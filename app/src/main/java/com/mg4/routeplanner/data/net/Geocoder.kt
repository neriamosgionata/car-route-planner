package com.mg4.routeplanner.data.net

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/**
 * Nominatim (OSM geocoder) — free, no key. One request per second policy:
 * search calls are debounced in the UI.
 */
class Geocoder(private val net: NetClient) {

    data class Place(
        val name: String,
        val displayName: String,
        val latitude: Double,
        val longitude: Double,
    )

    suspend fun search(query: String, limit: Int = 5): List<Place> {
        if (query.isBlank()) return emptyList()
        val url = "https://nominatim.openstreetmap.org/search" +
            "?q=${java.net.URLEncoder.encode(query, "UTF-8")}" +
            "&format=jsonv2&limit=$limit&addressdetails=0"
        val results = net.getJson(url, ListSerializer(NominatimResult.serializer()))
        return results.mapNotNull { r ->
            val lat = r.lat.toDoubleOrNull() ?: return@mapNotNull null
            val lon = r.lon.toDoubleOrNull() ?: return@mapNotNull null
            Place(
                name = r.name.ifEmpty { r.display_name },
                displayName = r.display_name,
                latitude = lat,
                longitude = lon,
            )
        }
    }
}

@Serializable
data class NominatimResult(
    val name: String = "",
    val display_name: String = "",
    val lat: String = "",
    val lon: String = "",
)
