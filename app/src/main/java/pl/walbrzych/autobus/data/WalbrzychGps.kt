package pl.ruby.lubiechowlabs.autobus.data

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import java.io.IOException
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener

/**
 * CNR requires the portal's own AJAX session. Let the official page initialise it.
 * Only scripts from the portal and the two public map feeds are needed. No native JS
 * interface, file access or third-party resources. XML is read as text and parsed in Kotlin.
 */
internal class WalbrzychGps(private val context: Context) {
    private val lock = Mutex()
    @Volatile private var page: WebView? = null
    private var sequence = 0

    suspend fun vehicles(line: String, direction: String = "", number: Int? = null): List<LiveVehicle> =
        lock.withLock {
            val path = "/Home/CNR_GetVehicles?r=${Uri.encode(line)}&d=&nb=${number ?: ""}"
            val vehicles = WalbrzychLive.vehicles(fetch(path), line, direction, number)
            // Only explicit map requests need stop sequences. Board refreshes use boardVehicles.
            val result = vehicles.toMutableList()
            // Bound the entire sequence, including the case where a failed fetch closes the session.
            withTimeoutOrNull(12_000) {
                for ((index, vehicle) in vehicles.withIndex()) {
                    if (vehicle.activeCourseId == null || vehicle.sideNumber <= 0) continue
                    try {
                        val xml = fetch("/Home/CNR_GetVehicleTimeTable?n=${vehicle.sideNumber}")
                        result[index] = WalbrzychLive.enrich(vehicle, xml)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Keep the position for the individual map even if the route is unavailable.
                        if (page == null) break
                    }
                }
            }
            result
        }

    /** The portal accepts a comma-separated list of side numbers for a single line. */
    suspend fun boardVehicles(line: String, numbers: Set<Int>): List<LiveVehicle> = lock.withLock {
        val path = "/Home/CNR_GetVehicles?r=${Uri.encode(line)}&d=&nb=${numbers.joinToString(",")}"
        WalbrzychLive.vehicles(fetch(path), line, "", null)
    }

    /** Called on the main thread when the map leaves the composition. */
    fun close() {
        page?.destroy()
        page = null
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun open(): WebView {
        val ready = CompletableDeferred<Unit>()
        val web = WebView(context)
        page = web
        web.settings.apply {
            allowFileAccess = false
            allowContentAccess = false
            javaScriptEnabled = true
            blockNetworkImage = true
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url
                val path = url.path.orEmpty()
                if (url.scheme == "https" && url.authority == "rozklad.walbrzych.eu" && request.method == "GET" &&
                    (path == "/" || path.startsWith("/bundles/") || path.startsWith("/ExtScripts/") ||
                        path.startsWith("/cache/js/") || path.startsWith("/Scripts/") ||
                        path == "/Home/CNR_GetVehicles" || path == "/Home/CNR_GetVehicleTimeTable")) return null
                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(byteArrayOf()))
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) ready.completeExceptionally(IOException("Nie udało się otworzyć portalu."))
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (url == PORTAL_HOME) ready.complete(Unit)
            }
        }
        web.loadUrl(PORTAL_HOME)
        ready.await()
        return web
    }

    private suspend fun fetch(path: String): ByteArray = withContext(Dispatchers.Main.immediate) {
        try {
            // Starting the WebView process and loading the portal scripts can take
            // longer than a vehicle refresh. Give the first page its own deadline.
            val web = page ?: withTimeoutOrNull(35_000) { open() }
                ?: throw java.net.SocketTimeoutException()
            withTimeoutOrNull(10_000) {
                val key = "autoBusReply${++sequence}"
                val started = web.evaluate("""
                    (function(){
                        if (location.origin !== 'https://rozklad.walbrzych.eu' || !window.jQuery) return false;
                        window['$key'] = null;
                        jQuery.ajax({url:${JSONObject.quote(path)}, dataType:'text', timeout:6500})
                          .done(function(text){ window['$key'] = text; })
                          .fail(function(){ window['$key'] = false; });
                        return true;
                    })()
                """.trimIndent())
                check(started == "true") { "Nie udało się otworzyć mapy portalu." }
                var answer: String
                do {
                    delay(150)
                    check(page === web)
                    answer = web.evaluate("(function(){var x=window['$key']; if(x!==null) delete window['$key']; return x;})()")
                } while (answer == "null")
                if (!answer.startsWith('"') || answer.length > 2_000_000) throw IOException("Brak danych GPS z portalu.")
                (JSONTokener(answer).nextValue() as String).toByteArray()
            } ?: throw java.net.SocketTimeoutException()
        } catch (failure: Exception) {
            close()
            throw failure
        }
    }

    private suspend fun WebView.evaluate(script: String): String = suspendCancellableCoroutine { continuation ->
        evaluateJavascript(script) { result -> if (continuation.isActive) continuation.resume(result ?: "null") }
    }
}
