package com.example.drawing_app.cloud

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.drawing_app.auth.Account
import com.example.drawing_app.auth.AuthRepository
import com.example.drawing_app.auth.FirebaseAuthRepository
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.storage.StorageException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

data class CloudFeed(
    val items: List<CloudDrawing> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null
)

data class CloudUiState(
    val account: Account? = null,
    val category: CloudCategory = CloudCategory.OWN,
    val feeds: Map<CloudCategory, CloudFeed> = CloudCategory.entries.associateWith { CloudFeed() },
    val busy: Boolean = false,
    val progress: Int? = null,
    val message: String? = null,
    val error: String? = null,
    val openedImage: Bitmap? = null
)

class CloudDrawingViewModel(
    auth: AuthRepository,
    private val repository: CloudDrawingRepository
) : ViewModel() {
    private val _state = MutableStateFlow(CloudUiState())
    val state = _state.asStateFlow()
    private var watches: Job? = null
    private var operation: Job? = null
    private var generation = 0
    private val thumbnails = LinkedHashMap<String, Bitmap>()
    private val downloads = Semaphore(3)

    init {
        viewModelScope.launch {
            auth.accounts.distinctUntilChanged().collect { account ->
                generation++
                operation?.cancel()
                watches?.cancel()
                thumbnails.clear()
                _state.value = CloudUiState(account = account)
                if (account != null) listen(account)
            }
        }
    }

    fun selectCategory(category: CloudCategory) { _state.update { it.copy(category = category, error = null) } }
    fun clearMessage() { _state.update { it.copy(message = null) } }
    fun clearError() { _state.update { it.copy(error = null) } }
    fun consumeOpenedImage() { _state.update { it.copy(openedImage = null) } }
    fun cancelOperation() {
        operation?.cancel()
        _state.update { it.copy(error = "Cancelled. Refresh the gallery before retrying; a pending change may still finish.") }
    }

    fun retry() {
        val account = _state.value.account ?: return
        watches?.cancel()
        listen(account)
    }

    private fun listen(account: Account) {
        val session = generation
        _state.update { it.copy(feeds = CloudCategory.entries.associateWith { CloudFeed() }) }
        watches = viewModelScope.launch {
            supervisorScope {
                CloudCategory.entries.forEach { category ->
                    launch {
                        val timeout = launch {
                            delay(20_000)
                            updateFeed(session, category, CloudFeed(loading = false,
                                error = "Still connecting. Check your internet connection and tap Retry."))
                        }
                        try {
                            repository.watch(account, category).collect { items ->
                                timeout.cancel()
                                updateFeed(session, category, CloudFeed(items, loading = false))
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            updateFeed(session, category, CloudFeed(loading = false, error = cloudError(e)))
                        } finally { timeout.cancel() }
                    }
                }
            }
        }
    }

    private fun updateFeed(session: Int, category: CloudCategory, feed: CloudFeed) {
        if (session == generation) {
            _state.update { it.copy(feeds = it.feeds + (category to feed)) }
        }
    }

    fun upload(bitmap: Bitmap, title: String) {
        if (title.trim().length !in 1..100) {
            _state.update { it.copy(error = "Enter a title of 1–100 characters.") }
            return
        }
        act { account, session ->
            repository.upload(account, bitmap, title.trim()) { percent ->
                if (session == generation) _state.update { it.copy(progress = percent.coerceIn(0, 100)) }
            }
            if (session == generation) _state.update { it.copy(message = "Saved to cloud") }
        }
    }

    fun share(drawing: CloudDrawing, email: String) {
        val account = _state.value.account ?: return
        recipientError(email, account.email)?.let { error ->
            _state.update { it.copy(error = error) }
            return
        }
        act { user, session ->
            repository.share(user, drawing, normalizedEmail(email))
            if (session == generation) _state.update { it.copy(message = "Shared with ${normalizedEmail(email)}") }
        }
    }

    fun unshare(drawing: CloudDrawing) = act { account, session ->
        repository.unshare(account, drawing)
        if (session == generation) {
            _state.update { state -> state.copy(
                message = "Drawing unshared",
                feeds = state.feeds + (CloudCategory.SENT to state.feeds.getValue(CloudCategory.SENT)
                    .let { it.copy(items = it.items.filterNot { item -> item.id == drawing.id }) })
            ) }
        }
    }

    fun open(drawing: CloudDrawing) = act { account, session ->
        val bitmap = repository.download(account, drawing, thumbnail = false)
        if (session == generation) _state.update { it.copy(openedImage = bitmap) }
    }

    suspend fun thumbnail(drawing: CloudDrawing): Bitmap = downloads.withPermit {
        val account = _state.value.account ?: throw CancellationException("Signed out")
        val session = generation
        thumbnails[drawing.storagePath]?.let { return@withPermit it }
        val image = repository.download(account, drawing, thumbnail = true)
        if (session != generation) throw CancellationException("Account changed")
        thumbnails[drawing.storagePath] = image
        // At most twelve <=512px thumbnails; the cache never survives an account switch.
        while (thumbnails.size > 12) thumbnails.remove(thumbnails.keys.first())
        image
    }

    private fun act(block: suspend (Account, Int) -> Unit) {
        if (_state.value.busy) return
        val account = _state.value.account
        if (account == null) {
            _state.update { it.copy(error = "Sign in from the gallery to use cloud drawings.") }
            return
        }
        val session = generation
        _state.update { it.copy(busy = true, progress = null, error = null, message = null) }
        operation = viewModelScope.launch {
            try { withTimeout(60_000) { block(account, session) } }
            catch (e: TimeoutCancellationException) {
                if (session == generation) _state.update {
                    it.copy(error = "The request timed out. Check your connection and refresh before retrying.")
                }
            }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (session == generation) _state.update { it.copy(error = cloudError(e)) }
            } finally {
                if (session == generation) _state.update { it.copy(busy = false, progress = null) }
            }
        }
    }

    companion object {
        val factory = viewModelFactory {
            initializer { CloudDrawingViewModel(FirebaseAuthRepository(), FirebaseCloudDrawingRepository()) }
        }
    }
}

private fun cloudError(error: Exception): String = when {
    error is FirebaseFirestoreException && error.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ->
        "Cloud access denied. Check that the Firestore rules from this project are published."
    error is StorageException && error.errorCode == StorageException.ERROR_NOT_AUTHORIZED ->
        "Image access denied. This share may have been removed, or Storage rules need publishing."
    error is StorageException && error.errorCode == StorageException.ERROR_OBJECT_NOT_FOUND ->
        "This cloud image is no longer available."
    error is IllegalArgumentException || error is IllegalStateException -> error.message ?: "Cloud operation failed."
    else -> "Cloud operation failed. Check your connection and try again."
}
