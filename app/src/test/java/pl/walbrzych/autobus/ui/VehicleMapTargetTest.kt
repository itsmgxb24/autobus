package pl.ruby.lubiechowlabs.autobus.ui

import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import pl.ruby.lubiechowlabs.autobus.data.MyBusXmlParser
import pl.ruby.lubiechowlabs.autobus.data.WalbrzychLive

class VehicleMapTargetTest {
    @Test fun portalClockCanHaveAVehicleAndMinutesCanLackOne() {
        val xml = """<Schedules time="13:57"><Stop id="106"><Day type="RS">
            <R nr="EX" dir="SOBIĘCIN"><S t="14:35" m="3" s="2279" id="3044" nb="412"/></R>
            <R nr="2" dir="CENTRUM"><S t="5 min" m="2" s="304" id="2044" nb="0"/></R>
        </Day></Stop></Schedules>"""
        val now = LocalDateTime.parse("2026-12-23T13:57")
        val (clock, minutes) = WalbrzychLive.departures(xml.toByteArray(), "106", now).departures
        assertEquals("Odjazd: 14:35", clock.stopDetailDepartureLabel(now.toLocalTime()))
        assertEquals(VehicleMapTarget(412, 3044, "106", "EX", portal = true), clock.vehicleMapTarget("106"))
        assertEquals("Odjazd za 5 min", minutes.stopDetailDepartureLabel(now.toLocalTime()))
        assertNull(minutes.vehicleMapTarget("106"))
    }

    @Test fun myBusVehicleRemainsAvailableAtThirtyMinuteBoundary() {
        val xml = """<Departures time="12:00">
            <D i="10" di="15" t="45000" r="4" d="Centrum" n="23" m="1" v="28 min"/>
            <D i="11" t="43800" r="4" d="Centrum" n="0" m="1" v="9 min"/>
            <D i="12" t="43800" r="4" d="Centrum" m="1" v="9 min"/>
        </Departures>"""
        val (clock, unassigned, missing) = MyBusXmlParser.parseRealTimeDepartures(xml.toByteArray()).departures
        assertEquals("Odjazd za 28 min", clock.stopDetailDepartureLabel(LocalTime.NOON))
        assertEquals(VehicleMapTarget(23, 10, "7", "4"), clock.vehicleMapTarget("7"))
        assertEquals("Odjazd: 12:10", unassigned.stopDetailDepartureLabel(LocalTime.NOON))
        assertNull(unassigned.vehicleMapTarget("7"))
        assertNull(missing.vehicleMapTarget("7"))
    }
}
