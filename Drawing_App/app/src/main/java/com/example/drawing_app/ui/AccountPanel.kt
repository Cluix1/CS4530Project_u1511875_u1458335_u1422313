package com.example.drawing_app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.drawing_app.auth.AuthUiState

@Composable
fun AccountPanel(
    state: AuthUiState,
    onSubmit: (String, String, Boolean) -> Unit,
    onSignOut: () -> Unit,
    onClearError: () -> Unit
) {
    var email by rememberSaveable { mutableStateOf("") }
    // Keep passwords in memory only, never in saved instance state.
    var password by remember { mutableStateOf("") }
    var createAccount by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.account) { password = "" }

    OutlinedCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 360.dp)
                .verticalScroll(rememberScrollState()).imePadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (state.initializing) {
                Text("Checking account…")
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else if (state.account != null) {
                Text("Signed in", style = MaterialTheme.typography.titleMedium)
                Text(state.account.email, Modifier.testTag("signedInEmail"))
                OutlinedButton(onClick = onSignOut, modifier = Modifier.testTag("signOutButton")) {
                    Text("Sign Out")
                }
            } else {
                Text(if (createAccount) "Create account" else "Sign in",
                    style = MaterialTheme.typography.titleMedium)
                Text("Sign in for cloud features. You can keep drawing locally.",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it; onClearError() },
                    label = { Text("Email") },
                    singleLine = true,
                    enabled = !state.busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth().testTag("authEmail")
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it; onClearError() },
                    label = { Text("Password") },
                    singleLine = true,
                    enabled = !state.busy,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth().testTag("authPassword")
                )
                Button(
                    onClick = { onSubmit(email, password, createAccount) },
                    enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth()
                        .testTag(if (createAccount) "signUpButton" else "signInButton")
                ) { Text(if (state.busy) "Please wait…" else if (createAccount) "Sign Up" else "Sign In") }
                TextButton(
                    onClick = { createAccount = !createAccount; password = ""; onClearError() },
                    enabled = !state.busy
                ) { Text(if (createAccount) "Already have an account? Sign In" else "New here? Create account") }
                if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            state.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("authError"))
            }
        }
    }
}
