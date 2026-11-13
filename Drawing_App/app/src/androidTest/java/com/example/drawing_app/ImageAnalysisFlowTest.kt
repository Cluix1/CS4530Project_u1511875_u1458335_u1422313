package com.example.drawing_app

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.platform.app.InstrumentationRegistry
import com.example.drawing_app.vision.CloudVisionApi
import com.example.drawing_app.vision.VisionRepository
import com.example.drawing_app.vision.createVisionHttpClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

// Covers the picker, saved image, navigation, ViewModel, repository, and HTTP client together.
class ImageAnalysisFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val drawings = DrawingRepository.getRepository(context)
    private val requests = AtomicInteger()
    private lateinit var existingIds: Set<Int>
    private lateinit var imageUri: Uri
    private lateinit var client: HttpClient
    private lateinit var nav: NavHostController
    private lateinit var mainModel: MainViewModel
    private var monitor: Instrumentation.ActivityMonitor? = null

    @Before
    fun openApp() {
        existingIds = runBlocking { drawings.allDrawings.first().map { it.id }.toSet() }
        val bitmap = Bitmap.createBitmap(60, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        imageUri = runBlocking { drawings.prepareShare(bitmap) }
        bitmap.recycle()
        client = createVisionHttpClient(MockEngine {
            requests.incrementAndGet()
            respond("""{"responses":[{"localizedObjectAnnotations":[
                {"name":"Rectangle","score":0.85,"boundingPoly":{"normalizedVertices":[{},{"x":1,"y":1}]}}
            ]}]}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        })
        val vision = VisionRepository(CloudVisionApi(client, "test-key"))
        compose.setContent {
            mainModel = viewModel(factory = MainViewModelFactory(drawings))
            val drawingModel: DrawingViewModel = viewModel()
            nav = rememberNavController()
            AppNavHost(mainModel, drawingModel, nav, drawings, vision)
        }
        compose.waitUntil(30_000) {
            compose.onAllNodesWithText("New Drawing").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @After
    fun cleanUp() {
        monitor?.let { instrumentation.removeMonitor(it) }
        client.close()
        context.contentResolver.delete(imageUri, null, null)
        runBlocking {
            drawings.allDrawings.first().filter { it.id !in existingIds }.forEach { drawings.remove(it) }
        }
    }

    private fun chooseImage(resultCode: Int = Activity.RESULT_OK) {
        monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                return if (intent.action == Intent.ACTION_GET_CONTENT) {
                    Instrumentation.ActivityResult(resultCode, Intent().setData(imageUri))
                } else null
            }
        }
        instrumentation.addMonitor(monitor)
    }

    private fun waitForAnalysis() {
        compose.waitUntil(30_000) {
            compose.onAllNodesWithTag("analysisResults").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Rectangle").assertIsDisplayed()
        compose.onNodeWithText("85%").assertIsDisplayed()
        assertEquals(1, requests.get())
    }

    @Test
    fun galleryImport_automaticallyAnalyzesAndReturnsToGallery() {
        chooseImage()
        compose.onNodeWithTag("importToGalleryButton").performClick()
        waitForAnalysis()
        val imported = runBlocking { drawings.allDrawings.first().single { it.id !in existingIds } }
        assertEquals(Color.BLUE, imported.backing.getPixel(10, 10))
        compose.onNodeWithTag("analysisGalleryButton").performClick()
        compose.onNodeWithTag("drawing-${imported.id}").assertIsDisplayed()
        compose.runOnIdle { assertEquals("MainRoute", nav.currentDestination?.route) }
    }

    @Test
    fun drawingImport_automaticallyAnalyzesAndEditsSameGalleryImage() {
        chooseImage()
        compose.onNodeWithText("New Drawing").performClick()
        compose.onNodeWithText("Import").performClick()
        waitForAnalysis()
        val imported = runBlocking { drawings.allDrawings.first().single { it.id !in existingIds } }
        compose.onNodeWithText("Edit").performClick()
        compose.onNodeWithTag("drawingCanvas").assertIsDisplayed()
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("Save to Gallery").performClick()
        compose.waitUntil(30_000) {
            runBlocking { drawings.getDrawing(imported.id)?.fileName != imported.fileName }
        }
        assertEquals(1, runBlocking { drawings.allDrawings.first().count { it.id !in existingIds } })
        compose.onNodeWithTag("galleryButton").performClick()
        compose.onNodeWithTag("drawing-${imported.id}").assertIsDisplayed()
        compose.runOnIdle { assertEquals("MainRoute", nav.currentDestination?.route) }
    }

    @Test
    fun cancelledPicker_keepsDrawingScreenAndDoesNotCallApi() {
        chooseImage(Activity.RESULT_CANCELED)
        compose.onNodeWithText("New Drawing").performClick()
        compose.onNodeWithText("Import").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("drawingCanvas").assertIsDisplayed()
        assertEquals(0, requests.get())
        assertEquals(existingIds, runBlocking { drawings.allDrawings.first().map { it.id }.toSet() })
    }

    @Test
    fun invalidImage_keepsGalleryAndDoesNotCallApi() {
        context.contentResolver.openOutputStream(imageUri)!!.use { it.write("not an image".toByteArray()) }
        chooseImage()
        compose.onNodeWithTag("importToGalleryButton").performClick()
        compose.waitUntil(30_000) { !mainModel.isImporting.value }
        compose.onNodeWithTag("importToGalleryButton").assertIsEnabled()
        compose.runOnIdle { assertEquals("MainRoute", nav.currentDestination?.route) }
        assertEquals(0, requests.get())
        assertEquals(existingIds, runBlocking { drawings.allDrawings.first().map { it.id }.toSet() })
    }
}
