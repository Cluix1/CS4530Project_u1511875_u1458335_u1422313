/**
 * MainActivity.kt
 *
 * Main entry point and activity for the Drawing App. Manages screen navigation between
 * the gallery grid, drawing editor, and image analysis views, as well as file export,
 * import, and drawing persistence workflows.
 *
 * Authors: Ryan Hoo (u1511875), Connor Kolodziej (u1458335), Luke Stansbury (u1422313)
 * Course: CS 4530
 */
package com.example.drawing_app

import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.navigation.NavType
import androidx.navigation.navArgument
import com.example.drawing_app.ui.AnalysisScreen
import com.example.drawing_app.vision.AnalysisViewModel
import com.example.drawing_app.vision.VisionRepository
import androidx.compose.material3.Text
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.drawing_app.ui.DrawingScreen
import import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.ktx.auth
import com.google.firebase.firestore.ktx.firestore
import com.google.firebase.ktx.Firebase
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException

data class Drawing(
    val id: Int = 0,
    val backing: Bitmap,
    // Name of the saved PNG; empty until the drawing is saved.
    val fileName: String = ""
)

class MainViewModelFactory(private val repository: DrawingRepository) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        @Suppress("UNCHECKED_CAST")
        return MainViewModel(repository) as T
    }
}

class MainViewModel(private val repository: DrawingRepository) : ViewModel() {
    private val auth: FirebaseAuth = Firebase.auth
    private val _user = MutableStateFlow<FirebaseUser?>(auth.currentUser)
    val user: StateFlow<FirebaseUser?> = _user.asStateFlow()

    init {
        auth.addAuthStateListener { firebaseAuth ->
            _user.value = firebaseAuth.currentUser
        }
    }

    private var selectedDrawingId: Int? = null
    private var editorSession = 0
    private val _isSaving = MutableStateFlow(false)
    val isSaving = _isSaving.asStateFlow()
    private val _saveMessage = MutableStateFlow<String?>(null)
    val saveMessage = _saveMessage.asStateFlow()
    private val _isImporting = MutableStateFlow(false)
    val isImporting = _isImporting.asStateFlow()
    private val _isSharing = MutableStateFlow(false)
    val isSharing = _isSharing.asStateFlow()

    // Adds a picked image straight to the gallery, then reports its id so it can be analyzed.
    fun importToGallery(uri: Uri, onImported: (Int) -> Unit) {
        if (_isImporting.value) return
        _isImporting.value = true
        viewModelScope.launch {
            try {
                val bitmap = repository.importImage(uri)
                val id = repository.add(Drawing(backing = bitmap)).toInt()
                onImported(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _saveMessage.value = "Could not import image. Please choose another image."
            } finally {
                _isImporting.value = false
            }
        }
    }

    fun prepareShare(bitmap: Bitmap, onReady: (Uri) -> Unit) {
        if (_isSharing.value) return
        _isSharing.value = true
        viewModelScope.launch {
            try {
                onReady(repository.prepareShare(bitmap))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _saveMessage.value = "Could not share drawing. Please try again."
            } finally {
                _isSharing.value = false
            }
        }
    }

    fun saveDrawing(bitmap: Bitmap, toPhotos: Boolean) {
        if (isSaving.value) return
        _isSaving.value = true
        _saveMessage.value = null
        val drawingId = selectedDrawingId
        val session = editorSession
        viewModelScope.launch {
            try {
                if (toPhotos) repository.saveToPhotos(bitmap)
                else {
                    val drawing = Drawing(id = drawingId ?: 0, backing = bitmap)
                    if (drawingId == null) {
                        val newId = repository.add(drawing).toInt()
                        if (editorSession == session) selectedDrawingId = newId
                    } else repository.update(drawing)
                }
                _saveMessage.value = if (toPhotos) "Saved to photos" else "Saved to gallery"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _saveMessage.value = "Could not save drawing. Please try again."
            } finally {
                _isSaving.value = false
            }
        }
    }

    fun clearSaveMessage() { _saveMessage.value = null }

    fun signUp(email: String, password: String) {
        if (email.isBlank() || password.isBlank()) {
            _saveMessage.value = "Please enter an email and password"
            return
        }
        viewModelScope.launch {
            try {
                auth.createUserWithEmailAndPassword(email, password).await()
                _saveMessage.value = "Signed up successfully!"
            } catch (e: Exception) {
                _saveMessage.value = e.message ?: "Sign up failed"
            }
        }
    }

    fun signIn(email: String, password: String) {
        if (email.isBlank() || password.isBlank()) {
            _saveMessage.value = "Please enter an email and password"
            return
        }
        viewModelScope.launch {
            try {
                auth.signInWithEmailAndPassword(email, password).await()
                _saveMessage.value = "Signed in successfully!"
            } catch (e: Exception) {
                _saveMessage.value = e.message ?: "Sign in failed"
            }
        }
    }

    fun signOut() {
        auth.signOut()
        _saveMessage.value = "Signed out"
    }

    // Drawings come from the repository.
    val drawingsReadOnly: StateFlow<List<Drawing>> = repository.allDrawings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun removeDrawing(d: Drawing) {
        viewModelScope.launch {
            try {
                repository.remove(d)
                if (selectedDrawingId == d.id) selectDrawing(null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _saveMessage.value = "Could not delete drawing. Please try again."
            }
        }
    }

    fun selectDrawing(d: Drawing?) {
        selectedDrawingId = d?.id
        editorSession++
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val drawingViewModel: DrawingViewModel = viewModel()
            val app = application as DrawingApplication
            val mainViewModel: MainViewModel = viewModel(factory = MainViewModelFactory(app.repository))
            val nav = rememberNavController()
            AppNavHost(mainViewModel, drawingViewModel, nav, app.repository, app.visionRepository)
        }
    }
}

@Composable
fun AppNavHost(
    mainVM: MainViewModel,
    drawVM: DrawingViewModel,
    navController: NavHostController,
    drawings: DrawingRepository,
    vision: VisionRepository
) {
    NavHost(navController = navController, startDestination = "SplashRoute") {
        composable("SplashRoute") {
            SplashScreen(navController)
        }
        composable("MainRoute") {
            MainScreen(mainVM, navController, drawVM)
        }
        composable("DrawRoute") {
            DrawingScreen(drawVM, navController, mainVM)
        }
        composable(
            "AnalysisRoute/{drawingId}",
            arguments = listOf(navArgument("drawingId") { type = NavType.IntType })
        ) { entry ->
            val drawingId = entry.arguments?.getInt("drawingId") ?: 0
            // Scoped to this back stack entry, so each analysis screen gets its own ViewModel.
            val analysisVM: AnalysisViewModel = viewModel(
                factory = AnalysisViewModel.factory(drawingId, drawings, vision)
            )
            AnalysisScreen(
                viewModel = analysisVM,
                onBack = { navController.popBackStack() },
                onEdit = { drawing ->
                    mainVM.selectDrawing(drawing)
                    drawVM.openDrawing(drawing)
                    navController.navigate("DrawRoute") {
                        popUpTo("MainRoute")
                    }
                }
            )
        }
    }
}

@Composable
fun SplashScreen(nav: NavHostController) {
    Image(
        painter = painterResource(id = R.drawable.crossed),
        contentDescription = "Drawing app splash screen",
        modifier = Modifier.fillMaxSize()
    )
    LaunchedEffect(Unit) {
        delay(3000)
        nav.navigate("MainRoute") {
            popUpTo("SplashRoute") { inclusive = true }
        }
    }
}



@Composable
fun MainScreen(mainViewModel: MainViewModel, nav: NavHostController, drawingViewModel: DrawingViewModel) {
    val user by mainViewModel.user.collectAsState()
    var email by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }


