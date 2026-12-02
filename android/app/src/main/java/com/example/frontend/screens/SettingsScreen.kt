package com.example.frontend.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import kotlinx.coroutines.delay

import com.example.frontend.components.TopBar
import com.example.frontend.data.UserRepository
import com.example.frontend.ui.theme.LocalAppColors
import com.example.frontend.ui.theme.ThemeMode
import com.example.frontend.ui.theme.ThemePreferenceStore
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.UserProfileChangeRequest
import com.example.frontend.data.SensorRepository

@Composable
fun SettingsScreen(
    onLogoutClick: () -> Unit = {},
    onTerrariumClick: (String) -> Unit = {},
    onApplicationInfoClick: () -> Unit = {}
) {
    val context = LocalContext.current
    val selectedThemeMode = ThemePreferenceStore.themeMode
    val auth = remember { FirebaseAuth.getInstance() }
    val userRepository = remember { UserRepository() }

    val firebaseUser = auth.currentUser
    val userId = firebaseUser?.uid ?: ""

    var showProfileDialog by remember { mutableStateOf(false) }
    var showPasswordDialog by remember { mutableStateOf(false) }

    var email by remember {
        mutableStateOf(firebaseUser?.email ?: "")
    }

    var displayName by remember {
        mutableStateOf(firebaseUser?.displayName ?: "")
    }

    var editedDisplayName by remember { mutableStateOf("") }

    var profileLoading by remember { mutableStateOf(false) }
    var profileError by remember { mutableStateOf<String?>(null) }
    var profileSuccess by remember { mutableStateOf<String?>(null) }

    // Password change state
    var currentPassword by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }

    var passwordLoading by remember { mutableStateOf(false) }
    var passwordError by remember { mutableStateOf<String?>(null) }
    var passwordSuccess by remember { mutableStateOf<String?>(null) }

    // Character limit warnings
    var displayNameLimitWarning by remember { mutableStateOf(false) }
    var currentPasswordLimitWarning by remember { mutableStateOf(false) }
    var newPasswordLimitWarning by remember { mutableStateOf(false) }
    var confirmPasswordLimitWarning by remember { mutableStateOf(false) }

    // Alert preferences
    var alertsEnabled by remember { mutableStateOf(true) }
    var pushNotifications by remember { mutableStateOf(true) }
    var alertPreferenceError by remember { mutableStateOf<String?>(null) }

    val sensorRepository = remember { SensorRepository() }

    // Listen for Firestore profile changes.
    DisposableEffect(userId) {
        if (userId.isNotBlank()) {
            val registration = userRepository.listenToUser(
                uid = userId,
                onUserChanged = { profile ->
                    if (profile != null) {
                        email = profile.email
                        displayName = profile.displayName
                    }
                },
                onError = { error ->
                    profileError = error
                }
            )

            onDispose {
                registration.remove()
            }
        } else {
            onDispose { }
        }
    }

    DisposableEffect(userId) {
        if (userId.isNotBlank()) {
            val registration = sensorRepository.listenToAlertPreference(
                onUpdate = { enabled ->
                    alertsEnabled = enabled
                },
                onError = { error ->
                    alertPreferenceError = error.message
                }
            )

            onDispose {
                registration.remove()
            }
        } else {
            onDispose { }
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier.fillMaxSize()
        ) {
            TopBar(
                onTerrariumClick = onTerrariumClick
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {

                // HEADING
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Settings",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold
                    )

                    Text(
                        text = "Manage your account and application preferences.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // ACCOUNT
                SettingsSection(title = "Account") {

                    SettingsAction(
                        title = "Profile Information",
                        description = "View and manage your account information",
                        buttonText = "Manage"
                    ) {
                        editedDisplayName = displayName
                        profileError = null
                        profileSuccess = null
                        showProfileDialog = true
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    SettingsAction(
                        title = "Change Password",
                        description = "Update your account password",
                        buttonText = "Change"
                    ) {
                        currentPassword = ""
                        newPassword = ""
                        confirmPassword = ""
                        passwordError = null
                        passwordSuccess = null
                        showPasswordDialog = true
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    SettingsAction(
                        title = "Sign Out",
                        description = "Sign out of your account",
                        buttonText = "Sign Out"
                    ) {
                        onLogoutClick()
                    }
                }

                // APPEARANCE
                SettingsSection(title = "Appearance") {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column {
                            Text(
                                text = "Theme",
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "Match your phone's dark mode or pick Light/Dark manually",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ThemeMode.entries.forEach { mode ->
                                val isSelected = selectedThemeMode == mode
                                OutlinedButton(
                                    onClick = { ThemePreferenceStore.update(context, mode) },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(vertical = 8.dp, horizontal = 6.dp),
                                    border = BorderStroke(
                                        width = if (isSelected) 1.5.dp else 1.dp,
                                        color = if (isSelected) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.outlineVariant
                                        }
                                    ),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = if (isSelected) {
                                            LocalAppColors.current.actionButton
                                        } else {
                                            MaterialTheme.colorScheme.surface
                                        },
                                        contentColor = if (isSelected) {
                                            Color.White
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        }
                                    )
                                ) {
                                    Text(
                                        text = mode.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }
                }

                // GENERAL
                SettingsSection(title = "General") {

                    SettingsToggle(
                        title = "Enable Alerts",
                        description = "Enable or disable all terrarium alerts",
                        checked = alertsEnabled,
                        onCheckedChange = { enabled ->
                            alertPreferenceError = null

                            sensorRepository.setAlertsEnabled(
                                enabled = enabled,
                                onSuccess = {
                                    alertsEnabled = enabled
                                },
                                onError = { error ->
                                    alertPreferenceError =
                                        error.message ?: "Unable to update alert settings."
                                }
                            )
                        }
                    )

                    if (!alertPreferenceError.isNullOrBlank()) {
                        Text(
                            text = alertPreferenceError!!,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    SettingsAction(
                        title = "Application Information",
                        description = "View application version and information",
                        buttonText = "View"
                    ) {
                        onApplicationInfoClick()
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }

    // PROFILE INFORMATION DIALOG
    if (showProfileDialog) {
        AlertDialog(
            onDismissRequest = {
                if (!profileLoading) {
                    showProfileDialog = false
                }
            },
            title = {
                Text("Profile Information")
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    OutlinedTextField(
                        value = email,
                        onValueChange = {},
                        readOnly = true,
                        enabled = false,
                        label = { Text("Email Address") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )

                    OutlinedTextField(
                        value = editedDisplayName,
                        onValueChange = { newText ->
                            if (newText.length <= 99) {
                                editedDisplayName = newText
                                profileError = null
                                profileSuccess = null
                            } else {
                                displayNameLimitWarning = true
                            }
                        },
                        label = { Text("Display Name") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        enabled = !profileLoading
                    )

                    if (displayNameLimitWarning) {
                        Text(
                            text = "Maximum of 99 characters.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )

                        LaunchedEffect(displayNameLimitWarning) {
                            delay(2000)
                            displayNameLimitWarning = false
                        }
                    }

                    if (!profileError.isNullOrBlank()) {
                        Text(
                            text = profileError!!,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }

                    if (!profileSuccess.isNullOrBlank()) {
                        Text(
                            text = profileSuccess!!,
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = editedDisplayName.isNotBlank() &&
                            editedDisplayName.trim() != displayName &&
                            !profileLoading,
                    onClick = {
                        val newName = editedDisplayName.trim()

                        if (userId.isBlank()) {
                            profileError = "No signed-in user was found."
                            return@TextButton
                        }

                        profileLoading = true
                        profileError = null
                        profileSuccess = null

                        userRepository.updateUser(
                            uid = userId,
                            displayName = newName,
                            onSuccess = {
                                val updates =
                                    UserProfileChangeRequest.Builder()
                                        .setDisplayName(newName)
                                        .build()

                                auth.currentUser?.updateProfile(updates)
                                    ?.addOnCompleteListener { task ->
                                        profileLoading = false

                                        if (task.isSuccessful) {
                                            displayName = newName
                                            profileSuccess =
                                                "Display name updated successfully."
                                        } else {
                                            displayName = newName
                                            profileError =
                                                "Firestore was updated, but the Authentication profile could not be updated."
                                        }
                                    } ?: run {
                                    profileLoading = false
                                    displayName = newName
                                    profileError =
                                        "Firestore was updated, but the Authentication user was unavailable."
                                }
                            },
                            onError = { error ->
                                profileLoading = false
                                profileError = error
                            }
                        )
                    }
                ) {
                    if (profileLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text("Save", color = MaterialTheme.colorScheme.primary)
                    }
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !profileLoading,
                    onClick = {
                        showProfileDialog = false
                        profileError = null
                        profileSuccess = null
                    }
                ) {
                    Text("Close")
                }
            }
        )
    }

    // CHANGE PASSWORD DIALOG
    if (showPasswordDialog) {
        AlertDialog(
            onDismissRequest = {
                if (!passwordLoading) {
                    showPasswordDialog = false
                }
            },
            title = {
                Text("Change Password")
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {

                    OutlinedTextField(
                        value = currentPassword,
                        onValueChange = { newText ->
                            if (newText.length <= 99) {
                                currentPassword = newText
                                passwordError = null
                                passwordSuccess = null
                            } else {
                                currentPasswordLimitWarning = true
                            }
                        },
                        label = { Text("Current Password") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        enabled = !passwordLoading
                    )

                    if (currentPasswordLimitWarning) {
                        Text(
                            text = "Maximum of 99 characters.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )

                        LaunchedEffect(currentPasswordLimitWarning) {
                            delay(2000)
                            currentPasswordLimitWarning = false
                        }
                    }

                    OutlinedTextField(
                        value = newPassword,
                        onValueChange = { newText ->
                            if (newText.length <= 99) {
                                newPassword = newText
                                passwordError = null
                                passwordSuccess = null
                            } else {
                                newPasswordLimitWarning = true
                            }
                        },
                        label = { Text("New Password") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        enabled = !passwordLoading
                    )

                    if (newPasswordLimitWarning) {
                        Text(
                            text = "Maximum of 99 characters.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )

                        LaunchedEffect(newPasswordLimitWarning) {
                            delay(2000)
                            newPasswordLimitWarning = false
                        }
                    }

                    OutlinedTextField(
                        value = confirmPassword,
                        onValueChange = { newText ->
                            if (newText.length <= 99) {
                                confirmPassword = newText
                                passwordError = null
                                passwordSuccess = null
                            } else {
                                confirmPasswordLimitWarning = true
                            }
                        },
                        label = { Text("Confirm New Password") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        enabled = !passwordLoading
                    )

                    if (confirmPasswordLimitWarning) {
                        Text(
                            text = "Maximum of 99 characters.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )

                        LaunchedEffect(confirmPasswordLimitWarning) {
                            delay(2000)
                            confirmPasswordLimitWarning = false
                        }
                    }

                    if (!passwordError.isNullOrBlank()) {
                        Text(
                            text = passwordError!!,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }

                    if (!passwordSuccess.isNullOrBlank()) {
                        Text(
                            text = passwordSuccess!!,
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !passwordLoading,
                    onClick = {

                        // Validate input
                        if (currentPassword.isBlank()) {
                            passwordError = "Enter your current password."
                            return@TextButton
                        }

                        if (newPassword.length < 6) {
                            passwordError =
                                "Your new password must contain at least 6 characters."
                            return@TextButton
                        }

                        if (newPassword != confirmPassword) {
                            passwordError = "The new passwords do not match."
                            return@TextButton
                        }

                        if (currentPassword == newPassword) {
                            passwordError =
                                "Your new password must be different from your current password."
                            return@TextButton
                        }

                        val user = auth.currentUser

                        if (user == null || user.email.isNullOrBlank()) {
                            passwordError =
                                "No signed-in email/password account was found."
                            return@TextButton
                        }

                        passwordLoading = true
                        passwordError = null
                        passwordSuccess = null

                        // Reauthenticate the user with their current password.
                        val credential = EmailAuthProvider.getCredential(
                            user.email!!,
                            currentPassword
                        )

                        user.reauthenticate(credential)
                            .addOnCompleteListener { reauthenticationTask ->

                                if (!reauthenticationTask.isSuccessful) {
                                    passwordLoading = false
                                    passwordError =
                                        "Current password is incorrect or authentication failed."

                                } else {

                                    // Update Firebase Authentication password.
                                    user.updatePassword(newPassword)
                                        .addOnCompleteListener { updateTask ->

                                            passwordLoading = false

                                            if (updateTask.isSuccessful) {
                                                passwordSuccess =
                                                    "Your password was updated successfully."

                                                currentPassword = ""
                                                newPassword = ""
                                                confirmPassword = ""
                                            } else {
                                                passwordError =
                                                    updateTask.exception?.localizedMessage
                                                        ?: "Unable to update your password."
                                            }
                                        }
                                }
                            }
                    }
                ) {
                    if (passwordLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text("Save", color = MaterialTheme.colorScheme.primary)
                    }
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !passwordLoading,
                    onClick = {
                        showPasswordDialog = false
                        currentPassword = ""
                        newPassword = ""
                        confirmPassword = ""
                        passwordError = null
                        passwordSuccess = null
                    }
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun SettingsSection(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Bold
        )

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainer
            )
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content
            )
        }
    }
}

@Composable
private fun SettingsToggle(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )

            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = LocalAppColors.current.actionButton
            )
        )
    }
}

@Composable
private fun SettingsAction(
    title: String,
    description: String,
    buttonText: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium
            )

            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        TextButton(onClick = onClick) {
            Text(
                text = buttonText,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}