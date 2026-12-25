package pl.ruby.lubiechowlabs.autobus.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

internal data class FleetVehicle(
    val number: String, val operatorName: String, val model: String, val plate: String?,
    val year: Int?, val drive: String?, val ac: Boolean?, val usb: Boolean?, val wifi: Boolean?,
)

internal fun parseFleet(json: String): Map<Int, FleetVehicle> {
    val root = JSONObject(json)
    val entries = mutableListOf<FleetVehicle>()
    for (operator in root.keys()) {
        val vehicles = root.getJSONObject(operator)
        for (number in vehicles.keys()) {
            if ((number.toIntOrNull() ?: 0) <= 0) continue
            val history = vehicles.getJSONArray(number)
            for (index in 0 until history.length()) {
                val row = history.getJSONObject(index)
                if (row.opt("isArchived") != false || row.optString("status") != "inOperation") continue
                entries.add(FleetVehicle(
                    number, operator, row.getString("model"), row.opt("licensePlate") as? String,
                    (row.opt("productionYear") as? Number)?.toInt(), row.opt("driveType") as? String,
                    row.opt("hasAC") as? Boolean, row.opt("hasUSB") as? Boolean, row.opt("hasWiFi") as? Boolean,
                ))
            }
        }
    }
    if (entries.isEmpty()) throw JSONException("Brak aktywnych pojazdów")
    // Match API numbers without leading zeros, but never guess between operators.
    return entries.groupBy { it.number.toInt() }.filterValues { it.size == 1 }.mapValues { it.value.single() }
}

internal data class FleetResult(val vehicle: FleetVehicle?, val offline: Boolean)

internal object WalbrzychFleet {
    private const val URL = "https://raw.githubusercontent.com/itsmgxb24/autobus-data/main/data/walbrzych/tabor.json"
    private val lock = Mutex()
    private val client by lazy { OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS).build() }

    suspend fun find(directory: File, number: Int, refresh: Boolean): FleetResult? = withContext(Dispatchers.IO) {
        lock.withLock {
            val file = File(directory, "walbrzych-fleet.json")
            val fresh = System.currentTimeMillis() - file.lastModified() in 0L until TimeUnit.DAYS.toMillis(1)
            val saved = try {
                if (file.exists()) parseFleet(file.readText()) else null
            } catch (_: IOException) { null } catch (_: JSONException) { null }
            if (!refresh && fresh && saved != null) return@withLock FleetResult(saved[number], false)
            try {
                client.newCall(Request.Builder().url(URL).build()).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("HTTP " + response.code)
                    val json = response.body?.string() ?: throw IOException("Brak danych")
                    val fleet = parseFleet(json)
                    try {
                        val temp = File(directory, "walbrzych-fleet.tmp")
                        temp.writeText(json)
                        temp.renameTo(file)
                    } catch (_: IOException) {
                        // A storage error must not hide valid data received from GitHub.
                    }
                    FleetResult(fleet[number], false)
                }
            } catch (_: IOException) {
                saved?.let { FleetResult(it[number], true) }
            } catch (_: JSONException) {
                saved?.let { FleetResult(it[number], true) }
            }
        }
    }
}
