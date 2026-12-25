package pl.ruby.lubiechowlabs.autobus.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

val CityConfig.isWalbrzych: Boolean get() = id == 10 && cityCode == "WALBR"

enum class WalbrzychApi(val label: String) {
    AUTO("Automatycznie · najpierw portal, potem MyBus"),
    PORTAL("Tylko rozklad.walbrzych.eu"),
    MYBUS("Tylko MyBus");

    internal suspend fun <T> request(portal: suspend () -> T, myBus: suspend () -> T): T {
        if (this == MYBUS) return myBus()
        return try {
            portal()
        } catch (failure: Exception) {
            if (failure is CancellationException || this == PORTAL) throw failure
            currentCoroutineContext().ensureActive()
            try {
                myBus()
            } catch (fallback: Exception) {
                if (fallback is CancellationException) throw fallback
                throw IOException("Portal: ${failure.message}. MyBus: ${fallback.message}", failure)
            }
        }
    }
}

internal const val PORTAL_HOME = "https://rozklad.walbrzych.eu/"

/** The HTML content type is also used for successful JSON and XML responses. */
internal class WalbrzychClient(private val base: HttpUrl = "${PORTAL_HOME}Home/".toHttpUrl()) {
    private val http = OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS).build()

    suspend fun get(method: String, vararg params: Pair<String, Any>): ByteArray {
        val url = base.newBuilder().addPathSegment(method).apply {
            params.forEach { (key, value) -> addQueryParameter(key, value.toString()) }
        }.build()
        return suspendCancellableCoroutine { continuation ->
            val call = http.newCall(Request.Builder().url(url).header("User-Agent", "autoBus/1.1").get().build())
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    continuation.resumeWith(runCatching {
                        response.use {
                            if (!it.isSuccessful) throw IOException("$method HTTP ${it.code}")
                            val body = it.body ?: throw IOException("Brak danych $method")
                            if (body.source().request(4L * 1024 * 1024 + 1)) throw IOException("Za duża odpowiedź $method")
                            body.bytes()
                        }
                    })
                }
            })
        }
    }

    suspend fun json(method: String, vararg params: Pair<String, Any>) =
        JSONArray(get(method, *params).toString(Charsets.UTF_8).removePrefix("\uFEFF"))
}

/**
 * The operator does not supply a bulk database. The index and each complete stop are
 * published atomically, keyed by ttId. A cancelled offline download can resume per stop.
 */
internal class WalbrzychPortal(private val dir: File, private val client: WalbrzychClient = WalbrzychClient()) {
    private val indexFile = File(dir, "index.gz")
    private val sync = Mutex()
    private val stopLocks = Array(32) { Mutex() }
    private val permits = Semaphore(3)
    @Volatile private var index: ScheduleSnapshot? = null
    // A boarding stop can have a timetable for only some of its advertised lines.
    private val empty = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    val emptyLines = empty.asStateFlow()

    private fun exclusions(version: Int) = File(dir, "empty-lines-$version.gz")

    private fun restoreExclusions(version: Int): Map<String, Set<String>> = runCatching {
        val data = exclusions(version).readJson()
        data.keys().asSequence().associateWith { id ->
            val lines = data.getJSONArray(id)
            List(lines.length(), lines::getString).toSet()
        }
    }.getOrDefault(emptyMap())

    @Synchronized private fun recordEmpty(version: Int, stop: StopData, tables: List<PortalTimetable>) {
        if (index?.version?.version != version) return
        val missing = stop.timetables.map { it.line }.toSet() - tables.flatMap { it.tables }.map { it.line }.toSet()
        if (missing == empty.value[stop.id].orEmpty()) return
        val next = if (missing.isEmpty()) empty.value - stop.id else empty.value + (stop.id to missing)
        val data = JSONObject()
        next.forEach { (id, lines) -> data.put(id, JSONArray(lines)) }
        exclusions(version).publish(data)
        empty.value = next
    }

    private val boards = mutableMapOf<String, Pair<Instant, RealTimeDepartures>>()

    @Synchronized fun recentBoard(id: String): RealTimeDepartures? =
        boards[id]?.takeIf { it.first.isAfter(Instant.now().minusSeconds(60)) }?.second

    private fun File.readJson(): JSONObject = GZIPInputStream(inputStream()).bufferedReader().use {
        JSONObject(it.readText())
    }

