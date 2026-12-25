package pl.ruby.lubiechowlabs.autobus.data

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.Duration
import java.time.format.DateTimeFormatter

/** Metadata stored with the active, downloaded MyBus SQLite file. */
data class ScheduleVersion(
    val version: Int,
    val validFrom: String,
    val generation: Int,
)

data class ServiceDay(
    val code: String,
    val label: String,
    val order: Int,
)

data class ScheduleSnapshot(
    val stops: List<StopData>,
    val serviceDays: List<ServiceDay>,
    val calendar: Map<LocalDate, String>,
    val version: ScheduleVersion,
    val lastSuccessfulUpdate: Instant,
    /** Only the Wałbrzych portal uses version-specific route IDs and per-stop downloads. */
    val portalRoutes: Map<String, Int> = emptyMap(),
)

/** A date can activate multiple GTFS service IDs, while MyBus has one day code. */
fun ScheduleSnapshot.activeServiceCodes(date: LocalDate): Set<String> =
    calendar[date]
        ?.split(SERVICE_CODE_SEPARATOR)
        ?.map(String::trim)
        ?.filter(String::isNotEmpty)
        ?.toSet()
        .orEmpty()

const val SERVICE_CODE_SEPARATOR = "|"

data class RealTimeDeparture(
    val departureId: Int,
    val tripId: Int,
    val line: String,
    val direction: String,
    val directionCode: String?,
    val scheduledSeconds: Int,
    val displayValue: String,
    val status: Int,
    val vehicleNumber: Int?,
    /** Raw `n` from GetTimeTableReal; absent, blank and malformed values are zero. */
    val n: Int = 0,
    /** A board prediction has no published scheduled time. Keep its actual date for midnight. */
    val boardTime: java.time.LocalDateTime? = null,
    /** GetTimetableReal.s occurs on both clock and ETA rows. It is not a live flag. */
    val boardSecondsRemaining: Int? = null,
) {
    /** A valid MyBus clock value belongs to one calendar day. */
    val hasInvalidScheduledTime: Boolean
        get() = scheduledSeconds !in 0 until SECONDS_PER_DAY

    /** The server gives an ETA only when it explicitly sends the minutes form. */
    val etaMinutes: Int? = Regex("^\\s*(\\d+)\\s*min\\s*$", RegexOption.IGNORE_CASE)
        .matchEntire(displayValue)?.groupValues?.get(1)?.toIntOrNull()

    /** MyBus uses this literal for a live course that is less than one minute away. */
    val hasSubMinuteEta: Boolean = Regex("^\\s*<\\s*1\\s*min\\s*$", RegexOption.IGNORE_CASE)
        .matches(displayValue)

    val arrivalLabel: String = etaMinutes?.let { "Przyjazd za $it min" }
        ?: "Przyjazd: ${displayValue.trim()}"

    /** A side number can be assigned to a later trip. Only the current trip has a usable deviation. */
    internal fun activeVehicle(vehicles: List<LiveVehicle>): LiveVehicle? =
        vehicles.singleOrNull { vehicle ->
            vehicle.sideNumber == vehicleNumber && vehicle.line == line && departureId > 0 &&
                vehicle.activeCourseId == departureId.toLong() && vehicle.earlyBySeconds != null
        }

    /** Clock rows can already contain the adjustment, so never add the deviation twice. */
    fun stopDetailDepartureLabel(
        serverTime: LocalTime,
        vehicles: List<LiveVehicle> = emptyList(),
        elapsedSeconds: Long = 0,
    ): String {
        val scheduledTime = scheduledTimeOrNull() ?: return "Odjazd: —"
        // A live prediction can exceed 30 minutes or outlast the scheduled clock.
        if (boardTime != null || n != 0) {
            if (hasSubMinuteEta) return "Odjazd za <1 min"
            etaMinutes?.let { return "Odjazd za $it min" }
        }
        if (activeVehicle(vehicles) != null) {
            val remaining = if (boardTime != null) boardSecondsRemaining?.toLong() else secondsUntil(serverTime)
            if (remaining != null && remaining >= 0) {
                val seconds = remaining - elapsedSeconds.coerceAtLeast(0)
                return if (seconds < 60) "Odjazd za <1 min" else "Odjazd za ${seconds / 60} min"
            }
        }
        return "Odjazd: ${boardTime?.format(TIME_FORMAT) ?: displayTimeOrScheduledTime(scheduledTime)}"
    }

    /** The UI uses this only for the explicit live '<1 min' state. */
    fun shouldBlinkSubMinuteEta(clock: LocalTime): Boolean =
        n != 0 && hasSubMinuteEta && secondsUntil(clock) in 1..SUB_MINUTE_BLINK_SECONDS

    private fun secondsUntil(clock: LocalTime): Long {
        val scheduledTime = scheduledTimeOrNull() ?: return Long.MIN_VALUE
        var seconds = Duration.between(clock, scheduledTime).seconds
        if (seconds <= 0 && clock.hour >= 18 && scheduledTime.hour < 6) seconds += SECONDS_PER_DAY
        return seconds
    }

    private fun displayTimeOrScheduledTime(scheduledTime: LocalTime): String =
        displayValue.toLocalTimeOrNull()?.format(TIME_FORMAT)
            ?: scheduledTime.format(TIME_FORMAT)

    fun scheduledTimeOrNull(): LocalTime? =
        scheduledSeconds.takeIf { it in 0 until SECONDS_PER_DAY }
            ?.let { LocalTime.ofSecondOfDay(it.toLong()) }

    private fun String.toLocalTimeOrNull(): LocalTime? = runCatching { LocalTime.parse(trim(), TIME_FORMAT) }.getOrNull()

    private companion object {
        const val SECONDS_PER_DAY = 24 * 60 * 60
        const val SUB_MINUTE_BLINK_SECONDS = 30L
        val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    }
}

