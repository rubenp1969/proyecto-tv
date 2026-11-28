package ve.cleanroom.xplutotv

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

enum class FavoriteEntityType {
    LIVE,
    SERIES,
    MOVIES
}

@OptIn(UnstableApi::class)
enum class VideoAspectMode(
    val label: String,
    val resizeMode: Int
) {
    ORIGINAL_4_3("Original (4:3)", AspectRatioFrameLayout.RESIZE_MODE_FIT),
    ZOOM_16_9("Zoom 16:9", AspectRatioFrameLayout.RESIZE_MODE_ZOOM),
    STRETCH_FILL("Estirado", AspectRatioFrameLayout.RESIZE_MODE_FILL);

    fun next(): VideoAspectMode {
        val values = entries
        return values[(ordinal + 1) % values.size]
    }
}

/**
 * Preferencias reactivas persistentes estilo DataStore sobre SharedPreferences dedicado.
 */
object AppPreferencesStore {
    private const val PREFS_NAME = "xpluto_datastore_v24"
    private const val KEY_ASPECT_RATIO_MODE = "aspect_ratio_mode"

    private val _aspectModeFlow = MutableStateFlow<VideoAspectMode?>(null)

    fun aspectModeFlow(context: Context): StateFlow<VideoAspectMode> {
        if (_aspectModeFlow.value == null) {
            val saved = context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_ASPECT_RATIO_MODE, VideoAspectMode.ORIGINAL_4_3.name)
            _aspectModeFlow.value = VideoAspectMode.entries.firstOrNull { it.name == saved }
                ?: VideoAspectMode.ORIGINAL_4_3
        }
        @Suppress("UNCHECKED_CAST")
        return _aspectModeFlow.asStateFlow() as StateFlow<VideoAspectMode>
    }

    fun getAspectMode(context: Context): VideoAspectMode {
        val current = _aspectModeFlow.value
        if (current != null) return current
        val saved = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_ASPECT_RATIO_MODE, VideoAspectMode.ORIGINAL_4_3.name)
        return (VideoAspectMode.entries.firstOrNull { it.name == saved } ?: VideoAspectMode.ORIGINAL_4_3)
            .also { _aspectModeFlow.value = it }
    }

    fun setAspectMode(context: Context, mode: VideoAspectMode) {
        _aspectModeFlow.value = mode
        val appCtx = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ASPECT_RATIO_MODE, mode.name)
                .apply()
        }
    }
}

/**
 * Base de datos SQLite local polimórfica para favoritos (LIVE | SERIES | MOVIES).
 */
