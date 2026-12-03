package com.example.drawing_app.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.FirebaseAuthException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AuthUiState(
    val account: Account? = null,
    val initializing: Boolean = true,
    val busy: Boolean = false,
    val error: String? = null
)

class AuthViewModel(private val repository: AuthRepository) : ViewModel() {
    companion object {
        val factory = viewModelFactory {
            initializer { AuthViewModel(FirebaseAuthRepository()) }
        }
    }

    private val _state = MutableStateFlow(AuthUiState())
    val state = _state.asStateFlow()

    init {
        viewModelScope.launch {
            repository.accounts.collect { account ->
                _state.update { it.copy(account = account, initializing = false) }
            }
        }
    }

    fun clearError() { _state.update { it.copy(error = null) } }

    fun submit(email: String, password: String, createAccount: Boolean) {
        if (_state.value.busy || _state.value.initializing) return
        val cleanEmail = email.trim()
        val validation = when {
            cleanEmail.isBlank() || password.isEmpty() -> "Enter your email and password."
            !cleanEmail.contains('@') -> "Enter a valid email address."
            createAccount && password.length < 6 -> "Use a password with at least 6 characters."
            else -> null
        }
        if (validation != null) {
            _state.update { it.copy(error = validation) }
            return
        }
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                if (createAccount) repository.signUp(cleanEmail, password)
                else repository.signIn(cleanEmail, password)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = authErrorMessage(e)) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    fun signOut() {
        if (_state.value.busy) return
        try {
            repository.signOut()
            _state.update { it.copy(account = null, error = null) }
        } catch (e: Exception) {
            _state.update { it.copy(error = authErrorMessage(e)) }
        }
    }
}

private fun authErrorMessage(error: Exception): String = when (error) {
    is FirebaseNetworkException -> "Unable to connect. Check your internet connection and try again."
    is FirebaseTooManyRequestsException -> "Too many attempts. Please try again later."
    is FirebaseAuthException -> when (error.errorCode) {
        "ERROR_INVALID_EMAIL" -> "Enter a valid email address."
        "ERROR_EMAIL_ALREADY_IN_USE" -> "An account already uses this email. Try signing in."
        "ERROR_WEAK_PASSWORD" -> "Choose a stronger password that meets the project's password policy."
        "ERROR_OPERATION_NOT_ALLOWED" -> "Email/password sign-in must be enabled in the Firebase console."
        "ERROR_USER_DISABLED" -> "This account has been disabled."
        "ERROR_INVALID_CREDENTIAL", "ERROR_INVALID_LOGIN_CREDENTIALS",
        "ERROR_WRONG_PASSWORD", "ERROR_USER_NOT_FOUND" -> "Email or password is incorrect."
        else -> "Unable to authenticate. Please try again."
    }
    else -> "Unable to authenticate. Please try again."
}
