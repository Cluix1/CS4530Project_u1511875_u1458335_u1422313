package com.example.drawing_app.ui

import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.drawing_app.cloud.*
import kotlinx.coroutines.CancellationException
import java.text.DateFormat
import java.util.Date

@Composable
fun CloudGalleryScreen(viewModel: CloudDrawingViewModel, onBack: () -> Unit, onOpen: (Bitmap) -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var sharing by remember { mutableStateOf<CloudDrawing?>(null) }
    var unsharing by remember { mutableStateOf<CloudDrawing?>(null) }
    LaunchedEffect(state.account?.uid) { sharing = null; unsharing = null }
    LaunchedEffect(state.openedImage) {
        state.openedImage?.let {
            viewModel.consumeOpenedImage()
            onOpen(it)
        }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("Back") }
            Text("Cloud Gallery", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = viewModel::retry, enabled = state.account != null && !state.busy) { Text("Refresh") }
        }
        CloudFeedback(viewModel)
        if (state.account == null) {
            Text("Sign in on the main gallery to view cloud drawings.", Modifier.padding(24.dp))
        } else {
            Text(state.account!!.email, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CloudCategory.entries.forEach { category ->
                    FilterChip(selected = state.category == category,
                        onClick = { viewModel.selectCategory(category) }, label = { Text(category.label) })
                }
            }
            val feed = state.feeds.getValue(state.category)
            when {
                feed.loading -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("Loading drawings…", Modifier.padding(24.dp))
                }
                feed.error != null -> Column(Modifier.padding(24.dp)) {
                    Text(feed.error, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = viewModel::retry) { Text("Retry") }
                }
                feed.items.isEmpty() -> Text(when (state.category) {
                    CloudCategory.OWN -> "No cloud drawings yet. Open a drawing and choose Save → Save to Cloud."
                    CloudCategory.SENT -> "You haven't shared any drawings yet. Share one from My Cloud Images."
                    CloudCategory.RECEIVED -> "Drawings shared with your email will appear here."
                }, Modifier.padding(24.dp))
                else -> key(state.account!!.uid) {
                    LazyColumn(
                        modifier = Modifier.weight(1f).testTag("cloudGalleryList"),
                        contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(feed.items, key = { it.id }) { drawing ->
                            val isShared = drawing.receiverEmail != null ||
                                state.feeds.getValue(CloudCategory.SENT).items.any { it.drawingId == drawing.drawingId }
                            OutlinedCard(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        CloudThumbnail(drawing, viewModel, Modifier.size(96.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(drawing.title, style = MaterialTheme.typography.titleMedium)
                                            Text("By ${drawing.ownerEmail}", style = MaterialTheme.typography.bodySmall)
                                            drawing.receiverEmail?.let { Text("To $it", style = MaterialTheme.typography.bodySmall) }
                                            if (drawing.timestamp > 0) Text(
                                                remember(drawing.timestamp) { DateFormat.getDateTimeInstance(DateFormat.SHORT,
                                                    DateFormat.SHORT).format(Date(drawing.timestamp)) },
                                                style = MaterialTheme.typography.bodySmall)
                                            if (isShared) Text("Shared", color = MaterialTheme.colorScheme.primary)
                                        }
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(onClick = { viewModel.open(drawing) }, enabled = !state.busy) { Text("Open in Canvas") }
                                        when (state.category) {
                                            CloudCategory.OWN -> OutlinedButton(onClick = { sharing = drawing }, enabled = !state.busy) { Text("Share") }
                                            CloudCategory.SENT -> OutlinedButton(onClick = { unsharing = drawing }, enabled = !state.busy) { Text("Unshare") }
                                            CloudCategory.RECEIVED -> Unit
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    sharing?.let { drawing ->
        var email by rememberSaveable(drawing.id) { mutableStateOf("") }
        var error by remember(drawing.id) { mutableStateOf<String?>(null) }
        AlertDialog(onDismissRequest = { sharing = null }, title = { Text("Share ${drawing.title}") },
            text = {
                Column {
                    Text("Enter the email your recipient uses to sign into this app.")
                    OutlinedTextField(value = email, onValueChange = { email = it; error = null },
                        label = { Text("Recipient email") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = {
                error = recipientError(email, state.account?.email.orEmpty())
                if (error == null) { viewModel.share(drawing, email); sharing = null }
            }) { Text("Share") } },
            dismissButton = { TextButton(onClick = { sharing = null }) { Text("Cancel") } })
    }
    unsharing?.let { drawing ->
        AlertDialog(onDismissRequest = { unsharing = null }, title = { Text("Unshare drawing?") },
            text = { Text("Remove ${drawing.title} from ${drawing.receiverEmail}'s shared gallery? Copies they already saved will remain.") },
            confirmButton = { TextButton(onClick = { viewModel.unshare(drawing); unsharing = null }) { Text("Unshare") } },
            dismissButton = { TextButton(onClick = { unsharing = null }) { Text("Cancel") } })
    }
}

@Composable
fun CloudFeedback(viewModel: CloudDrawingViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(state.message) {
        state.message?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.clearMessage()
        }
    }
    if (state.busy) {
        val progress = state.progress
        if (progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
        Text(if (progress == null) "Working…" else "Uploading: $progress%", Modifier.padding(horizontal = 16.dp))
        TextButton(onClick = viewModel::cancelOperation) { Text("Cancel") }
    }
    state.error?.let { error ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(error, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
            TextButton(onClick = viewModel::clearError) { Text("Dismiss") }
        }
    }
}

private sealed interface Thumbnail {
    data object Loading : Thumbnail
    data class Ready(val bitmap: Bitmap) : Thumbnail
    data object Failed : Thumbnail
}

@Composable
private fun CloudThumbnail(drawing: CloudDrawing, viewModel: CloudDrawingViewModel, modifier: Modifier) {
    var retry by remember(drawing.storagePath) { mutableIntStateOf(0) }
    val thumbnail by produceState<Thumbnail>(Thumbnail.Loading, drawing.storagePath, retry) {
        value = Thumbnail.Loading
        value = try { Thumbnail.Ready(viewModel.thumbnail(drawing)) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { Thumbnail.Failed }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        when (val image = thumbnail) {
            Thumbnail.Loading -> CircularProgressIndicator(Modifier.size(24.dp))
            Thumbnail.Failed -> TextButton(onClick = { retry++ }) { Text("Retry preview") }
            is Thumbnail.Ready -> Image(image.bitmap.asImageBitmap(), drawing.title,
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        }
    }
}
