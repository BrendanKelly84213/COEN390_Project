
package com.example.frontend.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.frontend.components.TopBar

private val SettingsGreen = Color(0xFF2E5939)
private val SettingsCardColor = Color(0xFFF5F7F4)

@Composable
fun SettingsScreen(
    onLogoutClick: () -> Unit = {}
) {
    // Account
    var showPasswordDialog by remember { mutableStateOf(false) }

    // Alert preferences
    var alertsEnabled by remember { mutableStateOf(true) }
    var pushNotifications by remember { mutableStateOf(true) }

    Column(
        modifier = Modifier.fillMaxSize()
    ) {
        // Top bar
        TopBar()

        // Scrollable settings content
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {

            // Heading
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
                    color = Color.Gray
                )
            }

            // ACCOUNT
            SettingsSection(title = "Account") {

                SettingsAction(
                    title = "Profile Information",
                    description = "View and manage your account information",
                    buttonText = "Manage"
                ) {
                    // Profile management can be connected later.
                }

                HorizontalDivider(color = Color.LightGray)

                SettingsAction(
                    title = "Change Password",
                    description = "Update your account password",
                    buttonText = "Change"
                ) {
                    showPasswordDialog = true
                }

                HorizontalDivider(color = Color.LightGray)

                SettingsAction(
                    title = "Sign Out",
                    description = "Sign out of your account",
                    buttonText = "Sign Out"
                ) {
                    onLogoutClick()
                }
            }

            // ALERTS
            SettingsSection(title = "Alerts") {

                SettingsToggle(
                    title = "Enable Alerts",
                    description = "Enable or disable all terrarium alerts",
                    checked = alertsEnabled,
                    onCheckedChange = { alertsEnabled = it }
                )

                HorizontalDivider(color = Color.LightGray)

                SettingsToggle(
                    title = "Push Notifications",
                    description = "Receive alerts through device notifications",
                    checked = pushNotifications,
                    enabled = alertsEnabled,
                    onCheckedChange = { pushNotifications = it }
                )

                HorizontalDivider(color = Color.LightGray)
            }

            // GENERAL
            SettingsSection(title = "General") {

                HorizontalDivider(color = Color.LightGray)

                SettingsAction(
                    title = "Application Information",
                    description = "View application version and information",
                    buttonText = "View"
                ) {
                    // Application information can be added later.
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }

    // CHANGE PASSWORD DIALOG
    if (showPasswordDialog) {
        var currentPassword by remember { mutableStateOf("") }
        var newPassword by remember { mutableStateOf("") }
        var confirmPassword by remember { mutableStateOf("") }

        AlertDialog(
            onDismissRequest = {
                showPasswordDialog = false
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
                        onValueChange = { currentPassword = it },
                        label = { Text("Current Password") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )

                    OutlinedTextField(
                        value = newPassword,
                        onValueChange = { newPassword = it },
                        label = { Text("New Password") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )

                    OutlinedTextField(
                        value = confirmPassword,
                        onValueChange = { confirmPassword = it },
                        label = { Text("Confirm New Password") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        // Connect Firebase password updating here.
                        showPasswordDialog = false
                    }
                ) {
                    Text("Save", color = SettingsGreen)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showPasswordDialog = false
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
            color = SettingsGreen,
            fontWeight = FontWeight.Bold
        )

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(
                containerColor = SettingsCardColor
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
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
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
                color = if (enabled) Color.DarkGray else Color.Gray
            )

            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray
            )
        }

        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = SettingsGreen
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
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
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
                color = Color.Gray
            )
        }

        TextButton(onClick = onClick) {
            Text(
                text = buttonText,
                color = SettingsGreen
            )
        }
    }
}
