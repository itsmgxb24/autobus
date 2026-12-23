package pl.ruby.lubiechowlabs.autobus.data

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import org.json.JSONArray
import org.json.JSONObject

internal fun JSONArray.rows() = List(length()) { getJSONArray(it) }

internal data class PortalTimetable(val today: String, val days: List<ServiceDay>, val tables: List<TimetableData>)

/** The map, tracks and stop timetable use three different positional formats. */
internal object WalbrzychSchedule {
    fun version(json: JSONArray): ScheduleVersion {
        val today = TransitTime.now().toLocalDate()
        val (id, from) = json.rows().filterNot { it.getBoolean(2) }.map {
            it.getInt(0) to LocalDate.parse(it.getString(1), DateTimeFormatter.ofPattern("dd.MM.uuuu"))
        }.filter { it.first > 0 && it.second <= today }.maxByOrNull { it.second }
            ?: error("Portal nie udostępnia bieżącej wersji rozkładu.")
        return ScheduleVersion(id, from.toString(), 0)
    }

    private fun routes(groups: List<JSONArray>): Map<String, Int> = buildMap {
        for (pairs in groups) {
            require(pairs.length() % 2 == 0)
            for (i in 0 until pairs.length() step 2) {
                val line = pairs.getString(i + 1).trim()
                val id = pairs.getInt(i)
                require(line.isNotEmpty() && id > 0)
                val previous = put(line, id)
                require(previous == null || previous == id)
            }
        }
    }

    fun routeList(json: JSONArray) = routes(json.rows()).also { require(it.isNotEmpty()) }

    fun index(data: JSONObject): ScheduleSnapshot {
        val version = ScheduleVersion(data.getInt("version"), data.getString("from"), 0)
        val lines = routeList(data.getJSONArray("lines"))
        val tracks = data.getJSONObject("tracks")
        val variants = lines.mapValues { (line, id) -> variants(line, tracks.getJSONArray(id.toString())) }
        val stops = data.getJSONArray("stops").rows().map { row ->
            val groups = row.getJSONArray(7).rows().filter { it.length() > 0 }.map { it.getJSONArray(1) }
            val id = row.getInt(0).also { require(it > 0) }.toString()
            // The last flag is zero for map-only points, even if a line is listed.
            // Older responses without the flag still use the line groups.
            val tables = if (row.optInt(10, 1) == 0) emptyList() else routes(groups).flatMap { (line, routeId) ->
                require(lines[line] == routeId)
                variants.getValue(line).filter { id in it.routeStopIds }.ifEmpty {
                    // GetTracks lists principal variants only. Keep other boarding stops searchable.
                    listOf(TimetableData(line, "", DayType.WORKING, emptyList()))
                }
            }
            StopData(id, row.getString(1).trim(), row.getDouble(5), row.getDouble(4), tables,
                row.optString(2).trim().takeIf { it.isNotBlank() }).also {
                require(it.name.isNotEmpty() && it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0)
            }
        }
        val ids = stops.map { it.id }.toSet()
        require(stops.isNotEmpty() && ids.size == stops.size)
        require(stops.flatMap { it.timetables }.map { it.line }.toSet() == lines.keys)
        ScheduleIntegrityRules.requireKnownRouteStops(variants.values.flatten().flatMap { it.routeStopIds }, ids)
        return ScheduleSnapshot(stops, emptyList(), emptyMap(), version, Instant.ofEpochMilli(data.getLong("updated")), lines)
    }

    private fun variants(line: String, data: JSONArray): List<TimetableData> {
        val stops = data.getJSONArray(0).rows()
        val segments = data.getJSONArray(1).rows()
        return data.getJSONArray(3).rows().map { row ->
            val order = row.getJSONArray(6).getJSONArray(0)
            val links = row.getJSONArray(6).getJSONArray(1)
            val ids = List(order.length()) { stops[order.getInt(it)].getInt(0).toString() }
            require(ids.isNotEmpty() && (links.length() == 0 || links.length() == ids.size - 1))
            val points = geometry(stops, segments, List(order.length(), order::getInt), List(links.length(), links::getInt))
            TimetableData(line, row.getString(3).trim(), DayType.WORKING, emptyList(),
                variant = "${row.getInt(0)}_${row.getInt(7)}", directionCode = direction(row.getInt(2)),
                routeStopIds = ids, routePoints = points)
        }.also { require(it.isNotEmpty()) }
    }

