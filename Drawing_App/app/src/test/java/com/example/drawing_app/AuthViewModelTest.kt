package com.example.drawing_app

import androidx.lifecycle.ViewModelStore
import com.example.drawing_app.auth.Account
import com.example.drawing_app.auth.AuthRepository
import com.example.drawing_app.auth.AuthViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AuthViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val store = ViewModelStore()

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { store.clear(); Dispatchers.resetMain() }

    private fun model(repository: FakeAuth): AuthViewModel =
        AuthViewModel(repository).also { store.put("auth", it) }

    @Test fun restoredSessionAndSignOutUpdateAccount() = runTest(dispatcher) {
        val repository = FakeAuth()
        repository.accounts.value = Account("uid", "person@example.com")
        val vm = model(repository)
        advanceUntilIdle()
        assertEquals("person@example.com", vm.state.value.account?.email)
        assertFalse(vm.state.value.initializing)
        vm.signOut()
        advanceUntilIdle()
        assertNull(vm.state.value.account)
    }

    @Test fun signUpTrimsEmailButPreservesPasswordAndRejectsDuplicateSubmits() = runTest(dispatcher) {
        val repository = FakeAuth()
        repository.gate = CompletableDeferred()
        val vm = model(repository)
        advanceUntilIdle()
        vm.submit(" person@example.com ", " secret ", true)
        vm.submit("other@example.com", "another", true)
        advanceUntilIdle()
        assertTrue(vm.state.value.busy)
        assertEquals(1, repository.calls)
        assertEquals("person@example.com", repository.email)
        assertEquals(" secret ", repository.password)
        assertTrue(repository.created)
        repository.gate?.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.state.value.busy)
        assertEquals("person@example.com", vm.state.value.account?.email)
    }

    @Test fun invalidInputDoesNotCallFirebase() = runTest(dispatcher) {
        val repository = FakeAuth()
        val vm = model(repository)
        advanceUntilIdle()
        vm.submit("", "", true)
        assertNotNull(vm.state.value.error)
        vm.submit("person@example.com", "123", true)
        assertNotNull(vm.state.value.error)
        assertEquals(0, repository.calls)
    }

    @Test fun failedSignInAllowsRetryAndDoesNotApplySignUpPasswordMinimum() = runTest(dispatcher) {
        val repository = FakeAuth()
        repository.fail = true
        val vm = model(repository)
        advanceUntilIdle()
        vm.submit("person@example.com", "123", false)
        advanceUntilIdle()
        assertNotNull(vm.state.value.error)
        assertFalse(vm.state.value.busy)
        assertNull(vm.state.value.account)
        repository.fail = false
        vm.submit("person@example.com", "123", false)
        advanceUntilIdle()
        assertNull(vm.state.value.error)
        assertNotNull(vm.state.value.account)
        assertFalse(repository.created)
        assertEquals(2, repository.calls)
    }

    private class FakeAuth : AuthRepository {
        override val accounts = MutableStateFlow<Account?>(null)
        var calls = 0
        var email = ""
        var password = ""
        var created = false
        var fail = false
        var gate: CompletableDeferred<Unit>? = null
        override suspend fun signUp(email: String, password: String) {
            created = true
            authenticate(email, password)
        }
        override suspend fun signIn(email: String, password: String) {
            created = false
            authenticate(email, password)
        }
        private suspend fun authenticate(email: String, password: String) {
            calls++
            this.email = email
            this.password = password
            gate?.await()
            if (fail) throw IllegalStateException("test failure")
            accounts.value = Account("uid", email)
        }
        override fun signOut() { accounts.value = null }
    }
}
