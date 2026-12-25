package pl.ruby.lubiechowlabs.autobus.data

import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.ruby.lubiechowlabs.autobus.widget.widgetDepartureLabel

class WalbrzychPortalTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun onlyWalbrzychUsesPortal() {
        assertEquals(listOf(10), CityCatalog.cities.filter { it.isWalbrzych }.map { it.id })
    }

    @Test fun automaticSwitchesOnlyOnFailureAndManualDoesNotSwitch() = runBlocking {
        var calls = 0
        val fallback: suspend () -> Int = { ++calls }
        assertEquals(0, WalbrzychApi.AUTO.request({ 0 }, fallback))
        assertEquals(1, WalbrzychApi.AUTO.request({ throw IOException() }, fallback))
        assertEquals(2, WalbrzychApi.MYBUS.request({ error("portal") }, fallback))
        assertTrue(runCatching { WalbrzychApi.PORTAL.request({ throw IOException() }, fallback) }.isFailure)
        assertTrue(runCatching { WalbrzychApi.AUTO.request({ throw CancellationException() }, fallback) }
            .exceptionOrNull() is CancellationException)
        assertEquals(2, calls)
    }

    @Test fun choosesCurrentVersionAndIgnoresFutureFlag() {
        val version = WalbrzychSchedule.version(JSONArray("""[[999,"01.06.2022",true],[388,"01.05.2022",false]]"""))
        assertEquals(388, version.version)
        assertEquals("2022-05-01", version.validFrom)
    }

    @Test fun boardDoesNotConfuseSecondsUntilDepartureWithScheduledClock() {
        val now = LocalDateTime.parse("2026-12-22T23:42:00")
        val xml = """<Schedules time="23:42"><Stop id="106" ds="Info"><Day type="RS">
            <R nr=" 18 " dir="SOBIĘCIN"><S t="26 min" m="2" s="1600" id="2287" nb="348"/></R>
            <R nr="2" dir="KUŹNICE"><S t="00:20" m="3" s="2280" id="2345" nb="0" uw="2026-12-23"/></R>
        </Day></Stop></Schedules>""".toByteArray()
        val data = WalbrzychLive.departures(xml, "106", now)
        val (eta, plan) = data.departures
        assertEquals("Info", data.notice)
        assertEquals("18", eta.line)
        assertEquals(26, eta.etaMinutes)
        assertEquals(348, eta.n)
        assertEquals("Odjazd za 26 min", eta.stopDetailDepartureLabel(now.toLocalTime()))
        assertEquals(now.plusSeconds(1600), eta.boardTime)
        assertEquals("Odjazd: 00:20", plan.stopDetailDepartureLabel(LocalTime.MIDNIGHT))
        assertEquals("Odjazd: 00:20, jutro", widgetDepartureLabel(plan, now, now))
        assertNull(plan.etaMinutes)
        assertEquals(1200, plan.scheduledSeconds)
        assertTrue(runCatching { WalbrzychLive.departures(xml, "1112", now) }.isFailure)
    }

    @Test fun emptyDayIsValidAndPortalFailureFallsBack() = runBlocking {
        val now = LocalDateTime.parse("2026-12-24T11:10:00")
        val empty = """<Schedules time="11:10"><Stop id="1"><Day type="NS"/></Stop></Schedules>"""
        val board = WalbrzychApi.AUTO.request({
            WalbrzychLive.departures(empty.toByteArray(), "1", now)
        }, { error("Empty board is not a failure") })
        assertEquals("NS", board.serviceDayCode)
        assertTrue(board.departures.isEmpty())
        val result = WalbrzychApi.AUTO.request({
            WalbrzychLive.departures("<html>error</html>".toByteArray(), "1", now)
        }, { board })
        assertSame(board, result)
    }

    @Test fun filtersWrongLineDirectionAndSentinelCoordinatesAndUsesCurrentCourse() {
        fun row(x: Double, line: String = " 2 ", dir: String = "T") =
            """<p>[350,350,"$line","c","$dir",2368,6,0,0,$x,50.80933,0,0,-46,"",2,"21:51",2369,"","","","",0,"A","N","KU&amp;#377;NICE"]</p>"""
        val xml = "<VL>${row(-1.0)}${row(16.1, "12")}${row(16.2, dir = "P")}${row(16.3)}</VL>"
        val v = WalbrzychLive.vehicles(xml.toByteArray(), "2", "T", 350).single()
        assertEquals(16.3, v.longitude, 0.00001)
        assertEquals("KUŹNICE", v.destination)
        assertEquals(2368L, v.activeCourseId)
        assertEquals(2369L, v.nextCourseId)
        val popup = """<Schedules id="2368" nr="  2" o="Centrum"><Stop id="435" name="Długa" s="120"/></Schedules>"""
        assertEquals("435", WalbrzychLive.enrich(v, popup.toByteArray()).upcomingStops.single().id)
        assertTrue(WalbrzychLive.enrich(v, popup.replace("2368","2369").toByteArray()).upcomingStops.isEmpty())
    }

    @Test fun operatorDayOverridesWeekdayAndHolidayRule() {
        val calendar = WalbrzychSchedule.calendar(LocalDate.parse("2026-12-22"), "SO")
        assertEquals("SO", calendar[LocalDate.parse("2026-12-22")])
        assertEquals("RS", calendar[LocalDate.parse("2026-12-23")])
        assertEquals("NS", calendar[LocalDate.parse("2026-12-25")])
    }

    @Test fun indexAndStopSurviveRestartFailedUpdateAndSupportOfflineDepartureLookup() = runBlocking {
        val dir = folder.newFolder()
        MockWebServer().use { server ->
            fun reply(text: String) {
                server.enqueue(MockResponse().setHeader("Content-Type","text/html").setBody(text))
            }
            val version = """[[388,"01.12.2020",false]]"""
            reply(version)
            reply("""[[106,"1 Maja","1112",0,16.25,50.76,0,[[0,[17962,"2"]],[],[]]],
                        [107,"Karkonoska","1113",0,16.24,50.77,0,[[],[],[]]]]""")
            reply("""[[17962,"2"],[]]""")
            reply("""[[[106,"1 Maja","1112",16.25,50.76],[107,"Karkonoska","1113",16.24,50.77]],
                       [[0,0,1,[16.245,50.765]]],[],[[134022,0,1,"Centrum","","",[[0,1],[0]],0]]]""")
            reply("""[1317,"RS",[[17962,134022,1,"Centrum","","",0,1]],
                       [["RS","Roboczy",1,0,[[134022,1125629,"259",[],7,[],0]]]],$version]""")
            val client = WalbrzychClient(server.url("/Home/"))
            val portal = WalbrzychPortal(dir,client)
            val index = (portal.synchronize() as SyncResult.Downloaded).snapshot
            val stop = index.stops.first()
            assertEquals("1112",stop.publicNumber)
            assertEquals(50.76,stop.latitude,0.00001)
            assertEquals(listOf("106","107"),stop.timetables.single().routeStopIds)
            assertEquals(3,stop.timetables.single().routePoints.size)
            val detail = portal.forStops(index,setOf("106"))
            val table = detail.stops.first().timetables.single()
            assertEquals(listOf("04:19"),table.times)
            assertEquals(listOf(1125629L),table.plannedTripIds)
            assertEquals("/Home/GetTimetableInformation", server.takeRequest().path)
            assertEquals("/Home/GetMapBusStopList?ttId=388",server.takeRequest().path)
            assertEquals("/Home/GetRouteList?ttId=388",server.takeRequest().path)
            assertEquals("/Home/GetTracks?routeId=17962&ttId=388",server.takeRequest().path)
            assertEquals("/Home/GetBusStopTimeTable?busStopId=106&routeId=17962&ttId=388",server.takeRequest().path)
            reply(version)
            assertTrue(portal.synchronize() is SyncResult.Current)
            reply("""[[389,"02.12.2020",false]]""")
            reply("<html>error</html>")
            assertTrue(runCatching { portal.synchronize() }.isFailure)
            val restarted = WalbrzychPortal(dir,client)
            assertEquals(index,restarted.cached())
            assertEquals(detail,restarted.forStops(restarted.cached()!!,setOf("106")))
            val progress = mutableListOf<Int>()
            restarted.downloadAll(index) { done, _ -> progress += done }
            assertEquals(listOf(0, 1), progress)
            assertEquals(8,server.requestCount)
        }
    }

    @Test fun boardDirectionsRequireOneExactClockAndNeverAnEta() {
        val now = LocalDateTime.parse("2026-12-22T22:29")
        val xml = """<Schedules time="22:29"><Stop id="106"><Day type="RS">
            <R nr="2" dir="STARY LESIENIEC przez Kuźnice"><S t="22:50" m="3" s="1260" id="2165" nb="0"/></R>
            <R nr="18" dir="Inny"><S t="21 min" m="2" s="1260" id="2222" nb="201"/></R>
        </Day></Stop></Schedules>"""
        val board = WalbrzychLive.departures(xml.toByteArray(), "106", now)
        val time = now.plusMinutes(21)
        assertEquals("STARY LESIENIEC przez Kuźnice", board.scheduledDirection("2", time))
        assertNull(board.scheduledDirection("18", time))
        assertNull(board.scheduledDirection("2", time.plusDays(1)))
        assertNull(board.copy(departures = board.departures + board.departures).scheduledDirection("2", time))
    }

    @Test fun mapOnlyStopsDoNotCountAsBoardingStops() {
        val data = org.json.JSONObject("""{"version":388,"from":"2026-12-01","updated":1,
            "lines":[[17966,"8"]],"stops":[
                [359,"Husarska","1707",0,16.2,50.8,0,[[0,[17966,"8"]]],"A",0,0],
                [360,"Centrum","1708",0,16.3,50.7,0,[[0,[17966,"8"]]],"A",0,1]],
            "tracks":{"17966":[[[359],[360]],[],[],[[1,0,1,"Centrum","","",[[0,1],[]],0]]]}}""")
        val stops = WalbrzychSchedule.index(data).stops
        assertEquals(listOf("360"), filterStopsForDisplay(stops, false).map { it.id })
        assertEquals(2, filterStopsForDisplay(stops, true).size)
        assertEquals(listOf("359","360"), stops.last().timetables.single().routeStopIds)
    }

    @Test fun onlyTripRouteIsCachedAndUsedOffline() = runBlocking {
        val dir = folder.newFolder()
        MockWebServer().use { server ->
            val route = """[830,[[0,259],[1,260]],[[[106,"A","1112",16.2,50.7],[107,"B","1113",16.3,50.8]],
                [[0,0,1,[16.25,50.75]],[0,1,1,[]]]],[]]"""
            val stops = listOf("106","107").map { StopData(it, it, 50.7, 16.2, emptyList()) }
            val snapshot = ScheduleSnapshot(stops, emptyList(), emptyMap(), ScheduleVersion(388,"2026-12-01",0),
                java.time.Instant.EPOCH, mapOf("2" to 17962))
            val table = TimetableData("2","B",DayType.WORKING,listOf("04:19"),plannedTripIds=listOf(1125629L))
            server.enqueue(MockResponse().setBody(route))
            val client = WalbrzychClient(server.url("/Home/"))
            val result = WalbrzychPortal(dir, client).tripRoute(snapshot, "106", table)
            assertEquals(listOf("106","107"), result.routeStopIds)
            assertEquals(3, result.routePoints.size)
            assertEquals(result, WalbrzychPortal(dir, client).tripRoute(snapshot, "106", table))
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun cleanupKeepsCurrentPreviousAndUnrelatedFiles() {
        val dir = folder.newFolder()
        val names = listOf("386/1.gz", "trips/386/4.gz", "day-386.gz", "empty-lines-386.gz",
            "387/1.gz", "trips/388/5.gz", "day-388.gz", "empty-lines-387.gz", "index.gz", "notes/1.gz")
        val files = names.map { dir.resolve(it).apply { requireNotNull(parentFile).mkdirs(); writeText("data") } }
        prunePortalCache(dir, setOf(387, 388))
        assertTrue(files.take(4).none { it.exists() })
        assertTrue(files.drop(4).all { it.isFile })
    }
}
