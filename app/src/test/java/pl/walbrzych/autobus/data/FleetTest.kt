package pl.ruby.lubiechowlabs.autobus.data

import org.junit.Assert.*
import org.junit.Test

class FleetTest {
    private val current = """{"status":"inOperation","isArchived":false,"model":"Solaris",
        "productionYear":2024,"hasAC":true,"hasUSB":false,"hasWiFi":null}"""

    @Test fun resolvesActiveVehiclePreservingDisplayNumberAndNullableEquipment() {
        val history = current.replace("false", "true")
        val pending = current.replace("inOperation", "notClearedForService")
        val fleet = parseFleet("""{"ŚKA":{"4":[$history]},"MZUK":{"04":[$current],"23":[$pending]}}""")
        assertEquals(setOf(4), fleet.keys)
        val bus = fleet.getValue(4)
        assertEquals("04", bus.number)
        assertEquals("MZUK", bus.operatorName)
        assertEquals(2024, bus.year)
        assertEquals(true, bus.ac)
        assertEquals(false, bus.usb)
        assertNull(bus.wifi)
    }

    @Test fun skipsAmbiguousNumbers() {
        val fleet = parseFleet("""{"A":{"1":[$current]},"B":{"01":[$current],"2":[$current]}}""")
        assertEquals(setOf(2), fleet.keys)
    }
}
