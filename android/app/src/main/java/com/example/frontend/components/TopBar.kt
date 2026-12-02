
package com.example.frontend.components

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import android.util.Log

import com.example.frontend.data.SensorAlert
import com.example.frontend.data.SensorRepository
import com.example.frontend.ui.theme.LocalAppColors

@Composable
fun TopBar(
    onBackClick: (() -> Unit)? = null,
    onTerrariumClick: ((String) -> Unit)? = null,
    onSettingsClick: (() -> Unit)? = null,
    onLogoutClick: (() -> Unit)? = null
) {
    val sensorRepository = remember { SensorRepository() }

    var alertsEnabled by remember { mutableStateOf(true) }
    var alerts by remember { mutableStateOf<List<SensorAlert>>(emptyList()) }
    var showAlerts by remember { mutableStateOf(false) }

    // Listen to the saved alert preference.
    DisposableEffect(sensorRepository) {
        val preferenceListener =
            sensorRepository.listenToAlertPreference(
                onUpdate = { enabled ->
                    alertsEnabled = enabled

                    if (!enabled) {
                        alerts = emptyList()
                        showAlerts = false
                    }
                },
                onError = { error ->
                    Log.e("TopBar", "Failed to read alert preference", error)
                }
            )

        onDispose {
            preferenceListener.remove()
        }
    }

    // Only listen for alerts when alerts are enabled.
    DisposableEffect(sensorRepository, alertsEnabled) {
        if (alertsEnabled && onTerrariumClick != null) {
            val alertListener = sensorRepository.listenToAlerts(
                onUpdate = { updatedAlerts ->
                    alerts = updatedAlerts
                },
                onError = { error ->
                    Log.e("TopBar", "Failed to load alerts", error)
                }
            )

            onDispose {
                alertListener.remove()
            }
        } else {
            alerts = emptyList()
            showAlerts = false

            onDispose { }
        }
    }

    Surface(
        color = LocalAppColors.current.brandBar,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {

            // Only display the back arrow when a callback is provided.
            if (onBackClick != null) {
                IconButton(
                    onClick = onBackClick
                ) {
                    Icon(
                        imageVector = Icons.Default.ArrowBack,
                        contentDescription = "Go back",
                        tint = Color.White
                    )
                }

                Spacer(modifier = Modifier.width(4.dp))
            } else {
                Spacer(modifier = Modifier.width(10.dp))
            }

            Text(
                text = "Monitor",
                style = MaterialTheme.typography.titleLarge,
                color = Color.White
            )

            Spacer(modifier = Modifier.weight(1f))

            if (alertsEnabled && onTerrariumClick != null) {
                Box {
                    IconButton(
                        onClick = {
                            showAlerts = !showAlerts
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Default.Notifications,
                            contentDescription = "Notifications",
                            tint = Color.White
                        )

                        if (alerts.isNotEmpty()) {
                            Badge(
                                modifier = Modifier.align(Alignment.TopEnd)
                            ) {
                                Text(
                                    text = if (alerts.size > 99) {
                                        "99+"
                                    } else {
                                        alerts.size.toString()
                                    }
                                )
                            }
                        }
                    }

                    DropdownMenu(
                        expanded = showAlerts,
                        onDismissRequest = {
                            showAlerts = false
                        }
                    ) {
                        if (alerts.isEmpty()) {
                            DropdownMenuItem(
                                text = { Text("No alerts") },
                                onClick = {
                                    showAlerts = false
                                }
                            )
                        } else {
                            alerts.forEachIndexed { index, alert ->

                                DropdownMenuItem(
                                    text = {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 4.dp),
                                            verticalArrangement =
                                                Arrangement.spacedBy(3.dp)
                                        ) {
                                            Text(
                                                text = alert.terrariumName,
                                                style = MaterialTheme.typography.titleSmall
                                            )

                                            Text(
                                                text = alert.sensorName,
                                                style = MaterialTheme.typography.bodyMedium
                                            )

                                            Text(
                                                text = when (
                                                    alert.type.lowercase()
                                                ) {
                                                    "temperature" -> "Temperature Alert"
                                                    "humidity" -> "Humidity Alert"
                                                    else -> "${alert.type} Alert"
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    },
                                    onClick = {
                                        showAlerts = false

                                        sensorRepository.deleteAlert(
                                            terrariumId = alert.terrariumId,
                                            alertId = alert.id,
                                            onSuccess = {
                                                onTerrariumClick(alert.terrariumId)
                                            },
                                            onError = { error ->
                                                Log.e(
                                                    "TopBar",
                                                    "Failed to delete selected alert",
                                                    error
                                                )
                                            }
                                        )
                                    }
                                )

                                if (index < alerts.lastIndex) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(
                                            horizontal = 12.dp
                                        ),
                                        color = MaterialTheme.colorScheme.outlineVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
