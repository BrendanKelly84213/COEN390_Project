
package com.example.frontend.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

import com.example.frontend.data.SensorReading
import com.example.frontend.ui.theme.LocalAppColors

@Composable
fun TerrariumCard(
    terrariumName: String,
    readings: List<SensorReading>,
    modifier: Modifier = Modifier,
    onClick: () -> Unit = {},
    onDeleteClick: () -> Unit = {},
    onRenameSensor: (String, String) -> Unit = { _, _ -> },
    livestreamUrl: String? = null
) {
    var sensorToRename by remember {
        mutableStateOf<SensorReading?>(null)
    }

    var editedName by remember {
        mutableStateOf("")
    }

    Card(
        modifier = modifier,
        onClick = onClick,
        colors = CardDefaults.cardColors(
            containerColor = LocalAppColors.current.terrariumCardBackground
        )
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {

            // Terrarium title
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = terrariumName,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f)
                )

                IconButton(
                    onClick = onDeleteClick,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Delete Terrarium",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // Actual livestream preview.
            // Only shown for the terrarium assigned to the camera.
            if (!livestreamUrl.isNullOrBlank()) {
                LivestreamPlayer(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(150.dp),
                    streamUrl = livestreamUrl,
                    onExpandClick = onClick
                )
            }

            // Individual sensor cards
            if (readings.isEmpty()) {
                Text(
                    text = "No sensors connected yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            } else {
                HorizontalDivider()

                val readingRows = remember(readings) { readings.chunked(2) }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    readingRows.forEach { rowSensors ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            rowSensors.forEach { sensor ->
                                Card(
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.surface
                                    )
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {

                                        // Sensor name and edit button
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = sensor.displayName.ifBlank {
                                                    "no-name"
                                                },
                                                style = MaterialTheme.typography.titleMedium,
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.weight(1f)
                                            )

                                            IconButton(
                                                onClick = {
                                                    sensorToRename = sensor
                                                    editedName = sensor.displayName
                                                },
                                                modifier = Modifier.size(32.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Edit,
                                                    contentDescription = "Rename sensor",
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }

                                        Text(
                                            text = sensor.functionLabel,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )

                                        if (sensor.model.isNotBlank() &&
                                            !sensor.model.equals(sensor.functionLabel, ignoreCase = true)
                                        ) {
                                            Text(
                                                text = sensor.model,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }

                                        HorizontalDivider()

                                        // Temperature
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Thermostat,
                                                contentDescription = "Temperature",
                                                tint = Color(0xFFD97706)
                                            )

                                            Text(
                                                text = "%.1f°C".format(sensor.temperatureC),
                                                style = MaterialTheme.typography.bodyMedium
                                            )
                                        }

                                        // Humidity
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.WaterDrop,
                                                contentDescription = "Humidity",
                                                tint = Color(0xFF0284C7)
                                            )

                                            Text(
                                                text = "%.1f%%".format(sensor.humidityPct),
                                                style = MaterialTheme.typography.bodyMedium
                                            )
                                        }
                                    }
                                }
                            }
                            if (rowSensors.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }

    // Rename sensor dialog
    sensorToRename?.let { sensor ->
        AlertDialog(
            onDismissRequest = {
                sensorToRename = null
            },
            title = {
                Text("Rename Sensor")
            },
            text = {
                Column {
                    Text(
                        text = "Enter a name for ${sensor.id}",
                        style = MaterialTheme.typography.bodyMedium
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedTextField(
                        value = editedName,
                        onValueChange = { editedName = it },
                        label = { Text("Sensor name") },
                        placeholder = {
                            Text("e.g. Heatpad, Left Side")
                        },
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRenameSensor(
                            sensor.id,
                            editedName.trim()
                        )
                        sensorToRename = null
                    },
                    enabled = editedName.isNotBlank()
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        sensorToRename = null
                    }
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}
