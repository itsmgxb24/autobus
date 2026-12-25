package pl.ruby.lubiechowlabs.autobus.data

/**
 * Chooses a single vehicle for a real-time departure without mistaking the
 * server's next-course field (`nk`) for an active course.
 */
fun selectVehicleForDeparture(
    vehicles: List<LiveVehicle>,
    sideNumber: Int,
    departureId: Int?,
    line: String? = null,
): LiveVehicle? {
    val matches = vehicles.filter {
        it.sideNumber == sideNumber && (line == null || it.line == line)
    }
    val course = departureId?.takeIf { it > 0 }?.toLong()
    if (course != null) {
        val active = matches.filter { it.activeCourseId == course }
        if (active.isNotEmpty()) return active.singleOrNull()?.takeIf(LiveVehicle::hasUsablePosition)
    }
    return matches.singleOrNull()?.takeIf {
        it.hasUsablePosition() && (course == null ||
            ((it.activeCourseId ?: 0) <= 0 && it.nextCourseId != course))
    }
}

/** CNR's short variant code is not a GetTracks ID. Compare the remaining stops
 * with known routes and skip shared tails where the variant cannot be identified. */
internal fun LiveVehicle.servesVariant(
    selected: TimetableData,
    variants: List<TimetableData>,
    portal: Boolean,
): Boolean {
    if (!hasUsablePosition() || line != selected.line || directionCode != selected.directionCode) return false
    val options = variants.filter { it.line == line && it.directionCode == directionCode }
    if (!portal) {
        if (variant != selected.variant) return false
        val matching = options.filter { it.variant == variant }
        return matching.size == 1 || (destination.isNotBlank() &&
            matching.singleOrNull { it.direction.equals(destination, true) } == selected)
    }
    val remaining = upcomingStops.map { it.id }
    if (remaining.isEmpty()) return false
    return options.singleOrNull {
        it.routeStopIds.takeLast(remaining.size) == remaining
    } == selected
}

/** Latitude is y and longitude is x in GetVehicles. */
fun LiveVehicle.hasUsablePosition(): Boolean =
    latitude in -90.0..90.0 &&
        longitude in -180.0..180.0 &&
        !(latitude == 0.0 && longitude == 0.0)

internal fun List<TimetableData>.matchingRoute(selected: TimetableData): TimetableData? =
    singleOrNull {
        selected.routeStopIds.size >= 2 && it.line == selected.line && it.routeStopIds == selected.routeStopIds
    }
