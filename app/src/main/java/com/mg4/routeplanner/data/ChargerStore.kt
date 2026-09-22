package com.mg4.routeplanner.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import com.mg4.routeplanner.data.net.OcmClient

/**
 * Persistent, self-healing charger cache.
 *
 * - Chargers are upserted on every successful fetch (dataHash detects change).
 * - Coverage records remember which fetch points are fresh; grid fetches skip
 *   points already covered (COVERAGE_FRESHNESS_MS), so repeated browsing costs
 *   zero OCM calls.
 * - Tombstones: an exhaustive OCM result (count < maxresults = the API's full
 *   answer for that circle) deletes cached chargers inside the circle that are
 *   no longer returned — dead chargers heal themselves out.
 */
object ChargerStore {

    /** how long a coverage record stays fresh before we re-fetch that area */
    const val COVERAGE_FRESHNESS_MS = 7L * 24 * 3600 * 1000

    /**
     * Upper bound of rows any planner-facing local query may return: a dense
     * motorway corridor must never materialize its whole bounding box.
     */
    const val RETAINED_CANDIDATE_CAP = 240

    /** clamps a requested result count to a bounded, positive query limit */
    fun retainedQueryLimit(requested: Int): Int = requested.coerceIn(1, RETAINED_CANDIDATE_CAP)

    @Volatile
    private var db: ChargerDatabase? = null

    fun init(context: Context) {
        if (db == null) {
            synchronized(this) {
                if (db == null) {
                    db = Room.databaseBuilder(
                        context.applicationContext,
                        ChargerDatabase::class.java,
                        "chargers.db",
                    )
                        .fallbackToDestructiveMigration()
                        .build()
                }
            }
        }
    }

    val chargerDao: ChargerDao get() = db!!.chargerDao()
    val coverageDao: CoverageDao get() = db!!.coverageDao()

    /** merge fetched chargers into the cache, preserving firstSeen/refreshCount;
     *  returns the number of NEWLY inserted chargers */
    suspend fun merge(chargers: List<OcmClient.Charger>): Int {
        if (chargers.isEmpty()) return 0
        val dao = chargerDao
        val now = System.currentTimeMillis()
        val existing = dao.byIds(chargers.map { it.id }).associateBy { it.id }
        dao.upsertAll(
            chargers.map { c ->
                val ex = existing[c.id]
                if (ex == null) {
                    c.toEntity(now)
                } else {
                    ex.copy(
                        name = c.name,
                        latitude = c.latitude,
                        longitude = c.longitude,
                        powerKw = c.powerKw,
                        connector = c.connector,
                        isOperational = c.isOperational,
                        dataHash = dataHash(c),
                        lastSeen = now,
                        refreshCount = ex.refreshCount + 1,
                    )
                }
            }
        )
        return chargers.size - existing.size
    }

    /**
     * Delete cached chargers inside the circle that were NOT returned by an
     * exhaustive fetch. Inset 0.7 keeps the box corners (0.7×√2 ≈ 0.99)
     * inside the true circle so out-of-circle chargers survive.
     */
    suspend fun tombstoneCircle(fetchedIds: List<Long>, centerLat: Double, centerLon: Double, radiusKm: Double) {
        if (fetchedIds.isEmpty()) return
        val inset = radiusKm * 0.7
        val latPerKm = 1.0 / 111.32
        val lonPerKm = 1.0 / (111.32 * Math.cos(Math.toRadians(centerLat)))
        chargerDao.deleteOutside(
            ids = fetchedIds,
            lat0 = centerLat - inset * latPerKm,
            lat1 = centerLat + inset * latPerKm,
            lon0 = centerLon - inset * lonPerKm,
            lon1 = centerLon + inset * lonPerKm,
        )
    }

    fun dataHash(c: OcmClient.Charger): Int {
        var h = 17
        h = 31 * h + c.name.hashCode()
        h = 31 * h + c.latitude.toRawBits().hashCode()
        h = 31 * h + c.longitude.toRawBits().hashCode()
        h = 31 * h + c.powerKw.toRawBits().hashCode()
        h = 31 * h + c.connector.hashCode()
        h = 31 * h + (if (c.isOperational) 1 else 0)
        return h
    }

    private fun OcmClient.Charger.toEntity(now: Long) = ChargerEntity(
        id = id,
        name = name,
        latitude = latitude,
        longitude = longitude,
        powerKw = powerKw,
        connector = connector,
        isOperational = isOperational,
        dataHash = dataHash(this),
        firstSeen = now,
        lastSeen = now,
        refreshCount = 1,
    )
}