    private fun geometry(stops: List<JSONArray>, segments: List<JSONArray>, order: List<Int>, links: List<Int>): List<RoutePoint> {
        val points = buildList {
            for (i in 0 until links.size) {
                val segment = segments[links[i]]
                require(segment.getInt(1) == order[i] && segment.getInt(2) == order[i + 1])
                val start = stops[segment.getInt(1)]
                add(RoutePoint(start.getDouble(4), start.getDouble(3)))
                val coords = segment.getJSONArray(3)
                for (j in 0 until coords.length() step 2) add(RoutePoint(coords.getDouble(j + 1), coords.getDouble(j)))
                val end = stops[segment.getInt(2)]
                add(RoutePoint(end.getDouble(4), end.getDouble(3)))
            }
        }
        require(points.all { it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0 })
        return points
    }

    /** The line map only contains principal variants. A scheduled trip supplies the rest. */
    fun tripRoute(trip: JSONArray, table: TimetableData, stopId: String): TimetableData {
        val stops = trip.getJSONArray(2).getJSONArray(0).rows()
        val order = trip.getJSONArray(1).rows().map { it.getInt(0) }
        val ids = order.map { stops[it].getInt(0).toString() }
        require(stopId in ids)
        val segments = trip.getJSONArray(2).optJSONArray(1)?.rows().orEmpty()
        // The last segment may point to itself. Do not invent missing road geometry.
        val points = if (segments.size < order.size - 1) emptyList()
            else geometry(stops, segments, order, (0 until order.lastIndex).toList())
        return table.copy(routeStopIds = ids, routePoints = points)
    }

    private fun direction(code: Int) = when (code) {
        1 -> "T"
        2 -> "P"
        else -> ""
    }

    fun timetable(data: JSONArray, line: String, routeId: Int, version: Int, stop: StopData): PortalTimetable {
        require(data.getJSONArray(4).rows().any { it.getInt(0) == version })
        val directions = data.getJSONArray(2).rows().associateBy {
            require(it.getInt(0) == routeId)
            it.getInt(1) to it.getInt(6)
        }
        val days = mutableListOf<ServiceDay>()
        val tables = data.getJSONArray(3).rows().flatMap { day ->
            val code = day.getString(0).trim()
            val label = day.getString(1)
            days += ServiceDay(code, label, day.getInt(2))
            day.getJSONArray(4).rows().groupBy { it.getInt(0) to it.getInt(6) }.map { (key, rows) ->
                val dir = directions.getValue(key)
                val variant = "${key.first}_${key.second}"
                val route = stop.timetables.firstOrNull { it.line == line && it.variant == variant }
                val trips = rows.sortedBy { it.getInt(2) }
                val minutes = trips.map { it.getInt(2).also { m -> require(m in 0 until 2880) } }
                TimetableData(line, dir.getString(3).trim(), ScheduleTableMapper.legacyDayType(code),
                    minutes.map { "%02d:%02d".format(java.util.Locale.ROOT, it / 60, it % 60) }, code, label,
                    variant, direction(dir.getInt(7)), route?.routeStopIds.orEmpty(), trips.first().getInt(4),
                    departureSeconds = minutes.map { it * 60 }, plannedTripIds = trips.map { it.getLong(1) })
            }
        }
        return PortalTimetable(data.getString(1).trim(), days, tables)
    }

    /** [1] is the operator's current day code. The portal does not publish a dated calendar. */
    fun calendar(today: LocalDate, actual: String): Map<LocalDate, String> =
        (-1L..7L).associate { offset ->
            val date = today.plusDays(offset)
            date to when {
                offset == 0L && actual.isNotBlank() -> actual
                date.dayOfWeek == DayOfWeek.SUNDAY || isHoliday(date) -> "NS"
                date.dayOfWeek == DayOfWeek.SATURDAY -> "SO"
                else -> "RS"
            }
        }

    private fun isHoliday(date: LocalDate): Boolean {
        if (date.monthValue * 100 + date.dayOfMonth in setOf(101, 106, 501, 503, 815, 1101, 1111, 1224, 1225, 1226)) return true
        // Gregorian Easter (Meeus), Easter Monday and Corpus Christi.
        val year = date.year
        val a = year % 19
        val b = year / 100
        val c = year % 100
        val h = (19 * a + b - b / 4 - (b - (b + 8) / 25 + 1) / 3 + 15) % 30
        val l = (32 + 2 * (b % 4) + 2 * (c / 4) - h - c % 4) % 7
        val n = h + l - 7 * ((a + 11 * h + 22 * l) / 451) + 114
        val easter = LocalDate.of(year, n / 31, n % 31 + 1)
        return date == easter.plusDays(1) || date == easter.plusDays(60)
    }
}
