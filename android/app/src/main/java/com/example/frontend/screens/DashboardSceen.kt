
package com.example.frontend.screens

import android.util.Log

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import com.example.frontend.navigation.AppNavigation
import com.example.frontend.components.TopBar
import com.example.frontend.components.TerrariumCard
import com.example.frontend.data.SensorReading
import com.example.frontend.data.SensorRepository
import com.example.frontend.data.Terrarium
import com.example.frontend.data.TerrariumRepository
import com.example.frontend.ui.theme.LocalAppColors
import kotlinx.coroutines.delay
import com.example.frontend.data.LivestreamRepository

@Composable
fun DashboardScreen(
    onSettingsClick: () -> Unit = {},
    onLogoutClick: () -> Unit = {},
    onTerrariumClick: (String) -> Unit = {},
    onProfileClick: () -> Unit = {},
    previewSensors: List<SensorReading>? = null
) {
    var sensors by remember {
        mutableStateOf<List<SensorReading>>(emptyList())
    }

    var terrariums by remember {
        mutableStateOf<List<Terrarium>>(emptyList())
    }

    var showCreateDialog by remember {
        mutableStateOf(false)
    }

    var terrariumName by remember {
        mutableStateOf("")
    }

    var errorMessage by remember {
        mutableStateOf<String?>(null)
    }

    var nameLimitWarning by remember {
        mutableStateOf(false)
    }

    var isCreating by remember {
        mutableStateOf(false)
    }

    val terrariumRepository = remember {
        TerrariumRepository()
    }

    val sensorRepository = remember {
        SensorRepository()
    }

    val livestreamRepository = remember {
        LivestreamRepository()
    }

    var livestreamBaseUrl by remember {
        mutableStateOf("")
    }


    // ---------------------------------------------------------
    // FIRESTORE LISTENERS
    // ---------------------------------------------------------

    if (previewSensors == null) {

        DisposableEffect(terrariumRepository) {
            val terrariumListener =
                terrariumRepository.listenToTerrariums(
                    onUpdate = { updatedTerrariums ->
                        terrariums = updatedTerrariums
                    },
                    onError = { error ->
                        errorMessage = error.message
                    }
                )

            onDispose {
                terrariumListener.remove()
            }
        }

        DisposableEffect(livestreamRepository) {
            val livestreamListener =
                livestreamRepository.listenToServerBaseUrl(
                    onUpdate = { baseUrl ->
                        livestreamBaseUrl = baseUrl
                    },
                    onError = { error ->
                        Log.e(
                            "DashboardScreen",
                            "Livestream server URL listener failed",
                            error
                        )
                    }
                )

            onDispose {
                livestreamListener.remove()
            }
        }

        DisposableEffect(sensorRepository) {
            val sensorListener =
                sensorRepository.listenToLatest(
                    onUpdate = { readings ->
                        sensors = readings

                        Log.d(
                            "DashboardScreen",
                            "Received ${readings.size} sensors"
                        )

                        readings.forEach { sensor ->
                            Log.d(
                                "DashboardScreen",
                                "Sensor ${sensor.id}, terrariumId: ${sensor.terrariumId}"
                            )
                        }
                    },
                    onError = { error ->
                        Log.e(
                            "DashboardScreen",
                            "Sensor listener failed",
                            error
                        )
                        errorMessage = error.message
                    }
                )

            onDispose {
                sensorListener.remove()
            }
        }
    }

    // ---------------------------------------------------------
    // DISPLAY DATA
    // ---------------------------------------------------------

    val displayedSensors = previewSensors ?: sensors

    val displayedTerrariums = if (previewSensors != null) {
        displayedSensors
            .groupBy { it.terrariumId }
            .map { (id, _) ->
                Terrarium(id = id, name = id)
            }
    } else {
        terrariums
    }

    // ---------------------------------------------------------
    // DASHBOARD
    // ---------------------------------------------------------

    Scaffold(
        containerColor = LocalAppColors.current.dashboardBackground,
        topBar = {
            TopBar(
                onTerrariumClick = onTerrariumClick
            )
        }
    ) { innerPadding ->

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {

            // HEADER

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "My Terrariums",
                        style = MaterialTheme.typography.titleLarge
                    )

                    TextButton(
                        onClick = {
                            terrariumName = ""
                            errorMessage = null
                            nameLimitWarning = false
                            showCreateDialog = true
                        },
                        colors = ButtonDefaults.textButtonColors(
                            containerColor = LocalAppColors.current.actionButton,
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("+ Add Terrarium")
                    }
                }
            }

            // TERRARIUM LIST

            items(
                items = displayedTerrariums,
                key = { it.id }
            ) { terrarium ->

                var showDeleteConfirmation by remember(terrarium.id) {
                    mutableStateOf(false)
                }

                var isDeleting by remember(terrarium.id) {
                    mutableStateOf(false)
                }

                Log.d(
                    "DashboardScreen",
                    "Terrarium: ${terrarium.name}, ID: ${terrarium.id}"
                )

                val terrariumSensors = displayedSensors.filter {
                    it.terrariumId == terrarium.id
                }

                var showSensorWarning by remember(terrarium.id) {
                    mutableStateOf(false)
                }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    TerrariumCard(
                        terrariumName = terrarium.name,
                        readings = terrariumSensors,
                        modifier = Modifier.fillMaxWidth(),

                        // Resolve live HLS URL from the server base URL + this terrarium's camera path.
                        livestreamUrl = terrarium.livestreamPath
                            .takeIf { it.isNotBlank() }
                            ?.let { path ->
                                LivestreamRepository.buildHlsUrl(livestreamBaseUrl, path)
                            }
                            ?.takeIf { it.isNotBlank() },

                        onClick = {
                            onTerrariumClick(terrarium.id)
                        },

                        onDeleteClick = {
                            if (terrariumSensors.isNotEmpty()) {
                                showSensorWarning = true
                            } else {
                                showDeleteConfirmation = true
                            }
                        },

                        onRenameSensor = { sensorId, newName ->
                            sensorRepository.renameSensor(
                                terrariumId = terrarium.id,
                                sensorId = sensorId,
                                newName = newName,
                                onSuccess = {
                                    Log.d(
                                        "Dashboard",
                                        "Sensor renamed successfully"
                                    )
                                },
                                onError = { exception ->
                                    Log.e(
                                        "Dashboard",
                                        "Failed to rename sensor",
                                        exception
                                    )
                                }
                            )
                        }
                    )
                }

                // DELETE CONFIRMATION DIALOG

                // SENSOR WARNING DIALOG

                if (showSensorWarning) {
                    AlertDialog(
                        onDismissRequest = {
                            showSensorWarning = false
                        },
                        title = {
                            Text("Sensors Still Connected")
                        },
                        text = {
                            Text(
                                "This terrarium still has sensors registered to it. " +
                                        "Please deregister and remove all sensors before deleting the terrarium."
                            )
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    showSensorWarning = false
                                }
                            ) {
                                Text("OK")
                            }
                        }
                    )
                }

                if (showDeleteConfirmation) {
                    AlertDialog(
                        onDismissRequest = {
                            if (!isDeleting) {
                                showDeleteConfirmation = false
                            }
                        },
                        title = {
                            Text("Delete Terrarium")
                        },
                        text = {
                            Text(
                                "Are you sure you want to delete \"${terrarium.name}\"? " +
                                        "This action cannot be undone."
                            )
                        },
                        confirmButton = {
                            TextButton(
                                enabled = !isDeleting,
                                onClick = {
                                    isDeleting = true

                                    terrariumRepository.deleteTerrarium(
                                        terrariumId = terrarium.id,
                                        onSuccess = {
                                            isDeleting = false
                                            showDeleteConfirmation = false
                                        },
                                        onError = { exception ->
                                            isDeleting = false
                                            errorMessage = exception.message
                                                ?: "Failed to delete terrarium."
                                            showDeleteConfirmation = false
                                        }
                                    )
                                }
                            ) {
                                if (isDeleting) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Text(
                                        "Delete",
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        },
                        dismissButton = {
                            TextButton(
                                enabled = !isDeleting,
                                onClick = {
                                    showDeleteConfirmation = false
                                }
                            ) {
                                Text("Cancel")
                            }
                        }
                    )
                }
            }
        }
    }

    // ---------------------------------------------------------
    // CREATE TERRARIUM DIALOG
    // ---------------------------------------------------------

    if (showCreateDialog) {
        AlertDialog(
            onDismissRequest = {
                if (!isCreating) {
                    showCreateDialog = false
                }
            },
            title = {
                Text("Create Terrarium")
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Enter a name for your new terrarium.")

                    OutlinedTextField(
                        value = terrariumName,
                        onValueChange = { newText ->
                            if (newText.length <= 30) {
                                terrariumName = newText
                                errorMessage = null
                            } else {
                                nameLimitWarning = true
                            }
                        },
                        label = {
                            Text("Terrarium Name")
                        },
                        singleLine = true,
                        enabled = !isCreating
                    )

                    if (nameLimitWarning) {
                        Text(
                            text = "Maximum of 30 characters.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )

                        LaunchedEffect(nameLimitWarning) {
                            delay(2000)
                            nameLimitWarning = false
                        }
                    }

                    errorMessage?.let {
                        Text(
                            text = it,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = terrariumName.isNotBlank() && !isCreating,
                    onClick = {
                        isCreating = true
                        errorMessage = null

                        terrariumRepository.createTerrarium(
                            name = terrariumName.trim(),
                            onSuccess = {
                                isCreating = false
                                showCreateDialog = false
                                terrariumName = ""
                            },
                            onError = { error ->
                                isCreating = false
                                errorMessage = error.message
                                    ?: "Failed to create terrarium."
                            }
                        )
                    }
                ) {
                    if (isCreating) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text("Create")
                    }
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isCreating,
                    onClick = {
                        showCreateDialog = false
                    }
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}
