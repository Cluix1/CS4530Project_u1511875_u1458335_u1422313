package com.example.drawing_app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import com.example.drawing_app.vision.CloudVisionApi
import com.example.drawing_app.vision.VisionException
import com.example.drawing_app.vision.VisionRepository
import com.example.drawing_app.vision.createVisionHttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.io.encoding.Base64

// Uses real Android bitmaps with a fake HTTP response.
class VisionRepositoryTest {
    private val headers = headersOf(HttpHeaders.ContentType, "application/json")

    @Test
    fun analyze_scalesImageUsesWhiteBackgroundAndCachesUntilRefresh() = runBlocking {
        val source = Bitmap.createBitmap(2048, 1024, Bitmap.Config.ARGB_8888)
        var requests = 0
        var uploaded: Bitmap? = null
        val client = createVisionHttpClient(MockEngine { request ->
            requests++
            val body = Json.parseToJsonElement(String(request.body.toByteArray())).jsonObject
            val content = body.getValue("requests").jsonArray[0].jsonObject
                .getValue("image").jsonObject.getValue("content").jsonPrimitive.content
            val bytes = Base64.decode(content)
            uploaded?.recycle()
            uploaded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            respond("""{"responses":[{}]}""", HttpStatusCode.OK, headers)
        })
        try {
            val repository = VisionRepository(CloudVisionApi(client, "test-key"))
            val first = repository.analyze(source, "image.png")
            assertEquals(1024, uploaded!!.width)
            assertEquals(512, uploaded!!.height)
            assertEquals(Color.WHITE, uploaded!!.getPixel(100, 100))
            assertFalse(source.isRecycled)
            assertSame(first, repository.analyze(source, "image.png"))
            assertEquals(1, requests)
            repository.analyze(source, "image.png", refresh = true)
            assertEquals(2, requests)
            repository.analyze(source, "edited.png")
            assertEquals(3, requests)
        } finally {
            client.close()
            uploaded?.recycle()
            source.recycle()
        }
    }

    @Test
    fun analyze_failedRequestIsNotCachedAndCanBeRetried() = runBlocking {
        var requests = 0
        val client = createVisionHttpClient(MockEngine {
            requests++
            if (requests == 1) respond("unavailable", HttpStatusCode.ServiceUnavailable)
            else respond("""{"responses":[{}]}""", HttpStatusCode.OK, headers)
        })
        val source = Bitmap.createBitmap(20, 30, Bitmap.Config.ARGB_8888)
        try {
            val repository = VisionRepository(CloudVisionApi(client, "test-key"))
            try {
                repository.analyze(source, "retry.png")
                fail("Expected an API error")
            } catch (e: VisionException) {
                assertTrue(e.message!!.contains("unavailable"))
            }
            assertTrue(repository.analyze(source, "retry.png").objects.isEmpty())
            assertEquals(2, requests)
        } finally {
            client.close()
            source.recycle()
        }
    }
}
