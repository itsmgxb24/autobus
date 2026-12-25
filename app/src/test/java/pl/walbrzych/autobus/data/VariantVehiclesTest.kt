package pl.ruby.lubiechowlabs.autobus.data

import org.junit.Assert.*
import org.junit.Test

class VariantVehiclesTest {
    private val first = TimetableData("2", "Centrum", DayType.WORKING, emptyList(),
        variant = "a", directionCode = "T", routeStopIds = listOf("1", "2", "4", "5"))
    private val other = first.copy(variant = "b", routeStopIds = listOf("1", "3", "4", "5"))
    private val variants = listOf(first, other)
    private val vehicle = LiveVehicle(1, 312, "2", "a", "T", 50.7, 16.2, null, null, "Centrum", "")

    @Test fun sameLineAndDirectionDoNotProveVariant() {
        assertTrue(vehicle.servesVariant(first, variants, false))
        assertFalse(vehicle.servesVariant(other, variants, false))
        assertFalse(vehicle.copy(line = "18").servesVariant(first, variants, false))
        assertFalse(vehicle.copy(directionCode = "P").servesVariant(first, variants, false))
    }

    @Test fun portalRequiresAUniqueRemainingRoute() {
        val active = vehicle.copy(upcomingStops = listOf("3", "4", "5").map { VehicleStop(it, "", 60) })
        assertTrue(active.servesVariant(other, variants, true))
        assertFalse(active.servesVariant(first, variants, true))
        assertFalse(active.copy(upcomingStops = active.upcomingStops.drop(1)).servesVariant(other, variants, true))
        assertFalse(vehicle.servesVariant(first, variants, true))
    }

    @Test fun fallbackRequiresTheSameOrderedRouteAcrossSources() {
        val portal = first.copy(variant = "134043_0", direction = "Inna nazwa")
        assertSame(first, variants.matchingRoute(portal))
        assertNull(variants.matchingRoute(portal.copy(routeStopIds = first.routeStopIds.reversed())))
        assertNull((variants + first.copy(variant = "c")).matchingRoute(portal))
        assertNull(variants.matchingRoute(portal.copy(routeStopIds = emptyList())))
    }
}
