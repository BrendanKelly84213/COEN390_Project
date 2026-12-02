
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

    val sensorsByTerrarium = remember(displayedSensors) {
        displayedSensors.groupBy { it.terrariumId }
    }

    val displayedTerrariums = remember(previewSensors, sensorsByTerrarium, terrariums) {
        if (previewSensors != null) {
            sensorsByTerrarium.keys.map { id ->
                Terrarium(id = id, name = id)
            }
        } else {
            terrariums
        }
    }

    var terrariumToDelete by remember { mutableStateOf<Terrarium?>(null) }
    var isDeletingTerrarium by remember { mutableStateOf(false) }
    var showSensorWarningDialog by remember { mutableStateOf(false) }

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

            item(key = "header", contentType = "header") {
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
                key = { it.id },
                contentType = { "terrarium_card" }
            ) { terrarium ->

                val terrariumSensors = sensorsByTerrarium[terrarium.id].orEmpty()

                val livestreamUrl = remember(livestreamBaseUrl, terrarium.livestreamPath) {
                    terrarium.livestreamPath
                        .takeIf { it.isNotBlank() }
                        ?.let { path ->
                            LivestreamRepository.buildHlsUrl(livestreamBaseUrl, path)
                        }
                        ?.takeIf { it.isNotBlank() }
                }

                TerrariumCard(
                    terrariumName = terrarium.name,
                    readings = terrariumSensors,
                    modifier = Modifier.fillMaxWidth(),
                    livestreamUrl = livestreamUrl,
                    onClick = {
                        onTerrariumClick(terrarium.id)
                    },
                    onDeleteClick = {
                        if (terrariumSensors.isNotEmpty()) {
                            showSensorWarningDialog = true
                        } else {
                            terrariumToDelete = terrarium
                        }
                    },
                    onRenameSensor = { sensorId, newName ->
                        sensorRepository.renameSensor(
                            terrariumId = terrarium.id,
                            sensorId = sensorId,
                            newName = newName,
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
        }
    }

    // SENSOR WARNING DIALOG

    if (showSensorWarningDialog) {
        AlertDialog(
            onDismissRequest = {
                showSensorWarningDialog = false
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
                        showSensorWarningDialog = false
                    }
                ) {
                    Text("OK")
                }
            }
        )
    }

    // DELETE CONFIRMATION DIALOG

    terrariumToDelete?.let { terrarium ->
        AlertDialog(
            onDismissRequest = {
                if (!isDeletingTerrarium) {
                    terrariumToDelete = null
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
                    enabled = !isDeletingTerrarium,
                    onClick = {
                        isDeletingTerrarium = true

                        terrariumRepository.deleteTerrarium(
                            terrariumId = terrarium.id,
                            onSuccess = {
                                isDeletingTerrarium = false
                                terrariumToDelete = null
                            },
                            onError = { exception ->
                                isDeletingTerrarium = false
                                errorMessage = exception.message
                                    ?: "Failed to delete terrarium."
                                terrariumToDelete = null
                            }
                        )
                    }
                ) {
                    if (isDeletingTerrarium) {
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
                    enabled = !isDeletingTerrarium,
                    onClick = {
                        terrariumToDelete = null
                    }
                ) {
                    Text("Cancel")
                }
            }
        )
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
