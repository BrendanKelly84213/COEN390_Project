package com.example.frontend.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.frontend.ui.theme.FrontendTheme
import kotlinx.coroutines.delay

@Composable
fun SignUpScreen(
    onSignUpClick: (String, String, String) -> Unit,
    onLoginClick: () -> Unit,
    isLoading: Boolean = false,
    errorMessage: String? = null,
    onClearError: () -> Unit = {}
) {
    var displayName by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }

    var passwordVisible by remember { mutableStateOf(false) }
    var confirmPasswordVisible by remember { mutableStateOf(false) }

    var displayNameLimitWarning by remember { mutableStateOf(false) }
    var emailLimitWarning by remember { mutableStateOf(false) }
    var passwordLimitWarning by remember { mutableStateOf(false) }
    var confirmPasswordLimitWarning by remember { mutableStateOf(false) }

    val passwordsMatch = password == confirmPassword
    val passwordValid = password.length in 6..99

    val emailValid = email.trim().contains("@") &&
            email.trim().substringAfter("@").contains(".")

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
        Text(
            text = "Monitor",
            style = MaterialTheme.typography.headlineLarge
        )

        Spacer(modifier = Modifier.height(30.dp))

        Text(
            text = "Create Account",
            style = MaterialTheme.typography.headlineMedium
        )

        Text(
            text = "Sign up to start monitoring your terrariums."
        )

        Spacer(modifier = Modifier.height(32.dp))

        // DISPLAY NAME

        OutlinedTextField(
            value = displayName,
            onValueChange = { newValue ->
                if (newValue.length <= 30) {
                    displayName = newValue
                    onClearError()
                } else {
                    displayNameLimitWarning = true
                }
            },
            label = { Text("Display Name") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            enabled = !isLoading
        )

        if (displayNameLimitWarning) {
            LaunchedEffect(displayNameLimitWarning) {
                delay(2000)
                displayNameLimitWarning = false
            }

            Text(
                "Maximum of 30 characters.",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.fillMaxWidth()
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        // EMAIL

        OutlinedTextField(
            value = email,
            onValueChange = { newValue ->
                if (newValue.length <= 30) {
                    email = newValue
                    onClearError()
                } else {
                    emailLimitWarning = true
                }
            },
            label = { Text("Email Address") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            enabled = !isLoading,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Email
            )
        )

        if (emailLimitWarning) {
            LaunchedEffect(emailLimitWarning) {
                delay(2000)
                emailLimitWarning = false
            }

            Text(
                "Maximum of 30 characters.",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.fillMaxWidth()
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        // PASSWORD

        OutlinedTextField(
            value = password,
            onValueChange = { newValue ->
                if (newValue.length <= 99) {
                    password = newValue
                    onClearError()
                } else {
                    passwordLimitWarning = true
                }
            },
            label = { Text("Password") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            enabled = !isLoading,
            visualTransformation = if (passwordVisible) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password
            ),
            trailingIcon = {
                TextButton(
                    onClick = {
                        passwordVisible = !passwordVisible
                    }
                ) {
                    Text(if (passwordVisible) "Hide" else "Show")
                }
            }
        )

        if (passwordLimitWarning) {
            LaunchedEffect(passwordLimitWarning) {
                delay(2000)
                passwordLimitWarning = false
            }

            Text(
                "Maximum of 99 characters.",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (password.isNotEmpty() && password.length < 6) {
            Text(
                text = "Password must contain at least 6 characters.",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        // CONFIRM PASSWORD

        OutlinedTextField(
            value = confirmPassword,
            onValueChange = { newValue ->
                if (newValue.length <= 99) {
                    confirmPassword = newValue
                    onClearError()
                } else {
                    confirmPasswordLimitWarning = true
                }
            },
            label = { Text("Confirm Password") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            enabled = !isLoading,
            visualTransformation = if (confirmPasswordVisible) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password
            ),
            trailingIcon = {
                TextButton(
                    onClick = {
                        confirmPasswordVisible = !confirmPasswordVisible
                    }
                ) {
                    Text(if (confirmPasswordVisible) "Hide" else "Show")
                }
            },
            isError = confirmPassword.isNotEmpty() && !passwordsMatch
        )

        if (confirmPasswordLimitWarning) {
            LaunchedEffect(confirmPasswordLimitWarning) {
                delay(2000)
                confirmPasswordLimitWarning = false
            }

            Text(
                "Maximum of 99 characters.",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (confirmPassword.isNotEmpty() && !passwordsMatch) {
            Text(
                text = "Passwords do not match.",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
            )
        }

        // ERROR MESSAGE

        if (!errorMessage.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = errorMessage,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.fillMaxWidth()
            )
        }

        Spacer(modifier = Modifier.height(24.dp))

        // SIGN UP BUTTON

        Button(
            onClick = {
                onSignUpClick(
                    email.trim(),
                    password,
                    displayName.trim()
                )
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            enabled = displayName.isNotBlank() &&
                    emailValid &&
                    passwordValid &&
                    passwordsMatch &&
                    confirmPassword.isNotEmpty() &&
                    !isLoading
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp
                )
            } else {
                Text("Sign Up")
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        TextButton(
            onClick = onLoginClick,
            enabled = !isLoading
        ) {
            Text("Already have an account? Sign In")
        }
        }
    }
}

@Preview(showBackground = true)
@Composable
fun SignUpScreenPreview() {
    FrontendTheme {
        SignUpScreen(
            onSignUpClick = { _, _, _ -> },
            onLoginClick = {}
        )
    }
}