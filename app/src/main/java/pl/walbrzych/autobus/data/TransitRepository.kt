package pl.ruby.lubiechowlabs.autobus.data

import android.content.Context
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl

/** Coordinates the selected operator protocol with its last known-good local cache. */
class TransitRepository(
    context: Context,
    private val city: CityConfig,
    useHttps: Boolean = UserInterfacePreferences(context).useHttps(),
    api: WalbrzychApi = UserInterfacePreferences(context).walbrzychApi(),
) {
    private val appContext = context.applicationContext
    private val source = if (city.isWalbrzych) api else WalbrzychApi.MYBUS
    private val portal by lazy { WalbrzychPortal.instance(appContext.filesDir) }
    private val gps = lazy { WalbrzychGps(appContext) }

    internal val emptyPortalLines get() = portal.emptyLines

    // Called on the main thread. During navigation both screens can be composed at once.
    private var vehicleScreens = 0

    internal fun retainVehicleSession() {
        vehicleScreens++
    }

    internal fun releaseVehicleSession() {
        check(vehicleScreens > 0)
        if (--vehicleScreens == 0 && gps.isInitialized()) gps.value.close()
    }

    private val myBusStore by lazy { ScheduleFileStore(appContext, city.id) }
    private val gtfsStore by lazy { GtfsScheduleStore(appContext, city.id) }
    private val myBusService by lazy {
        MyBusHttpClient("${city.serviceBaseUrl(useHttps).trimEnd('/')}/".toHttpUrl(), city.cityCode)
    }
    private val myBusSync by lazy { ScheduleSyncCoordinator(myBusService, myBusStore) }
    private val zditmClient by lazy { ZditmGtfsClient() }
    private val zditmRealtime by lazy { ZditmRealtimeRepository(gtfsStore, zditmClient) }

    suspend fun cachedSchedule(): ScheduleSnapshot? = withContext(Dispatchers.IO) { cachedIndex() }

    internal fun cachedIndex(): ScheduleSnapshot? = when (city.dataSource) {
        CityDataSource.MYBUS -> when (source) {
            WalbrzychApi.PORTAL -> portal.cached()
            WalbrzychApi.MYBUS -> myBusStore.cachedSnapshot()
            WalbrzychApi.AUTO -> portal.cached() ?: myBusStore.cachedSnapshot()
        }
        CityDataSource.ZDITM_GTFS -> gtfsStore.cachedSnapshot()
    }

    fun cacheIntegrity(): ScheduleIntegrityReport? = when (city.dataSource) {
        CityDataSource.MYBUS -> when (source) {
            WalbrzychApi.PORTAL -> portal.integrity()
            WalbrzychApi.MYBUS -> myBusStore.activeIntegrity()
            WalbrzychApi.AUTO -> portal.integrity() ?: myBusStore.activeIntegrity()
        }
        CityDataSource.ZDITM_GTFS -> gtfsStore.activeIntegrity()
    }

    suspend fun scheduleForStops(index: ScheduleSnapshot, ids: Set<String>): ScheduleSnapshot =
        withContext(Dispatchers.IO) {
            if (index.portalRoutes.isEmpty()) return@withContext index
            source.request({ portal.forStops(index, ids) }) {
                val local = myBusSchedule()
                require(local.stops.map { it.id }.containsAll(ids)) { "Brak przystanku w MyBus." }
                local
            }
        }

    internal suspend fun myBusSchedule(): ScheduleSnapshot = withContext(Dispatchers.IO) {
        require(city.dataSource == CityDataSource.MYBUS && source != WalbrzychApi.PORTAL)
        myBusStore.cachedSnapshot() ?: myBusSync.synchronize().snapshot
    }

    internal suspend fun portalTripRoute(index: ScheduleSnapshot, stopId: String, table: TimetableData) =
        withContext(Dispatchers.IO) {
            require(source != WalbrzychApi.MYBUS && index.portalRoutes.isNotEmpty())
            portal.tripRoute(index, stopId, table)
        }

    suspend fun downloadOffline(index: ScheduleSnapshot, progress: (Int, Int) -> Unit) =
        withContext(Dispatchers.IO) {
            require(source != WalbrzychApi.MYBUS && index.portalRoutes.isNotEmpty())
            portal.downloadAll(index, progress)
        }

    suspend fun loadInitial(): Result<ScheduleSnapshot> = withContext(Dispatchers.IO) {
        cachedSchedule()?.let(Result.Companion::success) ?: synchronize().map { it.snapshot }
    }

    suspend fun synchronize(): Result<SyncResult> = withContext(Dispatchers.IO) {
        runCatching {
            when (city.dataSource) {
                CityDataSource.MYBUS -> source.request({ portal.synchronize() }, { myBusSync.synchronize() })
                CityDataSource.ZDITM_GTFS -> synchronizeZditm()
            }
        }
    }

    suspend fun realTimeDepartures(stopId: String): Result<RealTimeDepartures> = withContext(Dispatchers.IO) {
        runCatching {
            when (city.dataSource) {
                CityDataSource.MYBUS -> source.request({ portal.departures(stopId) }) {
                    myBusService.realTimeDepartures(stopId.toInt())
                }
                CityDataSource.ZDITM_GTFS -> zditmRealtime.departures(stopId)
            }
        }
    }

    /** Enrich only visible stop boards. Never mix live course IDs from different operators. */
    internal suspend fun boardVehicles(board: RealTimeDepartures): List<LiveVehicle> =
        withContext(Dispatchers.IO) {
            if (city.dataSource != CityDataSource.MYBUS) return@withContext emptyList()
            val candidates = board.departures.filter {
                it.vehicleNumber != null && !it.hasSubMinuteEta && it.etaMinutes == null
            }
            if (candidates.isEmpty()) return@withContext emptyList()

            suspend fun optional(fetch: suspend () -> List<LiveVehicle>) = try {
                fetch()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList<LiveVehicle>() // The stop board is still usable if GPS is unavailable.
            }

            // In AUTO mode the board itself can come from the fallback.
            if (candidates.first().boardTime != null) {
                candidates.groupBy { it.line }.flatMap { (line, rows) ->
                    optional { gps.value.boardVehicles(line, rows.mapNotNull { it.vehicleNumber }.toSet()) }
                }
            } else {
                optional { myBusService.vehiclesBySideNumbers(candidates.mapNotNull { it.vehicleNumber }.toSet()) }
            }
        }

    /** Not called by stop UI: nUqTripId is obtained only from the route-planner response. */
    suspend fun departureInfo(date: LocalDate, stopId: String, uniqueTripId: Long): Result<DepartureInfo?> = withContext(Dispatchers.IO) {
        runCatching {
            when (city.dataSource) {
                CityDataSource.MYBUS -> if (source != WalbrzychApi.MYBUS && portal.cached() != null) {
                    // Portal tripId and MyBus nUqTripId are not interchangeable.
                    portal.departureInfo(date, stopId, uniqueTripId)
                } else if (source != WalbrzychApi.PORTAL) {
                    myBusService.departureInfo(date, stopId.toInt(), uniqueTripId)
                } else null
                CityDataSource.ZDITM_GTFS -> null
            }
        }
    }

    suspend fun vehicles(
        selected: TimetableData,
        variants: List<TimetableData>,
        portalSchedule: Boolean,
    ): Result<List<LiveVehicle>> = withContext(Dispatchers.IO) {
        runCatching {
            suspend fun myBusVehicles(table: TimetableData, options: List<TimetableData>) =
                myBusService.vehicles(table.line, table.directionCode).filter { it.servesVariant(table, options, false) }

            when {
                city.dataSource == CityDataSource.ZDITM_GTFS ->
                    zditmRealtime.vehicles().filter { it.servesVariant(selected, variants, false) }
                !portalSchedule -> myBusVehicles(selected, variants)
                else -> source.request({
                    gps.value.vehicles(selected.line, selected.directionCode)
                        .filter { it.servesVariant(selected, variants, true) }
                }) {
                    // Portal and MyBus variant codes are unrelated. Only switch on an exact route match.
                    val options = myBusSchedule().stops.flatMap { it.timetables }
                        .filter { it.line == selected.line }
                        .distinctBy { Triple(it.variant, it.directionCode, it.routeStopIds) }
                    val table = options.matchingRoute(selected) ?: return@request emptyList()
                    myBusVehicles(table, options)
                }
            }
        }
    }

    suspend fun vehiclesBySideNumber(sideNumber: Int, line: String, portalBoard: Boolean): Result<List<LiveVehicle>> = withContext(Dispatchers.IO) {
        runCatching {
            when (city.dataSource) {
                CityDataSource.MYBUS -> if (portalBoard) {
                    require(source != WalbrzychApi.MYBUS)
                    gps.value.vehicles(line, number = sideNumber)
                } else {
                    require(source != WalbrzychApi.PORTAL)
                    myBusService.vehiclesBySideNumber(sideNumber)
                }
                CityDataSource.ZDITM_GTFS -> zditmRealtime.vehicles().filter { it.sideNumber == sideNumber }
            }
        }
    }

    private suspend fun synchronizeZditm(): SyncResult {
        val cached = gtfsStore.cachedSnapshot()
        val (eTag, lastModified) = gtfsStore.requestValidators()
        val response = zditmClient.schedule(eTag, lastModified)
        if (cached != null && gtfsStore.isCurrent(response)) return SyncResult.Current(cached)
        val download = response.bytes ?: throw java.io.IOException("ZDiTM nie zwrócił pobranego rozkładu.")
        return SyncResult.Downloaded(gtfsStore.install(download, response))
    }
}

/** Configuration screens only need the list of stops and lines. */
fun cachedScheduleForCity(context: Context, city: CityConfig): ScheduleSnapshot? =
    TransitRepository(context, city).cachedIndex()

suspend fun widgetSchedule(context: Context, city: CityConfig, ids: Set<String>,
    index: ScheduleSnapshot? = cachedScheduleForCity(context, city)): ScheduleSnapshot? {
    if (index == null || index.portalRoutes.isEmpty()) return index
    return kotlinx.coroutines.withTimeoutOrNull(7_000) {
        try {
            TransitRepository(context, city).scheduleForStops(index, ids)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    } ?: WalbrzychPortal.instance(context.filesDir).forStops(index, ids, cachedOnly = true)
}

private val SyncResult.snapshot: ScheduleSnapshot
    get() = when (this) {
        is SyncResult.Current -> snapshot
        is SyncResult.Downloaded -> snapshot
    }
