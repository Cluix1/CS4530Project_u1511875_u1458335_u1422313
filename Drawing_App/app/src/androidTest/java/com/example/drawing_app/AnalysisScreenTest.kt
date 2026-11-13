package com.example.drawing_app

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.platform.app.InstrumentationRegistry
import com.example.drawing_app.ui.AnalysisScreen
import com.example.drawing_app.vision.AnalysisUiState
import com.example.drawing_app.vision.AnalysisViewModel
import com.example.drawing_app.vision.CloudVisionApi
import com.example.drawing_app.vision.VisionRepository
import com.example.drawing_app.vision.createVisionHttpClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

class AnalysisScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val drawings = DrawingRepository.getRepository(context)
    private val headers = headersOf(HttpHeaders.ContentType, "application/json")
    private lateinit var drawing: Drawing
    private lateinit var client: HttpClient
    private lateinit var model: AnalysisViewModel

    private val detectedCat = """{"responses":[{"localizedObjectAnnotations":[
        {"name":"Cat","score":0.9,"boundingPoly":{"normalizedVertices":[
        {"x":0.25,"y":0.25},{"x":0.75,"y":0.75}]}}
    ]}]}"""

    @Before
    fun saveDrawing() = runBlocking {
        val bitmap = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val id = drawings.add(Drawing(backing = bitmap)).toInt()
        drawing = drawings.getDrawing(id)!!
        bitmap.recycle()
    }

    @After
    fun cleanUp() = runBlocking {
        if (::client.isInitialized) client.close()
        drawings.remove(drawing)
    }

    private fun showScreen(engine: MockEngine, id: Int = drawing.id) {
        client = createVisionHttpClient(engine)
        val vision = VisionRepository(CloudVisionApi(client, "test-key"))
        compose.setContent {
            model = viewModel(factory = AnalysisViewModel.factory(id, drawings, vision))
            AnalysisScreen(model, onBack = {}, onEdit = {})
        }
    }

    private fun waitForResults() {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("analysisResults").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun success_displaysConfidenceBoxAndSelection() {
        showScreen(MockEngine { respond(detectedCat, HttpStatusCode.OK, headers) })
        waitForResults()
        compose.onNodeWithText("Cat").assertIsDisplayed()
        compose.onNodeWithText("Object").assertIsDisplayed()
        compose.onNodeWithText("90%").assertIsDisplayed()
        compose.onNodeWithContentDescription("Analyzed image with 1 detected objects").assertExists()

        // Check the left edge of the box on the fitted 200x100 image.
        val image = compose.onNodeWithTag("analysisImage").captureToImage().asAndroidBitmap()
        val left = (image.width * 0.25f).roundToInt()
        assertTrue((-3..3).any { offset ->
            val pixel = image.getPixel(left + offset, image.height / 2)
            Color.red(pixel) > 150 && Color.green(pixel) < 120 && Color.blue(pixel) < 120
        })
        image.recycle()

        compose.onNodeWithTag("detectedObject-0").assertIsNotSelected().performClick().assertIsSelected()
        compose.runOnIdle { assertEquals(0, model.selected.value) }
        compose.onNodeWithTag("detectedObject-0").performClick().assertIsNotSelected()
        compose.runOnIdle { assertNull(model.selected.value) }
    }

    @Test
    fun emptyResponse_showsNoObjectsWithoutError() {
        showScreen(MockEngine { respond("""{"responses":[{}]}""", HttpStatusCode.OK, headers) })
        waitForResults()
        compose.onNodeWithText("No objects detected").assertIsDisplayed()
        compose.onNodeWithTag("analysisError").assertDoesNotExist()
        compose.onNodeWithContentDescription("Analyzed image with 0 detected objects").assertExists()
        compose.runOnIdle { assertTrue(model.state.value is AnalysisUiState.Success) }
    }

    @Test
    fun loadingThenFailure_canRetryAndResetSelection() {
        val release = CompletableDeferred<Unit>()
        val requests = AtomicInteger()
        showScreen(MockEngine {
            if (requests.incrementAndGet() == 1) {
                release.await()
                respond("unavailable", HttpStatusCode.ServiceUnavailable)
            } else respond(detectedCat, HttpStatusCode.OK, headers)
        })
        try {
            compose.onNodeWithText("Analyzing image...").assertIsDisplayed()
            compose.onNodeWithText("Analyzing...").assertIsNotEnabled()
            release.complete(Unit)
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("analysisError").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("analysisError").assertTextContains("unavailable", substring = true)
            compose.runOnIdle { assertTrue(model.state.value is AnalysisUiState.Error) }
            compose.onNodeWithText("Try again").performClick()
            waitForResults()
            assertEquals(2, requests.get())
            compose.onNodeWithTag("detectedObject-0").performClick()
            compose.onNodeWithText("Re-analyze").performClick()
            waitForResults()
            assertEquals(3, requests.get())
            compose.onNodeWithTag("detectedObject-0").assertIsNotSelected()
            compose.runOnIdle { assertNull(model.selected.value) }
        } finally {
            release.complete(Unit)
        }
    }

    @Test
    fun malformedResponse_showsReadableErrorAndKeepsImage() {
        showScreen(MockEngine { respond("not json", HttpStatusCode.OK, headers) })
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("analysisError").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("analysisError").assertTextContains("could not read", substring = true)
        compose.onNodeWithTag("analysisImage").assertIsDisplayed()
        compose.onNodeWithText("Edit").assertIsEnabled()
        compose.onNodeWithText("Try again").assertIsDisplayed()
    }

    @Test
    fun missingDrawing_showsErrorWithoutCallingApi() {
        val requests = AtomicInteger()
        showScreen(MockEngine {
            requests.incrementAndGet()
            respond(detectedCat, HttpStatusCode.OK, headers)
        }, id = -1)
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("analysisError").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("This drawing is no longer in the gallery.").assertIsDisplayed()
        compose.onNodeWithText("Edit").assertIsNotEnabled()
        assertEquals(0, requests.get())
    }
}
