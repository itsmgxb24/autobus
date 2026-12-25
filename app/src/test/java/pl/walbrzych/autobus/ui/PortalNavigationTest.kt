package pl.ruby.lubiechowlabs.autobus.ui

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.*
import org.junit.Test
import pl.ruby.lubiechowlabs.autobus.data.DayType
import pl.ruby.lubiechowlabs.autobus.data.StopData
import pl.ruby.lubiechowlabs.autobus.data.ScheduleSnapshot
import pl.ruby.lubiechowlabs.autobus.data.ScheduleVersion
import pl.ruby.lubiechowlabs.autobus.data.TimetableData

class PortalNavigationTest {
    private val first = TimetableData("2", "Piaskowa Góra", DayType.WORKING, emptyList(), variant = "134029_0")
    private val expected = first.copy(variant = "134030_0", direction = "Boguszów-Gorce przez Galerię Victoria")

    @Test fun portalUsesVariantIdEvenWhenNamesDiffer() {
        val picked = expected.copy(direction = "Boguszów-Gorce ul.Traugutta")
        val list = listOf(first, expected)
        assertSame(expected, list.findLineVariant(picked.variantKey(), portal = true))
        assertNull(list.findLineVariant(picked.copy(variant = "134022_0").variantKey(), portal = true))
    }

    @Test fun myBusRequiresTheFullDirectionKey() {
        val other = expected.copy(directionCode = "P")
        val list = listOf(other, expected)
        assertSame(expected, list.findLineVariant(expected.variantKey(), portal = false))
        assertNull(list.findLineVariant(expected.copy(direction = "Inny").variantKey(), portal = false))
    }

    @Test fun errorsDoNotLeakNetworkDetails() {
        val dns = UnknownHostException("Unable to resolve host private.example")
        assertTrue(IOException("HTTP", dns).passengerMessage("Błąd").startsWith("Brak połączenia"))
        assertTrue(SocketTimeoutException().passengerMessage("Błąd").contains("na czas"))
        assertEquals("Błąd", IllegalArgumentException("Unexpected token").passengerMessage("Błąd"))
    }

    @Test fun fallbackUsesItsOwnStopListEvenForFullscreenVariants() = kotlinx.coroutines.runBlocking {
        val stop = StopData("106", "A", 50.7, 16.3, listOf(first))
        val snapshot = ScheduleSnapshot(
            listOf(stop, stop.copy(id = "107", timetables = listOf(expected))), emptyList(), emptyMap(),
            ScheduleVersion(1, "", 1), java.time.Instant.EPOCH,
        )
        val resolved = resolveVariant(snapshot, stop.id, "2", expected.variantKey()) { error("portal") }
        assertSame(expected, resolved.table)
        assertSame(snapshot, resolved.fallback)
        val portal = snapshot.copy(portalRoutes = mapOf("2" to 12))
        val minor = resolveVariant(portal, stop.id, "2", first.variantKey()) { it.copy(routeStopIds = listOf("106")) }
        assertNull(minor.fallback)
        assertEquals(listOf("106"), minor.table.routeStopIds)
    }
}