    val drawings by mainViewModel.drawingsReadOnly.collectAsState()
    val message by mainViewModel.saveMessage.collectAsState()
    val isImporting by mainViewModel.isImporting.collectAsState()
    val context = LocalContext.current
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { mainViewModel.importToGallery(it) { id -> nav.navigate("AnalysisRoute/$id") } }
    }
    LaunchedEffect(message) {
        message?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            mainViewModel.clearSaveMessage()
        }
    }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Button(
                onClick = {
                    mainViewModel.selectDrawing(null)
                    drawingViewModel.clear()
                    nav.navigate("DrawRoute")
                }
            ) { Text("New Drawing") }
            // Imported images are saved to the gallery and then analyzed by the Vision API.
            OutlinedButton(
                onClick = { imagePicker.launch("image/*") },
                enabled = !isImporting,
                modifier = Modifier.testTag("importToGalleryButton")
            ) { Text(if (isImporting) "Importing..." else "Import Image") }
        }

        // Account buttons
        Column(
            modifier = Modifier.padding(bottom = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (user == null) {
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text("Email") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(0.9f)
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(0.9f)
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { mainViewModel.signUp(email.trim(), password) },
                        modifier = Modifier.testTag("signUpButton")
                    ) { Text("Sign Up") }
                    OutlinedButton(
                        onClick = { mainViewModel.signIn(email.trim(), password) },
                        modifier = Modifier.testTag("signInButton")
                    ) { Text("Sign In") }
                }
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Logged in as: ${user?.email ?: "User"}")
                    OutlinedButton(
                        onClick = {
                            mainViewModel.signOut()
                            password = ""
                        },
                        modifier = Modifier.testTag("signOutButton")
                    ) { Text("Sign Out") }
                }
            }
        }

        if (drawings.isEmpty()) {
            Text("No drawings yet", Modifier.padding(32.dp))
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 120.dp),
                contentPadding = PaddingValues(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                itemsIndexed(drawings, key = { _, d -> d.id }) { index, drawing ->
                    val imageBitmap = remember(drawing) { drawing.backing.asImageBitmap() }
                    Box {
                        Image(
                            bitmap = imageBitmap,
                            contentDescription = "Drawing ${index + 1}",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .testTag("drawing-${drawing.id}")
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.White)
                                .border(1.dp, Color.Gray, RoundedCornerShape(8.dp))
                                .clickable {
                                    mainViewModel.selectDrawing(drawing)
                                    drawingViewModel.openDrawing(drawing)
                                    nav.navigate("DrawRoute")
                                }
                        )
                        IconButton(
                            onClick = { mainViewModel.removeDrawing(drawing) },
                            modifier = Modifier.align(Alignment.TopEnd)
                                .background(Color.White.copy(alpha = 0.9f), CircleShape)
                                .semantics { contentDescription = "Delete drawing ${drawing.id}" }
                        ) {
                            Text("\u00d7", color = Color.Red, style = MaterialTheme.typography.headlineMedium)
                        }
                        TextButton(
                            onClick = { nav.navigate("AnalysisRoute/${drawing.id}") },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                            modifier = Modifier.align(Alignment.BottomCenter)
                                .padding(bottom = 6.dp)
                                .height(30.dp)
                                .background(Color.White.copy(alpha = 0.9f), RoundedCornerShape(15.dp))
                                .semantics { contentDescription = "Analyze drawing ${drawing.id}" }
                        ) { Text("Analyze", style = MaterialTheme.typography.labelMedium) }
                    }
                }
            }
        }
    }
}
