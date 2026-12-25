package pl.ruby.lubiechowlabs.autobus.data

import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.*
import org.junit.Test

class VehicleDeviationTest {
    private val clock = LocalTime.of(21, 28)
    private fun board(display: String = "22:09", seconds: Int = 2453) = WalbrzychLive.departures(
        """<Schedules time="21:28"><Stop id="740"><Day type="RS">
           <R nr="  2" dir="Traugutta"><S t="$display" m="3" s="$seconds" id="2456" nb="309" veh="T"/></R>
           </Day></Stop></Schedules>""".toByteArray(), "740", LocalDateTime.parse("2026-12-23T21:28:30")
    ).departures.single()

    private fun vehicle(deviation: String = "-23", state: Int = 2) = WalbrzychLive.vehicles(
        """<VL><p>[309,309,"  2  ","E","T",2456,6,660,0,16.29494,50.80941,16.29494,50.80941,$deviation,
           "-00:00:23",$state,"21:21",2457,"22:12","PRZ","-","R",0,"A","","Traugutta"]</p></VL>""".toByteArray(),
        "2", "", null
    ).single()

    @Test fun liveClockUsesAlreadyCorrectedDurationAndNotASecondAdjustment() {
        val d = board()
        val bus = vehicle()
        assertEquals(-23, bus.earlyBySeconds)
        assertEquals("Odjazd: 22:09", d.stopDetailDepartureLabel(clock))
        assertEquals("Odjazd za 40 min", d.stopDetailDepartureLabel(clock, listOf(bus)))
        assertEquals("Odjazd za 39 min", d.stopDetailDepartureLabel(clock, listOf(bus), 54))
        assertEquals("Odjazd za 40 min", d.stopDetailDepartureLabel(clock, listOf(vehicle("0"))))
        assertEquals("Odjazd za 40 min", d.stopDetailDepartureLabel(clock, listOf(vehicle("71", 1))))
    }

    @Test fun sideNumberAloneDoesNotProveTheCourseIsActive() {
        val bus = vehicle()
        val d = board()
        for (wrong in listOf(
            bus.copy(activeCourseId = 2455, nextCourseId = 2456),
            bus.copy(line = "18"), bus.copy(sideNumber = 310),
            vehicle("585", 6), vehicle("null"), vehicle("0", 3)
        )) assertEquals("Odjazd: 22:09", d.stopDetailDepartureLabel(clock, listOf(wrong)))
        assertEquals("Odjazd: 22:09", d.stopDetailDepartureLabel(clock, listOf(bus, bus)))
    }

    @Test fun explicitForecastIsNotRecalculated() {
        assertEquals("Odjazd za 5 min", board("5 min", 306).stopDetailDepartureLabel(clock, listOf(vehicle())))
        assertEquals("Odjazd za <1 min", board("21:29", 55).stopDetailDepartureLabel(clock, listOf(vehicle())))
    }

    @Test fun myBusMatchesTheCurrentCourseAndNotTheNextOne() {
        val xml = """<Departures time="21:29"><D i="1785" di="787410" n="742" t="78439" r="26"
            d="WINIARY" m="3" v="21:47"/></Departures>"""
        val departure = MyBusXmlParser.parseRealTimeDepartures(xml.toByteArray()).departures.single()
        val buses = MyBusXmlParser.parseVehicles(
            """<VL><V id="742" nb="742" nr="26" ik="1785" nk="1786" x="19.75" y="52.53" o="-19" s="1"/></VL>""".toByteArray()
        )
        val server = LocalTime.of(21, 29)
        assertEquals(-19, buses.single().earlyBySeconds)
        assertEquals("Odjazd za 18 min", departure.stopDetailDepartureLabel(server, buses))
        assertEquals("Odjazd: 21:47", departure.copy(departureId = 1786).stopDetailDepartureLabel(server, buses))
    }
}
