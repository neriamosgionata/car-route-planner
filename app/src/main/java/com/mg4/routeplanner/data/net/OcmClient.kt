package com.mg4.routeplanner.data.net

import com.mg4.routeplanner.data.GeoTools
import kotlinx.serialization.builtins.ListSerializer

/**
 * Open Charge Map v3 API. Register a free API key at https://openchargemap.org
 */
class OcmClient(
    private val net: NetClient,
    private val apiKey: String,
    baseUrl: String = com.mg4.routeplanner.data.EnvStore.get(
        com.mg4.routeplanner.data.EnvStore.KEY_OCM_BASE_URL
    ),
) {
    private val base = baseUrl.trimEnd('/')

    data class Charger(
        val id: Long,
        val name: String,
        val latitude: Double,
        val longitude: Double,
        val powerKw: Double,
        val isOperational: Boolean,
        val connector: String,
    )

    suspend fun nearby(
        lat: Double,
        lon: Double,
        radiusKm: Double,
        minPowerKw: Double = 50.0,
        limit: Int = 50,
    ): List<Charger> {
        if (apiKey.isBlank()) {
            throw IllegalStateException("Open Charge Map API key missing. Register one at openchargemap.org and set it in the app's Config tab.")
        }
        val url = "$base/api/v3/poi" +
            "?key=$apiKey&output=json" +
            "&latitude=$lat&longitude=$lon" +
            "&distance=$radiusKm&distanceunit=KM&maxresults=$limit" +
            "&includecomments=false&levelofdetail=1"
        val pois = net.getJson(url, ListSerializer(OcmPoi.serializer()))

        val result = mutableListOf<Charger>()
        for (p in pois) {
            val addr = p.AddressInfo ?: continue
            if (GeoTools.distanceKm(lat, lon, addr.Latitude, addr.Longitude) > radiusKm) continue
            // pick the best connector of this POI (operational first, then most powerful)
            val best = p.Connections
                .mapNotNull { c ->
                    val title = c.ConnectionType?.Title?.lowercase() ?: return@mapNotNull null
                    val power = c.PowerKW ?: return@mapNotNull null
                    val isCcs = title.contains("ccs")
                    val isChademo = title.contains("chademo")
                    if (!isCcs && !isChademo) return@mapNotNull null
                    if (power < minPowerKw) return@mapNotNull null
                    Triple(
                        c.StatusType?.IsOperational ?: false,
                        power,
                        Charger(
                            id = p.ID,
                            name = addr.Title,
                            latitude = addr.Latitude,
                            longitude = addr.Longitude,
                            powerKw = power,
                            isOperational = c.StatusType?.IsOperational ?: false,
                            connector = c.ConnectionType.Title,
                        )
                    )
                }
                .sortedWith(
                    compareByDescending<Triple<Boolean, Double, Charger>> { it.first }
                        .thenByDescending { it.second }
                )
                .firstOrNull()
            if (best != null) result.add(best.third)
        }
        return result
            .sortedWith(compareByDescending<Charger> { it.isOperational }.thenByDescending { it.powerKw })
    }
}
