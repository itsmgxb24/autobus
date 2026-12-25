package pl.ruby.lubiechowlabs.autobus.data

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import org.json.JSONArray
import org.w3c.dom.Element

internal object WalbrzychLive {
    private fun root(xml: ByteArray, name: String): Element {
        require(!xml.toString(Charsets.UTF_8).contains("<!DOCTYPE", ignoreCase = true))
        return MyBusXmlParser.document(xml).documentElement.also { require(it.tagName == name) }
    }

    private fun Element.children(name: String) = (0 until childNodes.length)
        .mapNotNull { childNodes.item(it) as? Element }.filter { it.tagName == name }

    private fun Element.value(name: String) = getAttribute(name).trim()
    private val clock = java.time.format.DateTimeFormatter.ofPattern("H:mm", java.util.Locale.ROOT)
    private val eta = Regex("""(?:<\s*)?\d+\s*min""", RegexOption.IGNORE_CASE)

    fun departures(xml: ByteArray, stopId: String, now: LocalDateTime): RealTimeDepartures {
        val root = root(xml, "Schedules")
        val server = LocalTime.parse(root.value("time"))
        val time = (-1L..1L).map { now.toLocalDate().plusDays(it).atTime(server) }
            .minBy { kotlin.math.abs(ChronoUnit.SECONDS.between(now, it)) }
        val stop = root.children("Stop").single { it.value("id") == stopId }
        val days = stop.children("Day")
        require(days.isNotEmpty())
        val rows = days.flatMap { it.children("R") }.flatMap { route ->
            route.children("S").map { row ->
                val line = route.value("nr").also { require(it.isNotBlank()) }
                val id = row.value("id").toInt()
                val number = row.value("nb").toIntOrNull()?.takeIf { it > 0 }
                val display = row.value("t")
                // s is a duration even when t is an absolute clock. Never use s as seconds since midnight.
                val seconds = row.value("s").toLongOrNull()?.takeIf { it in -86400..172800 }
                val predicted = if (eta.matches(display)) {
                    time.plusSeconds(seconds ?: (Regex("""\d+""").find(display)!!.value.toLong() * 60))
                } else {
                    val scheduled = LocalTime.parse(display, clock)
                    val date = runCatching { LocalDate.parse(row.value("uw")) }.getOrNull()
                    if (date != null) date.atTime(scheduled)
                    else {
                        val target = time.plusSeconds(seconds ?: 0)
                        (-1L..1L).map { time.toLocalDate().plusDays(it).atTime(scheduled) }
                            .minBy { kotlin.math.abs(ChronoUnit.SECONDS.between(target, it)) }
                    }
                }
                RealTimeDeparture(id, id, line, route.value("dir"), null,
                    predicted.toLocalTime().toSecondOfDay(), display, row.value("m").toInt(),
                    number, number ?: 0, boardTime = predicted,
                    boardSecondsRemaining = seconds?.toInt())
            }
        }
        return RealTimeDepartures(server.toString(), stop.value("ds").ifBlank { null }, rows,
            days.first().value("type").takeIf { it.isNotBlank() }, fromPortal = true)
    }

    fun vehicles(xml: ByteArray, line: String, direction: String, number: Int?): List<LiveVehicle> =
        root(xml, "VL").children("p").mapNotNull { node ->
            val fields = JSONArray(node.textContent.trim())
            val latitude = fields.getDouble(10)
            val longitude = fields.getDouble(9)
            val side = fields.getInt(1)
            val route = fields.optString(2).trim()
            val code = fields.optString(4).trim()
            if (latitude == 0.0 || latitude == -1.0 || longitude == 0.0 || longitude == -1.0 ||
                latitude !in -90.0..90.0 || longitude !in -180.0..180.0 ||
                (number != null && number != side) || route != line ||
                (direction.isNotBlank() && code != direction)) return@mapNotNull null
            LiveVehicle(
                vehicleId = fields.getLong(0), sideNumber = side, line = route,
                variant = fields.optString(3).trim(), directionCode = code,
                latitude = latitude, longitude = longitude, predictedLatitude = null, predictedLongitude = null,
                destination = Regex("&#(\\d+);").replace(fields.optString(25).trim()) {
                    it.groupValues[1].toIntOrNull()?.takeIf { n -> n in 1..65535 }?.toChar()?.toString() ?: it.value
                },
                reportedAt = "", activeCourseId = fields.optLong(5).takeIf { it > 0 },
                nextCourseId = fields.optLong(17).takeIf { it > 0 }, status = fields.optString(15),
                earlyBySeconds = activeDeviation(fields.optString(15), fields.optString(13)),
            )
        }

    fun enrich(vehicle: LiveVehicle, xml: ByteArray): LiveVehicle {
        val data = root(xml, "Schedules")
        if (data.value("id").toLongOrNull() != vehicle.activeCourseId || data.value("nr") != vehicle.line) return vehicle
        return vehicle.copy(destination = data.value("o").ifBlank { vehicle.destination },
            upcomingStops = data.children("Stop").mapNotNull {
                val seconds = it.value("s").toIntOrNull()?.takeIf { s -> s >= 0 } ?: return@mapNotNull null
                VehicleStop(it.value("id"), it.value("name"), seconds)
            })
    }
}

/**
 * A board clock without a vehicle can clarify the destination of a scheduled departure.
 * Never equate ETA, vehicle number or live course ID with a timetable trip.
 */
internal fun RealTimeDepartures.scheduledDirection(line: String, at: LocalDateTime): String? =
    departures.singleOrNull { it.line == line && it.boardTime == at }
        ?.takeIf { it.vehicleNumber == null && !it.hasSubMinuteEta && it.etaMinutes == null }
        ?.direction?.takeIf { it.isNotBlank() }
