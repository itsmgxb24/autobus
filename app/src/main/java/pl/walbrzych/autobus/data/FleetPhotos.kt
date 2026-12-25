package pl.ruby.lubiechowlabs.autobus.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Request

private const val PHOTO_ROOT = "https://raw.githubusercontent.com/itsmgxb24/autobus-data/main/data/walbrzych/images/"
private const val MAX_BYTES = 16L * 1024 * 1024

internal fun photoCandidates(number: Int, displayNumber: String?): List<String> {
    if (number <= 0) return emptyList()
    val names = linkedSetOf<String>()
    if (displayNumber?.toIntOrNull() == number) names.add(displayNumber)
    if (number < 10) names.add(number.toString().padStart(2, '0'))
    names.add(number.toString())
    return names.flatMap { name -> listOf("png", "jpg", "jpeg", "webp").map { "$name.$it" } }
}

internal object FleetPhotos {
    private var http: OkHttpClient? = null

    @Synchronized
    private fun client(directory: File) = http ?: OkHttpClient.Builder()
        .cache(Cache(File(directory, "fleet-photos"), 48L * 1024 * 1024))
        .callTimeout(5, TimeUnit.SECONDS)
        .build().also { http = it }

    suspend fun load(directory: File, number: Int, displayNumber: String?): Bitmap? =
        withContext(Dispatchers.IO) {
            withTimeoutOrNull(12000) {
                firstPhoto(client(directory), PHOTO_ROOT, photoCandidates(number, displayNumber), ::decode)
            }
        }

    private fun decode(bytes: ByteArray): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 3072) {
            options.inSampleSize *= 2
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }
}

internal suspend fun <T : Any> firstPhoto(
    client: OkHttpClient, root: String, candidates: List<String>, decode: (ByteArray) -> T?,
): T? {
    for (name in candidates) {
        currentCoroutineContext().ensureActive()
        val request = Request.Builder().url(root + name).build()
        try {
            client.newCall(request).execute().use { response ->
                val body = response.body ?: return@use
                if (!response.isSuccessful || body.contentLength() > MAX_BYTES) return@use
                val source = body.source()
                if (source.request(MAX_BYTES + 1)) return@use
                decode(source.readByteArray())?.let { return it }
            }
        } catch (_: IOException) {
            // A failed request for one extension doesn't rule out another.
        }
    }
    return null
}
