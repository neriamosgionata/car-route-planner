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
) : com.mg4.routeplanner.route.ChargerFinder {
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

    companion object {
        /**
         * True when the connector title names a fast connector (CCS / CHAdeMO).
         * Shared by the live lookup and the cached-planner qualification so the
         * two paths cannot drift on what counts as fast.
         */
        fun isFastConnector(connector: String): Boolean {
            val t = connector.lowercase()
            return t.contains("ccs") || t.contains("chademo")
        }
    }

    /**
     * Fetch result: the filtered [chargers] plus the RAW API result count.
     * The raw count is the truncation signal (== limit means the 500-nearest
     * cap bound the reach) — the filtered count hides it because POIs without
     * a power rating get dropped.
     */
    data class NearbyResult(
        val chargers: List<Charger>,
        val rawCount: Int,
    )

    override suspend fun nearby(
        lat: Double,
        lon: Double,
        radiusKm: Double,
        minPowerKw: Double,
        limit: Int,
        fastOnly: Boolean,
    ): NearbyResult {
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
                    if (fastOnly && !isFastConnector(title)) return@mapNotNull null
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
        return NearbyResult(
            chargers = result.sortedWith(compareByDescending<Charger> { it.isOperational }.thenByDescending { it.powerKw }),
            rawCount = pois.size,
        )
    }
}
