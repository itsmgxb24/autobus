package pl.ruby.lubiechowlabs.autobus.live

import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Test
import pl.ruby.lubiechowlabs.autobus.data.TransitTime
import pl.ruby.lubiechowlabs.autobus.data.WalbrzychLive

class PortalTrackingTest {
    private val now = LocalDateTime.parse("2026-12-25T20:10")
    private val scheduled = now.plusMinutes(10).atZone(TransitTime.zone).toInstant()
    private val update = DepartureLiveUpdate(
        10, "106", "1 Maja", "2", "SOBIĘCIN", scheduled.toEpochMilli(),
        now.plusMinutes(10).toLocalTime().toSecondOfDay(), portal = true, isolatedSchedule = true,
    )

    private fun row(display: String, seconds: Int, id: Int = 13489) = WalbrzychLive.departures(
        """<Schedules time="20:10"><Stop id="106"><Day type="NS">
        <R nr="  2 " dir="SOBIĘCIN"><S t="$display" m="2" s="$seconds" id="$id" nb="301"/></R>
        </Day></Stop></Schedules>""".toByteArray(), "106", now,
    ).departures.single()

    @Test fun delayedLocalDepartureBindsOnceAndKeepsItsIdentity() {
        val eta = row("11 min", 710)
        assertSame(eta, update.matchingDeparture(listOf(eta)))
        val bound = update.withPrediction(eta)
        assertEquals(13489, bound.tripId)
        val delayed = row("20:50", 2400)
        val other = row("20:20", 600, 42)
        assertSame(delayed, bound.matchingDeparture(listOf(other, delayed)))
        assertNull(bound.matchingDeparture(listOf(other)))
        assertNull(bound.matchingDeparture(listOf(delayed, delayed)))
        assertNull(bound.matchingDeparture(listOf(delayed.copy(line = "18"))))
        assertNull(bound.matchingDeparture(listOf(delayed.copy(boardTime = null))))
        assertNull(bound.matchingDeparture(listOf(delayed.copy(boardTime = now.plusDays(1)))))
    }

    @Test fun noGuessForAmbiguousOrUnrelatedPredictions() {
        val eta = row("11 min", 710)
        assertNull(update.matchingDeparture(listOf(eta, row("12 min", 720, 42))))
        assertNull(update.copy(isolatedSchedule = false).matchingDeparture(listOf(eta)))
        assertNull(update.matchingDeparture(listOf(eta.copy(direction = "INNY"))))
        assertNull(update.matchingDeparture(listOf(row("16 min", 960))))
        assertNull(update.matchingDeparture(listOf(eta.copy(boardTime = now.plusDays(1)))))
        assertNotNull(update.copy(isolatedSchedule = false).matchingDeparture(listOf(row("20:20", 600))))
    }

    @Test fun changedClockControlsBothNotificationAndExpiry() {
        val later = row("20:50", 2400)
        val original = scheduled.plusSeconds(1200)
        val expected = original.plusSeconds(600)
        assertEquals("2 • 20:50", liveUpdatePresentation(update, original, later).statusChip)
        assertFalse(shouldEndTracking(original.plusSeconds(120), original, true, later))
        assertTrue(shouldEndTracking(expected.plusSeconds(61), original, true, later))
        assertEquals(expected.toEpochMilli(), update.withPrediction(later).withPrediction(null).lastPredictionMillis)
        assertFalse(shouldEndTracking(original.plusSeconds(120), expected, true, null))
    }

    @Test fun predictionCrossingMidnightUsesTheFullDate() {
        val before = now.withHour(23).withMinute(59).atZone(TransitTime.zone).toInstant()
        val after = now.plusDays(1).toLocalDate().atTime(0, 2)
        val next = row("3 min", 13920).copy(boardTime = after)
        assertNotNull(update.copy(scheduledAtMillis = before.toEpochMilli()).matchingDeparture(listOf(next)))
        assertFalse(shouldEndTracking(before.plusSeconds(90), before, true, next))
        assertEquals("2 • 00:02", liveUpdatePresentation(update, before, next.copy(displayValue = "00:02")).statusChip)
    }

    @Test fun anExactClockWinsOverNearbyEtaButDuplicateClocksAreAmbiguous() {
        val clock = row("20:20", 600)
        assertSame(clock, update.matchingDeparture(listOf(row("11 min", 710, 123), clock)))
        assertNull(update.matchingDeparture(listOf(clock, row("20:20", 600, 123))))
        assertNull(update.matchingDeparture(listOf(row("20:22", 720))))
    }

    @Test fun myBusUsesTheTimetableClockOnlyBeforeBinding() {
        val local = update.copy(portal = false, isolatedSchedule = false)
        val myBus = row("7 min", 420).copy(boardTime = null, scheduledSeconds = update.scheduledSeconds)
        assertSame(myBus, local.matchingDeparture(listOf(myBus)))
        assertNull(local.withPrediction(myBus).matchingDeparture(listOf(myBus.copy(tripId = 123))))
    }
}
