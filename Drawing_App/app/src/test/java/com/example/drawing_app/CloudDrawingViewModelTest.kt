package com.example.drawing_app

import android.graphics.Bitmap
import androidx.lifecycle.ViewModelStore
import com.example.drawing_app.auth.Account
import com.example.drawing_app.auth.AuthRepository
import com.example.drawing_app.cloud.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CloudDrawingViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val store = ViewModelStore()
    private val auth = FakeAccounts()
    private val cloud = FakeCloud()

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { store.clear(); Dispatchers.resetMain() }

    private fun model() = CloudDrawingViewModel(auth, cloud).also { store.put("cloud", it) }

    @Test fun signOutClearsEveryFeedAndStopsAllListeners() = runTest(dispatcher) {
        auth.accounts.value = alice
        cloud.feed(alice, CloudCategory.OWN).value = listOf(original)
        val vm = model()
        advanceUntilIdle()
        assertEquals(listOf(original), vm.state.value.feeds.getValue(CloudCategory.OWN).items)
        assertEquals(3, cloud.listeners)
        auth.signOut()
        advanceUntilIdle()
        assertNull(vm.state.value.account)
        assertTrue(vm.state.value.feeds.values.all { it.items.isEmpty() })
        assertEquals(0, cloud.listeners)
    }

    @Test fun switchingAccountsCancelsPendingActionsAndCannotLeakOldResults() = runTest(dispatcher) {
        auth.accounts.value = alice
        val vm = model()
        runCurrent()
        cloud.gate = CompletableDeferred()
        vm.share(original, "bob@example.com")
        runCurrent()
        assertTrue(vm.state.value.busy)
        auth.accounts.value = bob
        runCurrent()
        cloud.feed(alice, CloudCategory.RECEIVED).value = listOf(original)
        cloud.gate?.complete(Unit)
        advanceUntilIdle()
        assertEquals(bob, vm.state.value.account)
        assertFalse(vm.state.value.busy)
        assertNull(vm.state.value.message)
        assertTrue(vm.state.value.feeds.values.all { it.items.isEmpty() })
        assertEquals(3, cloud.listeners)
    }

    @Test fun shareNormalizesEmailAndPreventsDuplicateSubmissions() = runTest(dispatcher) {
        auth.accounts.value = alice
        val vm = model()
        runCurrent()
        cloud.gate = CompletableDeferred()
        vm.share(original, " Bob@Example.COM ")
        vm.share(original, "charlie@example.com")
        runCurrent()
        assertEquals(listOf("bob@example.com"), cloud.recipients)
        cloud.gate?.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.state.value.busy)
        assertEquals("Shared with bob@example.com", vm.state.value.message)
    }

    @Test fun unshareRemovesOnlyThatRecipientAndKeepsOriginal() = runTest(dispatcher) {
        auth.accounts.value = alice
        val sent = original.copy(id = shareDocumentId(original.id, bob.email), receiverEmail = bob.email)
        val other = sent.copy(id = shareDocumentId(original.id, "charlie@example.com"), receiverEmail = "charlie@example.com")
        cloud.feed(alice, CloudCategory.OWN).value = listOf(original)
        cloud.feed(alice, CloudCategory.SENT).value = listOf(sent, other)
        val vm = model()
        runCurrent()
        vm.unshare(sent)
        advanceUntilIdle()
        assertEquals(listOf(sent.id), cloud.unshared)
        assertEquals(listOf(other), vm.state.value.feeds.getValue(CloudCategory.SENT).items)
        assertEquals(listOf(original), vm.state.value.feeds.getValue(CloudCategory.OWN).items)
    }

    @Test fun invalidAndSelfRecipientsDoNotCallRepository() = runTest(dispatcher) {
        auth.accounts.value = alice
        val vm = model()
        runCurrent()
        listOf("bad-email", "a/b@example.com", "ALICE@example.com").forEach {
            vm.share(original, it)
            assertNotNull(vm.state.value.error)
        }
        assertTrue(cloud.recipients.isEmpty())
    }

    @Test fun failedQueriesExposeErrorsAndRefreshReattachesListeners() = runTest(dispatcher) {
        auth.accounts.value = alice
        cloud.failQueries = true
        val vm = model()
        advanceUntilIdle()
        assertTrue(vm.state.value.feeds.values.all { !it.loading && it.error != null })
        cloud.failQueries = false
        cloud.feed(alice, CloudCategory.OWN).value = listOf(original)
        vm.retry()
        advanceUntilIdle()
        assertEquals(listOf(original), vm.state.value.feeds.getValue(CloudCategory.OWN).items)
        assertTrue(vm.state.value.feeds.values.all { it.error == null && !it.loading })
        assertEquals(3, cloud.listeners)
    }

    @Test fun timedOutShareStopsLoadingAndAllowsRetry() = runTest(dispatcher) {
        auth.accounts.value = alice
        val vm = model()
        runCurrent()
        cloud.gate = CompletableDeferred()
        vm.share(original, bob.email)
        advanceUntilIdle()
        assertFalse(vm.state.value.busy)
        assertTrue(vm.state.value.error!!.contains("timed out"))
        cloud.gate = null
        vm.share(original, bob.email)
        advanceUntilIdle()
        assertNull(vm.state.value.error)
        assertNotNull(vm.state.value.message)
    }

    @Test fun repeatedSharingUsesTheSameDocumentId() {
        assertEquals(shareDocumentId(original.id, " Bob@Example.com "), shareDocumentId(original.id, "bob@example.com"))
        assertNotEquals(shareDocumentId(original.id, "bob@example.com"), shareDocumentId(original.id, "charlie@example.com"))
    }

    private class FakeAccounts : AuthRepository {
        override val accounts = MutableStateFlow<Account?>(null)
        override suspend fun signUp(email: String, password: String) = Unit
        override suspend fun signIn(email: String, password: String) = Unit
        override fun signOut() { accounts.value = null }
    }

    private class FakeCloud : CloudDrawingRepository {
        private val feeds = mutableMapOf<Pair<String, CloudCategory>, MutableStateFlow<List<CloudDrawing>>>()
        var listeners = 0
        var failQueries = false
        var gate: CompletableDeferred<Unit>? = null
        val recipients = mutableListOf<String>()
        val unshared = mutableListOf<String>()
        fun feed(account: Account, category: CloudCategory) = feeds.getOrPut(account.uid to category) { MutableStateFlow(emptyList()) }
        override fun watch(account: Account, category: CloudCategory) = flow {
            if (failQueries) throw IllegalStateException("Query failed")
            listeners++
            try { emitAll(feed(account, category)) } finally { listeners-- }
        }
        override suspend fun upload(account: Account, bitmap: Bitmap, title: String, progress: (Int) -> Unit) = Unit
        override suspend fun share(account: Account, drawing: CloudDrawing, receiverEmail: String) {
            recipients += receiverEmail
            gate?.await()
        }
        override suspend fun unshare(account: Account, drawing: CloudDrawing) { unshared += drawing.id }
        override suspend fun download(account: Account, drawing: CloudDrawing, thumbnail: Boolean): Bitmap = error("Not used")
    }

    companion object {
        private val alice = Account("alice", "alice@example.com")
        private val bob = Account("bob", "bob@example.com")
        private val original = CloudDrawing("ABCDEFGHIJKLMNOPQRST", "ABCDEFGHIJKLMNOPQRST", "alice",
            "alice@example.com", "Mountains", "https://example.com/image.png",
            "drawings/alice/ABCDEFGHIJKLMNOPQRST/image.png", 100L)
    }
}