    private fun File.publish(data: JSONObject) {
        parentFile!!.mkdirs()
        val tmp = File.createTempFile("new-", ".gz", parentFile)
        try {
            GZIPOutputStream(tmp.outputStream()).bufferedWriter().use { it.write(data.toString()) }
            Files.move(tmp.toPath(), toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            tmp.delete()
        }
    }

    @Synchronized fun cached(): ScheduleSnapshot? = index ?: runCatching {
        WalbrzychSchedule.index(indexFile.readJson()).also {
            empty.value = restoreExclusions(it.version.version)
            index = it
        }
    }.getOrNull()

    fun integrity(): ScheduleIntegrityReport? = cached()?.let { snapshot ->
        val tables = snapshot.stops.flatMap { it.timetables }
        ScheduleIntegrityReport(snapshot.stops.size, snapshot.portalRoutes.size,
            tables.distinctBy { it.variant }.size, tables.size, snapshot.version)
    }

    suspend fun synchronize(): SyncResult = sync.withLock {
        val version = WalbrzychSchedule.version(client.json("GetTimetableInformation"))
        val cached = cached()
        if (cached?.version == version) {
            // Cached timetable files carry the day of their download. Refresh just the
            // day code after midnight without re-downloading every line.
            if (dayCode(version.version, TransitTime.now().toLocalDate()) == null) {
                try {
                    departures(cached.stops.first { it.timetables.isNotEmpty() }.id)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A missing board must not invalidate an unchanged static timetable.
                }
            }
            return@withLock SyncResult.Current(cached)
        }
        val ttId = "ttId" to version.version
        val stops = client.json("GetMapBusStopList", ttId)
        val routes = client.json("GetRouteList", ttId)
        val tracks = JSONObject()
        coroutineScope {
            WalbrzychSchedule.routeList(routes).values.map { id ->
                async { permits.withPermit { id to client.json("GetTracks", "routeId" to id, ttId) } }
            }.awaitAll().forEach { (id, data) -> tracks.put(id.toString(), data) }
        }
        val data = JSONObject().put("version", version.version).put("from", version.validFrom)
            .put("updated", Instant.now().toEpochMilli()).put("stops", stops).put("lines", routes).put("tracks", tracks)
        val snapshot = WalbrzychSchedule.index(data)
        currentCoroutineContext().ensureActive()
        synchronized(this) {
            indexFile.publish(data)
            empty.value = emptyMap()
            boards.clear()
            index = snapshot
        }
        // Publish the new index first. A failed sync must leave the offline schedule intact.
        // Keep one previous version for screens still using it during the transition.
        prunePortalCache(dir, setOfNotNull(version.version, cached?.version?.version))
        SyncResult.Downloaded(snapshot)
    }

    private fun dayCode(version: Int, date: LocalDate): String? = runCatching {
        File(dir, "day-$version.gz").readJson()
            .takeIf { it.getString("date") == date.toString() }?.getString("code")
    }.getOrNull()

    private fun saveDay(version: Int, date: LocalDate, code: String) {
        if (code.isBlank() || code == dayCode(version, date)) return
        File(dir, "day-$version.gz").publish(JSONObject().put("date", date.toString()).put("code", code))
    }

    suspend fun departures(id: String): RealTimeDepartures {
        val xml = client.get("GetTimetableReal", "busStopId" to id)
        val now = TransitTime.now()
        val result = WalbrzychLive.departures(xml, id, now)
        val version = index?.version?.version
        if (version != null && result.serviceDayCode != null) {
            runCatching { saveDay(version, now.toLocalDate(), result.serviceDayCode) }
        }
        synchronized(this) {
            val cutoff = Instant.now().minusSeconds(60)
            boards.entries.removeAll { it.value.first.isBefore(cutoff) }
            boards[id] = Instant.now() to result
        }
        return result
    }

    suspend fun tripRoute(snapshot: ScheduleSnapshot, stopId: String, table: TimetableData): TimetableData {
        val tripId = table.plannedTripIds.first()
        val version = snapshot.version.version
        val file = File(dir, "trips/$version/$tripId.gz")
        if (file.isFile) runCatching {
            WalbrzychSchedule.tripRoute(file.readJson().getJSONArray("trip"), table, stopId)
        }.getOrNull()?.let { return it }
        val trip = client.json("GetTripTimeTable", "tripId" to tripId, "ttId" to version)
        val route = WalbrzychSchedule.tripRoute(trip, table, stopId)
        require(snapshot.stops.map { it.id }.toSet().containsAll(route.routeStopIds))
        file.publish(JSONObject().put("trip", trip))
        return route
    }

    suspend fun departureInfo(date: LocalDate, stopId: String, tripId: Long): DepartureInfo? {
        val snapshot = forStops(cached() ?: return null, setOf(stopId))
        val stop = snapshot.stops.firstOrNull { it.id == stopId } ?: return null
        val table = stop.timetables.singleOrNull {
            tripId in it.plannedTripIds && it.serviceDayCode in snapshot.activeServiceCodes(date)
        } ?: return null
        val trip = client.json("GetTripTimeTable", "tripId" to tripId, "ttId" to snapshot.version.version)
        val stops = trip.getJSONArray(2).getJSONArray(0)
        val minute = trip.getJSONArray(1).rows().firstOrNull {
            stops.getJSONArray(it.getInt(0)).getInt(0).toString() == stopId &&
                it.getInt(1) * 60 == table.departureSeconds[table.plannedTripIds.indexOf(tripId)]
        }?.getInt(1) ?: return null
        return DepartureInfo(Math.toIntExact(tripId), minute * 60, table.variant.substringBefore('_').toInt(),
            table.line, table.directionCode, table.direction, table.times[table.plannedTripIds.indexOf(tripId)],
            null, "", "", 0)
    }

    private fun stopFile(version: Int, stop: StopData) = File(dir, "$version/${stop.id.toInt()}.gz")

    private fun parseStop(snapshot: ScheduleSnapshot, stop: StopData, data: JSONObject) =
        stop.timetables.map { it.line }.distinct().map { line ->
            val routeId = snapshot.portalRoutes.getValue(line)
            WalbrzychSchedule.timetable(data.getJSONArray(routeId.toString()), line, routeId, snapshot.version.version, stop)
        }

    private suspend fun tables(snapshot: ScheduleSnapshot, stop: StopData, today: LocalDate): List<PortalTimetable> {
        val version = snapshot.version.version
        val file = stopFile(version, stop)
        val routes = stop.timetables.map { it.line }.distinct().associateWith(snapshot.portalRoutes::getValue)
        return stopLocks[stop.id.toInt() % stopLocks.size].withLock {
            if (file.isFile) runCatching { parseStop(snapshot, stop, file.readJson()) }.getOrNull()?.let { return@withLock it }
            val data = JSONObject()
            coroutineScope {
                routes.values.map { route ->
                    async {
                        permits.withPermit {
                            route to client.json("GetBusStopTimeTable", "busStopId" to stop.id,
                                "routeId" to route, "ttId" to version)
                        }
                    }
                }.awaitAll().forEach { (route, json) -> data.put(route.toString(), json) }
            }
            val parsed = parseStop(snapshot, stop, data)
            currentCoroutineContext().ensureActive()
            file.publish(data)
            parsed.firstOrNull()?.today?.takeIf { it.isNotBlank() }?.let {
                saveDay(version, today, it)
            }
            parsed
        }.also { recordEmpty(version, stop, it) }
    }

    suspend fun forStops(
        snapshot: ScheduleSnapshot,
        ids: Set<String>,
        cachedOnly: Boolean = false,
    ): ScheduleSnapshot {
        val today = TransitTime.now().toLocalDate()
        val days = mutableMapOf<String, ServiceDay>()
        val stops = snapshot.stops.map { stop ->
            if (stop.id !in ids || stop.timetables.isEmpty()) stop else {
                val parts = if (cachedOnly) {
                    val file = stopFile(snapshot.version.version, stop)
                    if (!file.isFile) return@map stop
                    runCatching { parseStop(snapshot, stop, file.readJson()) }.getOrNull() ?: return@map stop
                } else tables(snapshot, stop, today)
                parts.flatMap { it.days }.forEach { days[it.code] = it }
                stop.copy(timetables = parts.flatMap { it.tables })
            }
        }
        val code = dayCode(snapshot.version.version, today)
        return snapshot.copy(stops = stops, serviceDays = days.values.sortedBy { it.order },
            calendar = WalbrzychSchedule.calendar(today, code.orEmpty()))
    }

    suspend fun downloadAll(snapshot: ScheduleSnapshot, progress: (Int, Int) -> Unit) {
        val stops = snapshot.stops.filter { it.timetables.isNotEmpty() }
        progress(0, stops.size)
        stops.forEachIndexed { i, stop ->
            currentCoroutineContext().ensureActive()
            if (!stopFile(snapshot.version.version, stop).isFile) delay(300)
            tables(snapshot, stop, TransitTime.now().toLocalDate())
            progress(i + 1, stops.size)
        }
    }

    companion object {
        @Volatile private var shared: WalbrzychPortal? = null
        fun instance(filesDir: File): WalbrzychPortal = shared ?: synchronized(this) {
            shared ?: WalbrzychPortal(File(filesDir, "walbrzych-portal")).also { shared = it }
        }
    }
}

/** Remove only files owned by the versioned cache. Cleanup is best effort. */
internal fun prunePortalCache(dir: File, keep: Set<Int>) {
    val metadata = Regex("""(?:day|empty-lines)-(\d+)\.gz""")
    fun pruneDirectories(parent: File) {
        parent.listFiles()?.forEach { folder ->
            val version = folder.name.toIntOrNull() ?: return@forEach
            if (version !in keep && folder.isDirectory && !Files.isSymbolicLink(folder.toPath())) {
                folder.deleteRecursively()
            }
        }
    }
    runCatching {
        pruneDirectories(dir)
        pruneDirectories(File(dir, "trips"))
        dir.listFiles()?.forEach { file ->
            val version = metadata.matchEntire(file.name)?.groupValues?.get(1)?.toIntOrNull()
            if (version != null && version !in keep && file.isFile) file.delete()
        }
    }
}