fun ChargerEntity.toCharger() = OcmClient.Charger(
    id = id,
    name = name,
    latitude = latitude,
    longitude = longitude,
    powerKw = powerKw,
    isOperational = isOperational,
    connector = connector,
)

@Entity(tableName = "chargers")
data class ChargerEntity(
    @PrimaryKey val id: Long,
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val powerKw: Double,
    val connector: String,
    val isOperational: Boolean,
    val dataHash: Int,
    val firstSeen: Long,
    val lastSeen: Long,
    val refreshCount: Int,
)

@Entity(
    tableName = "coverage",
    indices = [Index(value = ["centerLat", "centerLon", "radiusKm"], unique = true)],
)
data class CoverageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val centerLat: Double,
    val centerLon: Double,
    val radiusKm: Double,
    val fetchedAt: Long,
    val resultCount: Int,
    val exhaustive: Boolean,
)

/** one SQL-computed cluster cell (zoom-dependent grid) */
data class ChargerCluster(val lat: Double, val lon: Double, val n: Int)

@Dao
interface ChargerDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(changers: List<ChargerEntity>)

    @Query("SELECT * FROM chargers WHERE id IN (:ids)")
    suspend fun byIds(ids: List<Long>): List<ChargerEntity>

    @Query("SELECT * FROM chargers")
    suspend fun all(): List<ChargerEntity>

    @Query("SELECT * FROM chargers WHERE latitude BETWEEN :lat0 AND :lat1 AND longitude BETWEEN :lon0 AND :lon1")
    suspend fun inBounds(lat0: Double, lat1: Double, lon0: Double, lon1: Double): List<ChargerEntity>

    /**
     * Planner-facing bounded lookup: power-filtered, optional fast-connector
     * filter (so the LIMIT cannot truncate a qualifying fast row behind AC
     * rows), operational-first and power-ordered, capped by the retained-
     * candidate limit. No index is added on purpose (a Room version bump would
     * destructively wipe the cache).
     */
    @Query(
        """SELECT * FROM chargers
           WHERE latitude BETWEEN :lat0 AND :lat1 AND longitude BETWEEN :lon0 AND :lon1
             AND powerKw >= :minPowerKw
             AND (:fastOnly = 0 OR connector LIKE '%ccs%' OR connector LIKE '%chademo%')
           ORDER BY isOperational DESC, powerKw DESC
           LIMIT :limit"""
    )
    suspend fun inBoundsPowerOrdered(
        lat0: Double, lat1: Double, lon0: Double, lon1: Double,
        minPowerKw: Double, fastOnly: Boolean, limit: Int,
    ): List<ChargerEntity>

    /**
     * Zoom-dependent clustering: group chargers in the box into grid cells of
     * latStep/lonStep degrees — each row is one cluster with its TRUE count,
     * computed from all cached chargers without loading them all.
     */
    @Query(
        """SELECT AVG(latitude) AS lat, AVG(longitude) AS lon, COUNT(*) AS n
           FROM chargers
           WHERE latitude BETWEEN :lat0 AND :lat1 AND longitude BETWEEN :lon0 AND :lon1
           GROUP BY CAST(latitude / :latStep AS INTEGER), CAST(longitude / :lonStep AS INTEGER)"""
    )
    suspend fun clusterBy(
        lat0: Double, lat1: Double, lon0: Double, lon1: Double,
        latStep: Double, lonStep: Double,
    ): List<ChargerCluster>

    @Query("DELETE FROM chargers WHERE id NOT IN (:ids) AND latitude BETWEEN :lat0 AND :lat1 AND longitude BETWEEN :lon0 AND :lon1")
    suspend fun deleteOutside(ids: List<Long>, lat0: Double, lat1: Double, lon0: Double, lon1: Double)

    @Query("SELECT COUNT(*) FROM chargers")
    suspend fun count(): Int
}

@Dao
interface CoverageDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(coverage: CoverageEntity)

    @Query("SELECT * FROM coverage WHERE fetchedAt > :since")
    suspend fun coverageSince(since: Long): List<CoverageEntity>

    @Query("DELETE FROM coverage")
    suspend fun clear()
}

@Database(
    entities = [ChargerEntity::class, CoverageEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class ChargerDatabase : RoomDatabase() {
    abstract fun chargerDao(): ChargerDao
    abstract fun coverageDao(): CoverageDao
}
