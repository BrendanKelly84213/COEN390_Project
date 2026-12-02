package com.example.frontend.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import com.example.frontend.components.TopBar
import com.example.frontend.data.AvailableOutlet
import com.example.frontend.data.AvailableSensor
import com.example.frontend.data.ControllerRepository
import com.example.frontend.data.DeviceRepository
import com.example.frontend.data.PairedController
import com.example.frontend.data.SensorRepository
import com.example.frontend.data.Terrarium
import com.example.frontend.data.TerrariumRepository


private val SetupGreen = Color(0xFF2E5939)
private val SetupCardColor = Color(0xFFF5F7F4)

@Composable
fun SetupScreen(
    onTerrariumClick: (String) -> Unit = {},
    onBackClick: () -> Unit = {},
    onSensorClick: (String, String) -> Unit = { _, _ -> }
) {
    var sensors by remember {
        mutableStateOf<List<AvailableSensor>>(emptyList())
    }

    var terrariums by remember {
        mutableStateOf<List<Terrarium>>(emptyList())
    }

    var outlets by remember {
        mutableStateOf<List<AvailableOutlet>>(emptyList())
    }

    var controllers by remember {
        mutableStateOf<List<PairedController>>(emptyList())
    }

    var outletToDelete by remember {
        mutableStateOf<AvailableOutlet?>(null)
    }

    var sensorToDelete by remember {
        mutableStateOf<AvailableSensor?>(null)
    }

    var isLoadingControllers by remember { mutableStateOf(true) }
    var isLoadingSensors by remember { mutableStateOf(true) }
    var isLoadingOutlets by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    var sensorsExpanded by remember { mutableStateOf(true) }
    var devicesExpanded by remember { mutableStateOf(true) }

    val controllerRepository = remember { ControllerRepository() }
    val sensorRepository = remember { SensorRepository.create() }
    val terrariumRepository = remember { TerrariumRepository() }
    val deviceRepository = remember { DeviceRepository() }

    // ---------------------------------------------------------
    // PAIRED CONTROLLERS (RASPBERRY PI)
    // ---------------------------------------------------------

    DisposableEffect(controllerRepository) {
        val listener = controllerRepository.listenToPairedControllers(
            onUpdate = {
                controllers = it
                isLoadingControllers = false
            },
            onError = {
                errorMessage = it.message ?: "Unable to load paired controllers."
                isLoadingControllers = false
            }
        )

        onDispose {
            listener.remove()
        }
    }

    // ---------------------------------------------------------
    // SENSOR INVENTORY
    // ---------------------------------------------------------

    DisposableEffect(sensorRepository) {
        val listener = sensorRepository?.listenToAvailableSensors(
            onUpdate = {
                sensors = it
                isLoadingSensors = false
            },
            onError = {
                errorMessage = it.message ?: "Unable to load sensors."
                isLoadingSensors = false
            }
        )

        onDispose {
            listener?.remove()
        }
    }

    // ---------------------------------------------------------
    // TERRARIUM LIST
    // ---------------------------------------------------------

    DisposableEffect(terrariumRepository) {
        val listener = terrariumRepository.listenToTerrariums(
            onUpdate = {
                terrariums = it
            },
            onError = {
                errorMessage = it.message ?: "Unable to load terrariums."
            }
        )

        onDispose {
            listener.remove()
        }
    }

    // ---------------------------------------------------------
    // PHYSICAL OUTLET INVENTORY
    // ---------------------------------------------------------

    DisposableEffect(deviceRepository) {
        val listener = deviceRepository.listenToAvailableOutlets(
            onUpdate = {
                outlets = it
                isLoadingOutlets = false
            },
            onError = {
                errorMessage = it.message ?: ("Unable to load outlets.")
                isLoadingOutlets = false
            }
        )

        onDispose {
            listener?.remove()
        }
    }

    val switchableOutlets = outlets
        .filter { it.switchable }
        .sortedWith(
            compareBy<AvailableOutlet> { it.powerSource }
                .thenBy { it.physicalRow }
                .thenBy { it.physicalColumn }
        )

    val wallOutlets = switchableOutlets.filter {
        it.powerSource == "WALL"
    }

    val lowPowerOutlets = switchableOutlets.filter {
        it.powerSource == "LOW_POWER"
    }

    val assignedOutletCount = switchableOutlets.count {
        it.assignedTerrariumId.isNotBlank()
    }

    // ---------------------------------------------------------
    // SCREEN
    // ---------------------------------------------------------

    Column(
        modifier = Modifier.fillMaxSize()
    ) {
        TopBar(
            onTerrariumClick = {terrariumId ->
                onTerrariumClick(terrariumId)}
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {

            // PAGE TITLE

            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "Setup",
                    style = MaterialTheme.typography.headlineMedium
                )

                Text(
                    text = "Pair your controller, link terrariums, and view connected hardware.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.Gray
                )
            }

            // RASPBERRY PI QR PAIRING & CONTROLLERS

            ControllerPairingSection(
                controllers = controllers,
                terrariums = terrariums,
                isLoading = isLoadingControllers,
                controllerRepository = controllerRepository,
                onTerrariumClick = onTerrariumClick
            )

            // PHYSICAL CONNECTIONS

            SetupSectionTitle("Physical Connections")

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(230.dp),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(
                    containerColor = Color(0xFFE9EEE8)
                )
            ) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            "Physical Setup Diagram",
                            style = MaterialTheme.typography.titleMedium,
                            color = SetupGreen
                        )

                        Text(
                            "Raspberry Pi and Relay",
                            color = Color.Gray
                        )

                        Text(
                            "Image placeholder",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.Gray
                        )
                    }
                }
            }

            // -------------------------------------------------
            // SENSOR INVENTORY
            // -------------------------------------------------

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = SetupCardColor
                )
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                sensorsExpanded = !sensorsExpanded
                            },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                "Connected Sensors",
                                style = MaterialTheme.typography.titleMedium,
                                color = SetupGreen,
                                fontWeight = FontWeight.Bold
                            )

                            Text(
                                "${sensors.size} physical sensors registered",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.Gray
                            )
                        }

                        Text(
                            if (sensorsExpanded) "▲" else "▼",
                            color = SetupGreen
                        )
                    }

                    if (sensorsExpanded) {
                        HorizontalDivider()

                        Text(
                            "Add and configure sensors directly from each terrarium's screen.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.Gray
                        )

                        when {
                            isLoadingSensors -> {
                                CircularProgressIndicator(
                                    color = SetupGreen
                                )
                            }

                            sensors.isEmpty() -> {
                                Text(
                                    "No physical sensors have been registered.",
                                    color = Color.Gray
                                )
                            }

                            else -> {
                                sensors.forEach { sensor ->
                                    val assignedTerrarium =
                                        terrariums.firstOrNull {
                                            it.id == sensor.assignedTerrariumId
                                        }

                                    val assignmentName = when {
                                        sensor.assignedTerrariumId.isBlank() ->
                                            "Not assigned"

                                        assignedTerrarium != null ->
                                            assignedTerrarium.name

                                        else ->
                                            "Terrarium: ${sensor.assignedTerrariumId}"
                                    }

                                    SensorSetupCard(
                                        sensor = sensor,
                                        terrariumName = assignmentName,
                                        onClick = {
                                            if (sensor.assignedTerrariumId.isNotBlank()) {
                                                onSensorClick(
                                                    sensor.id,
                                                    sensor.assignedTerrariumId
                                                )
                                            }
                                        },
                                        onDeleteClick = {
                                            sensorToDelete = sensor
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // -------------------------------------------------
            // PHYSICAL DEVICE INVENTORY
            // -------------------------------------------------

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = SetupCardColor
                )
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                devicesExpanded = !devicesExpanded
                            },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "Connected Devices",
                                style = MaterialTheme.typography.titleMedium,
                                color = SetupGreen,
                                fontWeight = FontWeight.Bold
                            )

                            Text(
                                text = "Wall Power: ${wallOutlets.size}/4",
                                color = Color.DarkGray
                            )

                            Text(
                                text = "5V / Low Power: ${lowPowerOutlets.size}/4",
                                color = Color.DarkGray
                            )

                            Text(
                                text = "$assignedOutletCount of 8 connections assigned",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.Gray
                            )
                        }

                        Text(
                            if (devicesExpanded) "▲" else "▼",
                            color = SetupGreen
                        )
                    }

                    if (devicesExpanded) {
                        HorizontalDivider()

                        Text(
                            "Add and configure devices directly from each terrarium's screen.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.Gray
                        )

                        if (isLoadingOutlets) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(
                                    color = SetupGreen
                                )
                            }
                        } else if (switchableOutlets.isEmpty()) {
                            Text(
                                "No physical devices have been registered yet.",
                                color = Color.Gray
                            )
                        } else {
                            switchableOutlets.forEach { outlet ->
                                SetupOutletCard(
                                    outlet = outlet,
                                    terrariumName = terrariums.firstOrNull {
                                        it.id == outlet.assignedTerrariumId
                                    }?.name,
                                    onClick = {
                                        if (outlet.assignedTerrariumId.isNotBlank()) {
                                            onTerrariumClick(outlet.assignedTerrariumId)
                                        }
                                    },
                                    onDeleteClick = {
                                        outletToDelete = outlet
                                    }
                                )
                            }
                        }

                        HorizontalDivider()

                    }
                }
            }

            // ERROR MESSAGE

            errorMessage?.let {
                Text(
                    text = it,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }

    // ---------------------------------------------------------
    // DELETE SENSOR DIALOG
    // ---------------------------------------------------------

    sensorToDelete?.let { sensor ->
        AlertDialog(
            onDismissRequest = {
                sensorToDelete = null
            },
            title = {
                Text("Delete Sensor?")
            },
            text = {
                Text(
                    "Are you sure you want to delete \"${sensor.displayName.ifBlank { sensor.id }}\"? " +
                            "This will remove its physical registration and any terrarium assignment. " +
                            "This action cannot be undone."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        sensorRepository?.deletePhysicalSensor(
                            sensorId = sensor.id,
                            onSuccess = {
                                sensorToDelete = null
                                errorMessage = null
                            },
                            onError = { exception ->
                                errorMessage = exception.message
                                    ?: "Unable to delete sensor."
                                sensorToDelete = null
                            }
                        ) ?: run {
                            errorMessage = "Sensor repository is unavailable."
                            sensorToDelete = null
                        }
                    }
                ) {
                    Text(
                        "Delete",
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        sensorToDelete = null
                    }
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    // ---------------------------------------------------------
    // DELETE DEVICE DIALOG
    // ---------------------------------------------------------

    outletToDelete?.let { outlet ->
        AlertDialog(
            onDismissRequest = {
                outletToDelete = null
            },
            title = {
                Text("Delete Device?")
            },
            text = {
                Text(
                    "Are you sure you want to delete \"${outlet.name}\"? " +
                            "This will remove its physical registration and any terrarium assignment. " +
                            "This action cannot be undone."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deviceRepository.deletePhysicalOutlet(
                            outletId = outlet.id,
                            onSuccess = {
                                outletToDelete = null
                                errorMessage = null
                            },
                            onError = { error ->
                                errorMessage = error.message
                                outletToDelete = null
                            }
                        )
                    }
                ) {
                    Text(
                        "Delete",
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        outletToDelete = null
                    }
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

// ---------------------------------------------------------
// SECTION TITLE
// ---------------------------------------------------------

@Composable
private fun SetupSectionTitle(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleLarge,
        color = SetupGreen,
        fontWeight = FontWeight.Bold
    )
}

// ---------------------------------------------------------
// PHYSICAL OUTLET CARD
// ---------------------------------------------------------

@Composable
private fun SetupOutletCard(
    outlet: AvailableOutlet,
    terrariumName: String?,
    onClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(
            containerColor = Color.White
        )
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    outlet.name.ifBlank { outlet.id },
                    style = MaterialTheme.typography.titleMedium,
                    color = SetupGreen,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .weight(1f)
                        .clickable(
                            enabled = outlet.assignedTerrariumId.isNotBlank(),
                            onClick = onClick
                        )
                )

                IconButton(
                    onClick = onDeleteClick
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Delete device",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }

            Text(
                "Type: ${outlet.type.ifBlank { "Not specified" }}",
                style = MaterialTheme.typography.bodyMedium
            )

            Text(
                "Power Source: ${
                    if (outlet.powerSource == "LOW_POWER") {
                        "5V / Low Power"
                    } else {
                        "Wall Power"
                    }
                }",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray
            )

            Text(
                "Physical Position: (${outlet.physicalColumn}, ${outlet.physicalRow})",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray
            )

            Text(
                "GPIO: ${outlet.gpio}",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray
            )

            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Actual State")

                Text(
                    if (outlet.actualState) "ON" else "OFF",
                    color = if (outlet.actualState) SetupGreen else Color.Gray,
                    fontWeight = FontWeight.Bold
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Desired State")

                Text(
                    if (outlet.desiredState) "ON" else "OFF",
                    color = if (outlet.desiredState) SetupGreen else Color.Gray,
                    fontWeight = FontWeight.Bold
                )
            }

            Text(
                if (outlet.assignedTerrariumId.isBlank()) {
                    "Status: Available for terrarium assignment"
                } else {
                    "Assigned to: ${terrariumName ?: outlet.assignedTerrariumId} →"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (outlet.assignedTerrariumId.isBlank()) {
                    SetupGreen
                } else {
                    SetupGreen
                },
                modifier = Modifier.clickable(
                    enabled = outlet.assignedTerrariumId.isNotBlank(),
                    onClick = onClick
                )
            )
        }
    }
}

// ---------------------------------------------------------
// PHYSICAL SENSOR CARD
// ---------------------------------------------------------

@Composable
private fun SensorSetupCard(
    sensor: AvailableSensor,
    terrariumName: String,
    onClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(
            containerColor = Color.White
        )
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    sensor.displayName.ifBlank { sensor.id },
                    style = MaterialTheme.typography.titleMedium,
                    color = SetupGreen,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .weight(1f)
                        .clickable(
                            enabled = sensor.assignedTerrariumId.isNotBlank(),
                            onClick = onClick
                        )
                )

                IconButton(
                    onClick = onDeleteClick
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Delete sensor",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }

            Text(
                "Sensor ID: ${sensor.id}",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray
            )

            Text("Model: ${sensor.model.ifBlank { "Not specified" }}")
            Text("Assigned to: $terrariumName")

            HorizontalDivider()

            Text(
                "Bus: ${sensor.busId}",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray
            )

            Text(
                "I²C Address: ${sensor.i2cAddress}",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray
            )

            Text(
                if (sensor.assignedTerrariumId.isNotBlank()) {
                    "View sensor details →"
                } else {
                    "Available for terrarium assignment"
                },
                style = MaterialTheme.typography.labelMedium,
                color = SetupGreen,
                modifier = Modifier.clickable(
                    enabled = sensor.assignedTerrariumId.isNotBlank(),
                    onClick = onClick
                )
            )
        }
    }
}
