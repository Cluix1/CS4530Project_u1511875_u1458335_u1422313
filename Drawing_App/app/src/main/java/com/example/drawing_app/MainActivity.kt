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

    fun importImage(uri: Uri, onImported: (Bitmap) -> Unit) {
        if (_isImporting.value) return
        _isImporting.value = true
        val session = editorSession
        viewModelScope.launch {
            try {
                val bitmap = repository.importImage(uri)
                if (session == editorSession) {
                    selectDrawing(null)
                    onImported(bitmap)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _saveMessage.value = "Could not import image. Please choose another image."
            } finally {
                _isImporting.value = false
            }
        }
    }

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

    // Account stubs, to be backed by Firebase once it is added to the project.
    fun signUp(email, password) {
        // TODO: create the account with Firebase
        _saveMessage.value = "Sign up is not implemented yet"

        scope.launch {
            try {
                auth.createUserWithEmailAndPassword(email, password).await()
                user = auth.currentUser
            } catch (e: Exception) {
                error = e.message
            }
        }
    }

    fun signIn(email, password) {
        // TODO: sign in with Firebase
        _saveMessage.value = "Sign in is not implemented yet"

        scope.launch {
            try {
                auth.signInWithEmailAndPassword(email, password).await()
                user = auth.currentUser
            } catch (e: Exception) {
                error = e.message
            }
        }
    }

    fun signOut() {
        // TODO: sign out with Firebase
        _saveMessage.value = "Sign out is not implemented yet"

        Firebase.auth.signOut()
        user = null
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
            AppNavHost(mainViewModel, drawingViewModel, nav, app)
        }
    }
}

@Composable
fun AppNavHost(mainVM: MainViewModel, drawVM: DrawingViewModel, navController: NavHostController, app: DrawingApplication) {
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
                factory = AnalysisViewModel.factory(drawingId, app.repository, app.visionRepository)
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
fun FirestoreScreen() {
    val auth = Firebase.auth
    val db = Firebase.firestore
    val scope = rememberCoroutineScope()
    var user by remember { mutableStateOf(auth.currentUser) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    Column(Modifier.padding(15.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = "Login",
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(bottom = 16.dp),

            )
        if (user == null) {
            OutlinedTextField(value = email, onValueChange = { email = it }, label = { Text("Email") })
            Spacer(modifier = Modifier.height(16.dp))
            OutlinedTextField(value = password, onValueChange = { password = it },
                label = { Text("Password") }, visualTransformation = PasswordVisualTransformation()
            )
            Spacer(modifier = Modifier.height(16.dp))
            Row {
                Button(onClick = {
                    scope.launch {
                        try {
                            auth.signInWithEmailAndPassword(email, password).await()
                            user = auth.currentUser
                        } catch (e: Exception) {
                            error = e.message
                        }
                    }
                }, modifier = Modifier.width(120.dp)) { Text("Login") }
                Spacer(modifier = Modifier.width(16.dp))
                Button(onClick = {
                    scope.launch {
                        try {
                            auth.createUserWithEmailAndPassword(email, password).await()
                            user = auth.currentUser
                        } catch (e: Exception) {
                            error = e.message
                        }
                    }
                }, modifier = Modifier.width(120.dp) ) { Text("Sign Up") }
            }

            error?.let { Text(it, color = Color.Red) }

            // after user logs in
        } else {
            var dataString by remember { mutableStateOf("") }
            var message by remember { mutableStateOf("") }

            LaunchedEffect(user) {
                if (user != null) {
                    try {
                        val snapshot = db.collection("DemoDir4530").get().await()
                        val doc = snapshot.firstOrNull()
                        dataString = doc?.data?.toString() ?: "No data found"
                    } catch (e: Exception) {
                        Log.e("Firestore", "Error fetching", e)
                    }
                }
            }

            Column {
                Text("Welcome ${user!!.email}")
                Text("Data: $dataString")
                Spacer(modifier = Modifier.height(30.dp))
                Button(onClick = {
                    val newData = hashMapOf(
                        "User: " to user!!.email,
                        "Timestamp: " to System.currentTimeMillis(),
                        "Comment: " to "Saving to Firestore!"
                    )
                    db.collection("DemoDir4530").add(newData)
                        .addOnSuccessListener {
                            message = "Data saved with ID: ${it.id}"
                        }
                        .addOnFailureListener { e ->
                            message = "Error saving data: ${e.message}"
                        }
                }, modifier = Modifier.width(150.dp)) {
                    Text("Add Demo Data")
                }

                if (message.isNotEmpty()) Text(message)
                Spacer(modifier = Modifier.height(30.dp))
                Button(onClick = {
                    Firebase.auth.signOut()
                    user = null
                }, modifier = Modifier.width(150.dp)) {
                    Text("Sign out")
                }
            }

        }
    }
}


@Composable
fun MainScreen(mainViewModel: MainViewModel, nav: NavHostController, drawingViewModel: DrawingViewModel) {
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

        // Account buttons; the handlers are stubs until Firebase is wired in.
        Row(
            Modifier.padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (user == null) {
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text("Email") })
                Spacer(modifier = Modifier.height(16.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    visualTransformation = PasswordVisualTransformation()
                )
                OutlinedButton(
                    onClick = { mainViewModel.signUp(email, password) },
                    modifier = Modifier.testTag("signUpButton")
                ) { Text("Sign Up") }
                OutlinedButton(
                    onClick = { mainViewModel.signIn(email, password) },
                    modifier = Modifier.testTag("signInButton")
                ) { Text("Sign In") }
            }
            else {
                OutlinedButton(
                    onClick = { mainViewModel.signOut() },
                    modifier = Modifier.testTag("signOutButton")
                ) { Text("Sign Out") }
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
