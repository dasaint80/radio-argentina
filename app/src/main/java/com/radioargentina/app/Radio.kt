package com.radioargentina.app

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer

/**
 * Station catalogue, favourites and recently played, shared by the phone UI and the playback
 * service (same process). Stations come from the Radio Browser API and are cached on disk so
 * the app starts instantly and still works with a weak signal.
 */
object Radio {
    private const val TAG = "Radio"
    const val USER_AGENT = "RadioArgentinaAndroid/0.1"
    private const val CACHE_MAX_AGE_MS = 24L * 60 * 60 * 1000
    private const val RECENT_MAX = 15
    private const val POPULAR_MAX = 100
    private val MIRRORS = listOf(
        "de1.api.radio-browser.info",
        "de2.api.radio-browser.info",
        "fi1.api.radio-browser.info",
    )

    // List ids used by the phone UI and by Android Auto's browse tree.
    const val LIST_FAV = "fav"
    const val LIST_RECENT = "recent"
    const val LIST_POPULAR = "popular"
    const val LIST_ALL = "all"
    const val LIST_PROVINCES = "prov"
    const val PROVINCE_PREFIX = "prov:"
    const val LIST_SEARCH = "search"
    const val OTHER_PROVINCE = "Other / unknown"

    private lateinit var appContext: Context
    private lateinit var prefs: SharedPreferences
    private val loadMutex = Mutex()
    private val refreshMutex = Mutex()
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _stations = MutableStateFlow<List<Station>>(emptyList())
    val stations: StateFlow<List<Station>> = _stations
    private val _favorites = MutableStateFlow<List<Station>>(emptyList())
    val favorites: StateFlow<List<Station>> = _favorites
    private val _recent = MutableStateFlow<List<Station>>(emptyList())
    val recent: StateFlow<List<Station>> = _recent
    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val cacheFile get() = File(appContext.filesDir, "stations.json")

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        prefs = appContext.getSharedPreferences("radio", Context.MODE_PRIVATE)
        _favorites.value = readList("favorites")
        _recent.value = readList("recent")
    }

    /**
     * Returns the station list. A cached list is returned at once and refreshed in the background
     * when older than a day, so a weak signal never delays playback. [force] waits for the network.
     */
    suspend fun ensureLoaded(force: Boolean = false): List<Station> {
        loadMutex.withLock {
            if (_stations.value.isEmpty()) withContext(Dispatchers.IO) {
                if (cacheFile.exists()) {
                    runCatching { _stations.value = parse(cacheFile.readText()) }
                        .onFailure { Log.w(TAG, "bad cache", it) }
                }
            }
        }
        if (force || _stations.value.isEmpty()) {
            refresh(force)
        } else if (System.currentTimeMillis() - cacheFile.lastModified() > CACHE_MAX_AGE_MS &&
            !refreshMutex.isLocked
        ) {
            background.launch { refresh(force = true) }
        }
        return _stations.value
    }

    private suspend fun refresh(force: Boolean) = refreshMutex.withLock {
        if (!force && _stations.value.isNotEmpty()) return@withLock // loaded while we waited
        _loading.value = true
        try {
            val (body, list) = withContext(Dispatchers.IO) {
                val text = fetch("/json/stations/search?countrycode=AR&hidebroken=true&limit=5000")
                text to parse(text)
            }
            if (list.isNotEmpty()) {
                _stations.value = list
                withContext(Dispatchers.IO) { cacheFile.writeText(body) }
                withContext(Dispatchers.Main) { refreshSaved(list) }
                _error.value = null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "station refresh failed", e)
            if (_stations.value.isEmpty()) _error.value = "Couldn't load stations. Check your connection."
        } finally {
            _loading.value = false
        }
    }

    private fun parse(body: String): List<Station> {
        val arr = JSONArray(body)
        val seenUrls = HashSet<String>()
        val out = ArrayList<Station>(arr.length())
        for (i in 0 until arr.length()) {
            val s = Station.fromJson(arr.getJSONObject(i)) ?: continue
            if (seenUrls.add(s.url.lowercase())) out.add(s)
        }
        out.sortBy { fold(it.name) }
        return out
    }

    private fun fetch(path: String): String {
        var last: Exception? = null
        for (host in MIRRORS.shuffled()) {
            try {
                val conn = URL("https://$host$path").openConnection() as HttpURLConnection
                conn.setRequestProperty("User-Agent", USER_AGENT)
                conn.connectTimeout = 10_000
                conn.readTimeout = 30_000
                try {
                    if (conn.responseCode != 200) throw IllegalStateException("HTTP ${conn.responseCode} from $host")
                    return conn.inputStream.bufferedReader().use { it.readText() }
                } finally {
                    conn.disconnect()
                }
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: IllegalStateException("no mirrors")
    }

    /** Tells Radio Browser a station was played (their popularity ranking relies on this). */
    suspend fun countClick(station: Station) = withContext(Dispatchers.IO) {
        runCatching { fetch("/json/url/" + URLEncoder.encode(station.id, "UTF-8")) }
    }

    // ---- lists -------------------------------------------------------------------------------

    fun byId(id: String): Station? =
        _stations.value.firstOrNull { it.id == id }
            ?: _favorites.value.firstOrNull { it.id == id }
            ?: _recent.value.firstOrNull { it.id == id }

    fun popular(): List<Station> = _stations.value.sortedByDescending { it.clicks }.take(POPULAR_MAX)

    fun provinceOf(s: Station) = s.province.ifBlank { OTHER_PROVINCE }

    /** Provinces with their station counts, biggest first, "Other / unknown" last. */
    fun provinces(): List<Pair<String, Int>> =
        _stations.value.groupingBy { provinceOf(it) }.eachCount().toList()
            .sortedWith(compareBy<Pair<String, Int>> { it.first == OTHER_PROVINCE }.thenByDescending { it.second })

    fun list(listId: String): List<Station> = when {
        listId == LIST_FAV -> _favorites.value
        listId == LIST_RECENT -> _recent.value
        listId == LIST_POPULAR -> popular()
        listId == LIST_ALL -> _stations.value
        listId.startsWith(PROVINCE_PREFIX) -> {
            val p = listId.removePrefix(PROVINCE_PREFIX)
            _stations.value.filter { provinceOf(it) == p }.sortedByDescending { it.clicks }
        }
        listId.startsWith("$LIST_SEARCH:") -> search(listId.removePrefix("$LIST_SEARCH:"))
        else -> emptyList()
    }

    /** Accent- and case-insensitive search on name, then tags and province. */
    fun search(query: String): List<Station> {
        val q = fold(query).trim()
        if (q.isEmpty()) return emptyList()
        val words = q.split(Regex("\\s+"))
        return _stations.value.mapNotNull { s ->
            val name = fold(s.name)
            val rest = fold(s.tags + " " + s.province)
            val score = when {
                name.startsWith(q) -> 0
                name.contains(q) -> 1
                words.all { name.contains(it) } -> 2
                words.all { name.contains(it) || rest.contains(it) } -> 3
                else -> return@mapNotNull null
            }
            s to score
        }.sortedWith(compareBy<Pair<Station, Int>> { it.second }.thenByDescending { it.first.clicks })
            .map { it.first }
    }

    fun fold(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()

    // ---- favourites & recent -----------------------------------------------------------------

    fun isFavorite(id: String) = _favorites.value.any { it.id == id }

    fun toggleFavorite(s: Station) {
        val cur = _favorites.value
        _favorites.value = if (cur.any { it.id == s.id }) cur.filterNot { it.id == s.id } else cur + s
        writeList("favorites", _favorites.value)
    }

    fun markPlayed(s: Station) {
        _recent.value = (listOf(s) + _recent.value.filterNot { it.id == s.id }).take(RECENT_MAX)
        writeList("recent", _recent.value)
        prefs.edit().putString("last", s.id).apply()
    }

    fun lastPlayed(): Station? = prefs.getString("last", null)?.let { byId(it) }

    /** Keeps saved stations' stream URLs current when the directory changes them. */
    private fun refreshSaved(fresh: List<Station>) {
        val map = fresh.associateBy { it.id }
        _favorites.value = _favorites.value.map { map[it.id] ?: it }
        _recent.value = _recent.value.map { map[it.id] ?: it }
        writeList("favorites", _favorites.value)
        writeList("recent", _recent.value)
    }

    private fun readList(key: String): List<Station> = runCatching {
        val arr = JSONArray(prefs.getString(key, "[]"))
        (0 until arr.length()).mapNotNull { Station.fromJson(arr.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    private fun writeList(key: String, list: List<Station>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs.edit().putString(key, arr.toString()).apply()
    }
}
