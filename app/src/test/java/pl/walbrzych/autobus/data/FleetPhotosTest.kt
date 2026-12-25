package pl.ruby.lubiechowlabs.autobus.data

import androidx.compose.ui.geometry.Size
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import pl.ruby.lubiechowlabs.autobus.ui.vehiclePhotoScale
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import okio.Buffer

class FleetPhotosTest {
    @Test fun resolvesNames() {
        assertEquals(listOf("04.png", "04.jpg", "04.jpeg", "04.webp", "4.png", "4.jpg", "4.jpeg", "4.webp"),
            photoCandidates(4, "04"))
        assertEquals("350.png", photoCandidates(350, null).first())
        assertTrue(photoCandidates(0, null).isEmpty())
    }

    @Test fun triesEveryExtensionAndStopsOnSuccess() {
        MockWebServer().use { server ->
            val client = OkHttpClient()
            val root = server.url("/images/").toString()
            val names = photoCandidates(501, "501")
            for (index in 0..names.size) {
                repeat(index) { server.enqueue(MockResponse().setResponseCode(404)) }
                if (index < names.size) server.enqueue(MockResponse().setBody("ok"))
                val result = runBlocking { firstPhoto(client, root, names) { it.decodeToString() } }
                assertEquals(if (index < names.size) "ok" else null, result)
                for (file in names.take(index + 1)) assertEquals("/images/$file", server.takeRequest().path)
            }
        }
    }

    @Test fun decodedImagesFillBubbleWithoutStretching() {
        MockWebServer().use { server ->
            val client = OkHttpClient()
            val root = server.url("/").toString()
            for ((width, height) in listOf(32 to 20, 200 to 900, 600 to 600, 1920 to 1080,
                4000 to 500, 3000 to 4000, 960 to 601)) {
                val bytes = ByteArrayOutputStream()
                ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "jpg", bytes)
                server.enqueue(MockResponse().setBody("invalid"))
                server.enqueue(MockResponse().setBody(Buffer().write(bytes.toByteArray())))
                val image = runBlocking {
                    firstPhoto(client, root, photoCandidates(501, "501")) { ImageIO.read(it.inputStream()) }
                }!!
                val src = Size(image.width.toFloat(), image.height.toFloat())
                for (w in listOf(288f, 364f, 720f, 1080f, 1600f)) {
                    val dst = Size(w, w / 1.86f)
                    val scale = vehiclePhotoScale.computeScaleFactor(src, dst)
                    assertEquals(scale.scaleX, scale.scaleY, 0f)
                    assertTrue(src.width * scale.scaleX >= dst.width - 0.001f)
                    assertTrue(src.height * scale.scaleY >= dst.height - 0.001f)
                }
            }
        }
    }
}