data class RealTimeDepartures(
    val serverTime: String,
    val notice: String?,
    val departures: List<RealTimeDeparture>,
    val serviceDayCode: String? = null,
    val fromPortal: Boolean = false,
)

/** Response of GetDepartureInfo; it is available only with a planner-provided nUqTripId. */
data class DepartureInfo(
    val departureId: Int,
    val scheduledSeconds: Int,
    val routeVariantId: Int,
    val line: String,
    val directionCode: String?,
    val direction: String,
    val displayValue: String,
    val vehicleNumber: Int?,
    val positionStatus: String,
    val vehicleName: String,
    val status: Int,
)

/** Coordinates are supplied directly by GetVehicles: x=longitude and y=latitude. */
data class LiveVehicle(
    val vehicleId: Long,
    val sideNumber: Int,
    val line: String,
    val variant: String,
    val directionCode: String,
    val latitude: Double,
    val longitude: Double,
    val predictedLatitude: Double?,
    val predictedLongitude: Double?,
    val destination: String,
    val reportedAt: String,
    /** Current course (`ik`) reported by GetVehicles, if the server supplies it. */
    val activeCourseId: Long? = null,
    /** Next course (`nk`), which must not be treated as the currently active course. */
    val nextCourseId: Long? = null,
    val status: String = "",
    val upcomingStops: List<VehicleStop> = emptyList(),
    /** Positive means ahead, negative means late. Zero is a confirmed on-time report. */
    val earlyBySeconds: Int? = null,
)

/** Other statuses can reuse the same numeric field for a layover or time to the next trip. */
internal fun activeDeviation(status: String, raw: String): Int? =
    raw.trim().toIntOrNull()?.takeIf { status == "1" || status == "2" }

data class VehicleStop(val id: String, val name: String, val seconds: Int)

/** Human destination from GetVehicles `op`, without MyBus' optional via-stops suffix. */
fun LiveVehicle.destinationLabel(): String = destination.trim()
    .split(Regex("\\s+przez\\s+", RegexOption.IGNORE_CASE), limit = 2)
    .firstOrNull()
    .orEmpty()
    .trim()

sealed interface SyncResult {
    data class Downloaded(val snapshot: ScheduleSnapshot) : SyncResult
    data class Current(val snapshot: ScheduleSnapshot) : SyncResult
}