private class FavoritesDatabaseHelper(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DB_NAME,
    null,
    DB_VERSION
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_FAVORITES (
                id TEXT NOT NULL,
                type TEXT NOT NULL,
                updated_at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (id, type)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_fav_type ON $TABLE_FAVORITES(type)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }

    fun queryIdsByType(type: FavoriteEntityType): Set<String> {
        val result = linkedSetOf<String>()
        readableDatabase.rawQuery(
            "SELECT id FROM $TABLE_FAVORITES WHERE type = ?",
            arrayOf(type.name)
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)?.trim().orEmpty()
                if (id.isNotBlank()) result.add(id)
            }
        }
        return result
    }

    fun replaceIdsForType(type: FavoriteEntityType, ids: Set<String>) {
        val db = writableDatabase
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            db.delete(TABLE_FAVORITES, "type = ?", arrayOf(type.name))
            ids.forEach { rawId ->
                val cleanId = rawId.trim()
                if (cleanId.isNotBlank()) {
                    val cv = ContentValues().apply {
                        put("id", cleanId)
                        put("type", type.name)
                        put("updated_at", now)
                    }
                    db.insertWithOnConflict(TABLE_FAVORITES, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun toggleId(type: FavoriteEntityType, rawId: String): Set<String> {
        val cleanId = rawId.trim()
        if (cleanId.isBlank()) return queryIdsByType(type)
        val db = writableDatabase
        db.beginTransaction()
        try {
            val exists = db.rawQuery(
                "SELECT 1 FROM $TABLE_FAVORITES WHERE id = ? AND type = ? LIMIT 1",
                arrayOf(cleanId, type.name)
            ).use { it.moveToFirst() }

            if (exists) {
                db.delete(TABLE_FAVORITES, "id = ? AND type = ?", arrayOf(cleanId, type.name))
            } else {
                val cv = ContentValues().apply {
                    put("id", cleanId)
                    put("type", type.name)
                    put("updated_at", System.currentTimeMillis())
                }
                db.insertWithOnConflict(TABLE_FAVORITES, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return queryIdsByType(type)
    }

    companion object {
        private const val DB_NAME = "xpluto_favorites_v24.db"
        private const val DB_VERSION = 1
        private const val TABLE_FAVORITES = "favorites"
    }
}

/**
 * Gestor persistente de Favoritos polimórficos (SQLite + compatibilidad previa),
 * Recientes (últimos 10), Canal Anterior y migración sin perder registros de Series VOD.
 */
object FavoritesManager {
    private const val CURRENT_PREFS = "xpluto_prefs_v21"
    private const val LEGACY_V2_PREFS = "xpluto_favorites_v2"
    private const val LEGACY_V1_PREFS = "xpluto_favorites"

    private const val KEY_CHANNEL_IDS = "fav_channel_ids"
    private const val KEY_MOVIE_IDS = "fav_movie_ids"
    private const val KEY_SERIES_IDS = "fav_series_ids"
    private const val KEY_RECENT_CHANNELS = "recent_channel_ids_ordered"
    private const val KEY_PREV_CHANNEL_ID = "previous_channel_id"
    private const val KEY_HUD_BANDWIDTH = "hud_bandwidth_enabled"
    private const val KEY_STAR_TREK_SEEDED = "star_trek_seeded"
    private const val KEY_V1_MIGRATED_V23 = "legacy_v1_migrated_v23"
    private const val KEY_SQLITE_SEEDED_V24 = "sqlite_polymorphic_seeded_v24"
    private const val MAX_RECENTS = 10

    private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val NON_ALPHANUM_REGEX = Regex("[^a-z0-9]")

    @Volatile
    private var dbHelper: FavoritesDatabaseHelper? = null

    private fun getDb(context: Context): FavoritesDatabaseHelper {
        return dbHelper ?: synchronized(this) {
            dbHelper ?: FavoritesDatabaseHelper(context.applicationContext).also { dbHelper = it }
        }
    }

    data class MigratedFavorites(
        val channelIds: Set<String>,
        val movieIds: Set<String>,
        val seriesIds: Set<String>,
        val migratedCount: Int,
        val starTrekSeededNow: Int
    )

    private fun ensureSqliteSeededFromPrefs(context: Context) {
        val prefs = currentPrefs(context)
        if (!prefs.getBoolean(KEY_SQLITE_SEEDED_V24, false)) {
            synchronized(this) {
                if (!prefs.getBoolean(KEY_SQLITE_SEEDED_V24, false)) {
                    val db = getDb(context)
                    val chUnion = (readUnionSet(context, KEY_CHANNEL_IDS) + db.queryIdsByType(FavoriteEntityType.LIVE)).toSet()
                    val movUnion = (readUnionSet(context, KEY_MOVIE_IDS) + db.queryIdsByType(FavoriteEntityType.MOVIES)).toSet()
                    val serUnion = (readUnionSet(context, KEY_SERIES_IDS) + db.queryIdsByType(FavoriteEntityType.SERIES)).toSet()

                    db.replaceIdsForType(FavoriteEntityType.LIVE, chUnion)
                    db.replaceIdsForType(FavoriteEntityType.MOVIES, movUnion)
                    db.replaceIdsForType(FavoriteEntityType.SERIES, serUnion)

                    prefs.edit().putBoolean(KEY_SQLITE_SEEDED_V24, true).apply()
                }
            }
        }
    }

    fun loadFavoriteChannelIds(context: Context): Set<String> {
        ensureSqliteSeededFromPrefs(context)
        return getDb(context).queryIdsByType(FavoriteEntityType.LIVE)
    }

    fun loadFavoriteMovieIds(context: Context): Set<String> {
        ensureSqliteSeededFromPrefs(context)
        return getDb(context).queryIdsByType(FavoriteEntityType.MOVIES)
    }

    fun loadFavoriteSeriesIds(context: Context): Set<String> {
        ensureSqliteSeededFromPrefs(context)
        return getDb(context).queryIdsByType(FavoriteEntityType.SERIES)
    }

    fun toggleFavoriteByType(context: Context, type: FavoriteEntityType, stableId: String): Set<String> {
        ensureSqliteSeededFromPrefs(context)
        val updated = getDb(context).toggleId(type, stableId)
        val key = when (type) {
            FavoriteEntityType.LIVE -> KEY_CHANNEL_IDS
            FavoriteEntityType.SERIES -> KEY_SERIES_IDS
            FavoriteEntityType.MOVIES -> KEY_MOVIE_IDS
        }
        persistSetBoth(context, key, updated)
        return updated
    }

    fun toggleChannelFavorite(context: Context, stableId: String): Set<String> =
        toggleFavoriteByType(context, FavoriteEntityType.LIVE, stableId)

    fun toggleMovieFavorite(context: Context, stableId: String): Set<String> =
        toggleFavoriteByType(context, FavoriteEntityType.MOVIES, stableId)

    fun toggleSeriesFavorite(context: Context, stableId: String): Set<String> =
        toggleFavoriteByType(context, FavoriteEntityType.SERIES, stableId)

    fun migrateLegacyFavorites(
        context: Context,
        channels: List<ChannelItem>,
        movies: List<MovieItem>,
        series: List<SeriesIndexItem>
    ): MigratedFavorites {
        ensureSqliteSeededFromPrefs(context)
        val db = getDb(context)

        val rawCh = (readUnionSet(context, KEY_CHANNEL_IDS) + db.queryIdsByType(FavoriteEntityType.LIVE)).toSet()
        val rawMov = (readUnionSet(context, KEY_MOVIE_IDS) + db.queryIdsByType(FavoriteEntityType.MOVIES)).toSet()
        val rawSer = (readUnionSet(context, KEY_SERIES_IDS) + db.queryIdsByType(FavoriteEntityType.SERIES)).toSet()

        val chById = channels.associateBy { it.id }
        val chByUrl = channels.associateBy { it.url }
        val chByPluto = channels.filter { it.pluto_id.isNotBlank() }.associateBy { it.pluto_id }
        val chByNormName = channels.associateBy { normalizeKey(it.name) }

        val movById = movies.associateBy { it.id }
        val movByUrl = movies.associateBy { it.effectiveUrl }
        val movByNormTitle = movies.associateBy { normalizeKey(it.title) }

        val serById = series.associateBy { it.id }
        val serByPluto = series.filter { it.pluto_id.isNotBlank() }.associateBy { it.pluto_id }
        val serByNormTitle = series.associateBy { normalizeKey(it.title) }

        var migratedCount = 0

        val resolvedCh = linkedSetOf<String>()
        rawCh.forEach { legacy ->
            val matched = chById[legacy]
                ?: chByUrl[legacy]
                ?: chByPluto[legacy.removePrefix("pluto-").substringAfterLast('-')]
                ?: chByNormName[normalizeKey(legacy)]
            if (matched != null) {
                if (matched.id != legacy) migratedCount++
                resolvedCh.add(matched.id)
            } else {
                resolvedCh.add(legacy)
            }
        }

        val resolvedMov = linkedSetOf<String>()
        rawMov.forEach { legacy ->
            val matched = movById[legacy]
                ?: movByUrl[legacy]
                ?: movByNormTitle[normalizeKey(legacy)]
            if (matched != null) {
                if (matched.id != legacy) migratedCount++
                resolvedMov.add(matched.id)
            } else {
                resolvedMov.add(legacy)
            }
        }

        val resolvedSer = linkedSetOf<String>()
        rawSer.forEach { legacy ->
            val matched = serById[legacy]
                ?: serByPluto[legacy.removePrefix("pluto-ser-")]
                ?: serByNormTitle[normalizeKey(legacy)]
            if (matched != null) {
                if (matched.id != legacy) migratedCount++
                resolvedSer.add(matched.id)
            } else {
                // Conservar siempre el ID original de Serie VOD sin descartarlo
                resolvedSer.add(legacy)
            }
        }

        var starTrekAdded = 0
        val prefs = currentPrefs(context)
        val alreadySeeded = prefs.getBoolean(KEY_STAR_TREK_SEEDED, false)
        if (!alreadySeeded && channels.isNotEmpty() && (movies.isNotEmpty() || series.isNotEmpty())) {
            channels.forEach { ch ->
                if (isStarTrekTitle(ch.name) && resolvedCh.add(ch.id)) {
                    starTrekAdded++
                }
            }
            movies.forEach { mov ->
                if (isStarTrekTitle("${mov.title} ${mov.synopsis}") && resolvedMov.add(mov.id)) {
                    starTrekAdded++
                }
            }
            series.forEach { ser ->
                if (isStarTrekTitle("${ser.title} ${ser.synopsis}") && resolvedSer.add(ser.id)) {
                    starTrekAdded++
                }
            }
            prefs.edit().putBoolean(KEY_STAR_TREK_SEEDED, true).apply()
        }

        db.replaceIdsForType(FavoriteEntityType.LIVE, resolvedCh)
        db.replaceIdsForType(FavoriteEntityType.MOVIES, resolvedMov)
        db.replaceIdsForType(FavoriteEntityType.SERIES, resolvedSer)

        persistSetBoth(context, KEY_CHANNEL_IDS, resolvedCh)
        persistSetBoth(context, KEY_MOVIE_IDS, resolvedMov)
        persistSetBoth(context, KEY_SERIES_IDS, resolvedSer)

        return MigratedFavorites(
            channelIds = resolvedCh.toSet(),
            movieIds = resolvedMov.toSet(),
            seriesIds = resolvedSer.toSet(),
            migratedCount = migratedCount,
            starTrekSeededNow = starTrekAdded
        )
    }

    fun loadRecentChannelIds(context: Context): List<String> {
        val raw = currentPrefs(context).getString(KEY_RECENT_CHANNELS, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.split("|").map { it.trim() }.filter { it.isNotBlank() }.take(MAX_RECENTS)
    }

    fun recordRecentChannel(context: Context, stableId: String): List<String> {
        if (stableId.isBlank()) return loadRecentChannelIds(context)
        val currentList = loadRecentChannelIds(context)
        val prevTop = currentList.firstOrNull()
        if (prevTop != null && prevTop != stableId) {
            currentPrefs(context).edit().putString(KEY_PREV_CHANNEL_ID, prevTop).apply()
        }
        val updated = buildList {
            add(stableId)
            currentList.forEach { id ->
                if (id != stableId && size < MAX_RECENTS) add(id)
            }
        }
        currentPrefs(context).edit().putString(KEY_RECENT_CHANNELS, updated.joinToString("|")).apply()
        return updated
    }

    fun loadPreviousChannelId(context: Context): String? =
        currentPrefs(context).getString(KEY_PREV_CHANNEL_ID, null)?.takeIf { it.isNotBlank() }

    fun isHudBandwidthEnabled(context: Context): Boolean =
        currentPrefs(context).getBoolean(KEY_HUD_BANDWIDTH, true)

    fun setHudBandwidthEnabled(context: Context, enabled: Boolean) {
        currentPrefs(context).edit().putBoolean(KEY_HUD_BANDWIDTH, enabled).apply()
    }

    private fun isStarTrekTitle(raw: String): Boolean {
        val norm = normalizeKey(raw)
        return "startrek" in norm || "viajealasestrellas" in norm
    }

    private fun normalizeKey(raw: String): String {
        val dec = Normalizer.normalize(raw, Normalizer.Form.NFD)
        return dec.replace(DIACRITICS_REGEX, "")
            .lowercase()
            .replace(NON_ALPHANUM_REGEX, "")
    }

    private fun readUnionSet(context: Context, key: String): Set<String> {
        val cur = currentPrefs(context).getStringSet(key, emptySet()).orEmpty()
        val leg2 = legacyV2Prefs(context).getStringSet(key, emptySet()).orEmpty()
        val isV1Migrated = currentPrefs(context).getBoolean(KEY_V1_MIGRATED_V23, false)
        val leg1 = if (!isV1Migrated) {
            legacyV1Prefs(context).getStringSet(key, emptySet()).orEmpty()
        } else {
            emptySet()
        }
        return (cur + leg2 + leg1).toSet()
    }

    private fun persistSetBoth(context: Context, key: String, values: Set<String>) {
        val clean = values.toSet()
        currentPrefs(context).edit()
            .putStringSet(key, clean)
            .putBoolean(KEY_V1_MIGRATED_V23, true)
            .apply()
        legacyV2Prefs(context).edit().putStringSet(key, clean).apply()
        legacyV1Prefs(context).edit().remove(key).apply()
    }

    private fun currentPrefs(context: Context) =
        context.getSharedPreferences(CURRENT_PREFS, Context.MODE_PRIVATE)

    private fun legacyV2Prefs(context: Context) =
        context.getSharedPreferences(LEGACY_V2_PREFS, Context.MODE_PRIVATE)

    private fun legacyV1Prefs(context: Context) =
        context.getSharedPreferences(LEGACY_V1_PREFS, Context.MODE_PRIVATE)
}

object ResolutionCache {
    private const val PREFS_NAME = "xpluto_resolution_cache_v21"
    private val memoryCache = ConcurrentHashMap<String, String>()
    @Volatile
    private var isLoaded = false

    fun loadAll(context: Context): Map<String, String> {
        if (!isLoaded) {
            synchronized(memoryCache) {
                if (!isLoaded) {
                    val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    p.all.forEach { (k, v) ->
                        if (v is String && v.isNotBlank()) {
                            memoryCache[k] = v
                        }
                    }
                    isLoaded = true
                }
            }
        }
        return HashMap(memoryCache)
    }

    fun saveResolution(context: Context, stableId: String, resolution: String): Map<String, String> {
        if (stableId.isBlank() || resolution.isBlank() || resolution == "Auto") {
            return loadAll(context)
        }
        loadAll(context)
        val old = memoryCache.put(stableId, resolution)
        if (old != resolution) {
            CoroutineScope(Dispatchers.IO).launch {
                val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                p.edit().putString(stableId, resolution).apply()
            }
        }
        return HashMap(memoryCache)
    }
}
