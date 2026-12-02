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
import androidx.compose.material.icons.filled.SwapHoriz
import com.example.frontend.components.AddPhysicalDeviceDialog
import com.example.frontend.components.AddSensorDialog
import com.example.frontend.components.TerrariumAssignmentDialog
import com.example.frontend.components.TopBar
import com.example.frontend.data.AvailableOutlet
import com.example.frontend.data.AvailableSensor
import com.example.frontend.data.ControllerRepository
import com.example.frontend.data.DeviceRepository
import com.example.frontend.data.PairedController
import com.example.frontend.data.SensorRepository
import com.example.frontend.data.SupportedSensorModel
import com.example.frontend.data.Terrarium
import com.example.frontend.data.TerrariumRepository
import com.example.frontend.ui.theme.LocalAppColors

@Composable
fun SetupScreen(
    onTerrariumClick: (String) -> Unit = {},
    onBackClick: () -> Unit = {},
    onSensorClick: (String, String) -> Unit = { _, _ -> }
) {
    var sensors by remember {
        mutableStateOf<List<AvailableSensor>>(emptyList())
    }

    var supportedSensorModels by remember {
        mutableStateOf<List<SupportedSensorModel>>(emptyList())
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

    var outletToAssign by remember {
        mutableStateOf<AvailableOutlet?>(null)
    }

    var sensorToAssign by remember {
        mutableStateOf<AvailableSensor?>(null)
    }

    var isLoadingControllers by remember { mutableStateOf(true) }
    var isLoadingSensors by remember { mutableStateOf(true) }
    var isLoadingSupportedSensors by remember { mutableStateOf(true) }
    var isLoadingOutlets by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    var sensorsExpanded by remember { mutableStateOf(true) }
    var devicesExpanded by remember { mutableStateOf(true) }

    var showAddSensorDialog by remember { mutableStateOf(false) }
    var isAddingSensor by remember { mutableStateOf(false) }
    var addSensorError by remember { mutableStateOf<String?>(null) }

    var showAddDeviceDialog by remember { mutableStateOf(false) }
    var isAddingDevice by remember { mutableStateOf(false) }
    var addDeviceError by remember { mutableStateOf<String?>(null) }

    var isUpdatingAssignment by remember { mutableStateOf(false) }
    var assignmentError by remember { mutableStateOf<String?>(null) }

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

    DisposableEffect(sensorRepository, showAddSensorDialog) {
        if (!showAddSensorDialog) {
            onDispose {}
        } else if (sensorRepository == null) {
            isLoadingSupportedSensors = false
            onDispose {}
        } else {
            val listener = sensorRepository.listenToSupportedSensors(
                onUpdate = {
                    supportedSensorModels = it
                    isLoadingSupportedSensors = false
                },
                onError = {
                    isLoadingSupportedSensors = false
                }
            )
            onDispose {
                listener.remove()
            }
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

    val terrariumNamesById = remember(terrariums) {
        terrariums.associate { it.id to it.name }
    }

    val switchableOutlets = remember(outlets) {
        outlets
            .filter { it.switchable }
            .sortedWith(
                compareBy<AvailableOutlet> { it.powerSource }
                    .thenBy { it.physicalRow }
                    .thenBy { it.physicalColumn }
            )
    }

    val wallOutlets = remember(switchableOutlets) {
        switchableOutlets.filter { it.powerSource == "WALL" }
    }

    val lowPowerOutlets = remember(switchableOutlets) {
        switchableOutlets.filter { it.powerSource == "LOW_POWER" }
    }

    val assignedOutletCount = remember(switchableOutlets) {
        switchableOutlets.count { it.assignedTerrariumId.isNotBlank() }
    }

    // ---------------------------------------------------------
    // SCREEN
    // ---------------------------------------------------------

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier.fillMaxSize()
        ) {
            TopBar(
                onTerrariumClick = { terrariumId ->
                    onTerrariumClick(terrariumId)
                }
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
                        text = "Pair your controller, register wired sensors and devices, and assign or move them between terrariums.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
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

                // -------------------------------------------------
                // SENSOR INVENTORY
                // -------------------------------------------------

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer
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
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Bold
                                )

                                Text(
                                    "${sensors.size} physical sensors registered",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            Text(
                                if (sensorsExpanded) "▲" else "▼",
                                color = MaterialTheme.colorScheme.primary
                            )
                        }

                        if (sensorsExpanded) {
                            HorizontalDivider()

                            Button(
                                onClick = {
                                    addSensorError = null
                                    showAddSensorDialog = true
                                },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = sensors.size < 16 && !isAddingSensor,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = LocalAppColors.current.actionButton,
                                    contentColor = Color.White
                                )
                            ) {
                                Text("＋ Add Sensor to Controller")
                            }

                            Text(
                                "Register sensors wired to your controller box (unassigned), or add them directly from a terrarium. You can assign, move, or unassign sensors anytime.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            HorizontalDivider()

                            when {
                                isLoadingSensors -> {
                                    CircularProgressIndicator(
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }

                                sensors.isEmpty() -> {
                                    Text(
                                        "No physical sensors have been registered.",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }

                                else -> {
                                    sensors.forEach { sensor ->
                                        val assignedTerrariumName =
                                            terrariumNamesById[sensor.assignedTerrariumId]

                                        val assignmentName = when {
                                            sensor.assignedTerrariumId.isBlank() ->
                                                "Not assigned"

                                            assignedTerrariumName != null ->
                                                assignedTerrariumName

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
                                            onAssignMoveClick = {
                                                assignmentError = null
                                                sensorToAssign = sensor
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
                        containerColor = MaterialTheme.colorScheme.surfaceContainer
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
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Bold
                                )

                                Text(
                                    text = "Wall Power: ${wallOutlets.size}/4",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )

                                Text(
                                    text = "5V / Low Power: ${lowPowerOutlets.size}/4",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )

                                Text(
                                    text = "$assignedOutletCount of 8 connections assigned",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            Text(
                                if (devicesExpanded) "▲" else "▼",
                                color = MaterialTheme.colorScheme.primary
                            )
                        }

                        if (devicesExpanded) {
                            HorizontalDivider()

                            Button(
                                onClick = {
                                    addDeviceError = null
                                    showAddDeviceDialog = true
                                },
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = LocalAppColors.current.actionButton,
                                    contentColor = Color.White
                                ),
                                enabled = (wallOutlets.size < 4 || lowPowerOutlets.size < 4) && !isAddingDevice
                            ) {
                                Text("＋ Add Device to Controller")
                            }

                            Text(
                                "Register devices wired to the Wall Power or 5V / Low Power ports (unassigned), or add them directly inside a terrarium. Assign, move, or unassign anytime.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            if (isLoadingOutlets) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator(
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            } else if (switchableOutlets.isEmpty()) {
                                Text(
                                    "No physical devices have been registered yet.",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                            switchableOutlets.forEach { outlet ->
                                SetupOutletCard(
                                    outlet = outlet,
                                    terrariumName = terrariumNamesById[outlet.assignedTerrariumId],
                                    onClick = {
                                        if (outlet.assignedTerrariumId.isNotBlank()) {
                                            onTerrariumClick(outlet.assignedTerrariumId)
                                        }
                                    },
                                    onAssignMoveClick = {
                                        assignmentError = null
                                        outletToAssign = outlet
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
    }

    // ---------------------------------------------------------
    // ADD SENSOR TO CONTROLLER (UNASSIGNED)
    // ---------------------------------------------------------

    if (showAddSensorDialog) {
        AddSensorDialog(
            registeredSensors = sensors,
            supportedSensors = supportedSensorModels,
            isLoadingModels = isLoadingSupportedSensors,
            isSubmitting = isAddingSensor,
            errorMessage = addSensorError,
            title = "Add Physical Sensor",
            confirmLabel = "Add Sensor",
            onDismiss = {
                showAddSensorDialog = false
                addSensorError = null
            },
            onAddNew = { model, displayName, column, row, i2cAddress, sensorType, sensorFunction ->
                if (sensorRepository == null) {
                    addSensorError = "Sensor repository is unavailable."
                } else {
                    isAddingSensor = true
                    addSensorError = null
                    sensorRepository.addSensor(
                        model = model,
                        displayName = displayName,
                        column = column,
                        row = row,
                        i2cAddress = i2cAddress,
                        sensorType = sensorType,
                        sensorFunction = sensorFunction,
                        onSuccess = {
                            isAddingSensor = false
                            showAddSensorDialog = false
                            errorMessage = null
                            sensorsExpanded = true
                        },
                        onError = { exception ->
                            isAddingSensor = false
                            addSensorError = exception.message
                                ?: "Unable to register physical sensor."
                        }
                    )
                }
            }
        )
    }

    // ---------------------------------------------------------
    // ADD DEVICE TO CONTROLLER (UNASSIGNED)
    // ---------------------------------------------------------

    if (showAddDeviceDialog) {
        AddPhysicalDeviceDialog(
            registeredOutlets = outlets,
            isSubmitting = isAddingDevice,
            errorMessage = addDeviceError,
            title = "Add Physical Device",
            confirmLabel = "Add Device",
            onDismiss = {
                showAddDeviceDialog = false
                addDeviceError = null
            },
            onAddNew = { name, type, powerSource, column, row ->
                isAddingDevice = true
                addDeviceError = null
                deviceRepository.addPhysicalOutlet(
                    name = name,
                    type = type,
                    column = column,
                    row = row,
                    powerSource = powerSource,
                    onSuccess = {
                        isAddingDevice = false
                        showAddDeviceDialog = false
                        errorMessage = null
                        devicesExpanded = true
                    },
                    onError = { exception ->
                        isAddingDevice = false
                        addDeviceError = exception.message
                            ?: "Unable to register physical device."
                    }
                )
            }
        )
    }

    // ---------------------------------------------------------
    // ASSIGN / MOVE / UNASSIGN SENSOR DIALOG
    // ---------------------------------------------------------

    sensorToAssign?.let { sensor ->
        TerrariumAssignmentDialog(
            itemName = sensor.displayName.ifBlank { sensor.id },
            itemSubtitle = buildString {
                append(sensor.functionLabel)
                if (sensor.model.isNotBlank() &&
                    !sensor.model.equals(sensor.functionLabel, ignoreCase = true)
                ) {
                    append(" • ")
                    append(sensor.model)
                }
            },
            currentTerrariumId = sensor.assignedTerrariumId,
            terrariums = terrariums,
            isSubmitting = isUpdatingAssignment,
            errorMessage = assignmentError,
            onDismiss = {
                sensorToAssign = null
                assignmentError = null
            },
            onAssignOrMove = { targetTerrariumId ->
                if (sensorRepository == null) {
                    assignmentError = "Sensor repository is unavailable."
                } else {
                    isUpdatingAssignment = true
                    assignmentError = null
                    sensorRepository.moveSensorToTerrarium(
                        sensorId = sensor.id,
                        targetTerrariumId = targetTerrariumId,
                        onSuccess = {
                            isUpdatingAssignment = false
                            sensorToAssign = null
                            errorMessage = null
                        },
                        onError = { exception ->
                            isUpdatingAssignment = false
                            assignmentError = exception.message
                                ?: "Unable to update sensor assignment."
                        }
                    )
                }
            },
            onUnassign = {
                if (sensorRepository == null) {
                    assignmentError = "Sensor repository is unavailable."
                } else {
                    isUpdatingAssignment = true
                    assignmentError = null
                    sensorRepository.removeSensorFromTerrarium(
                        terrariumId = sensor.assignedTerrariumId,
                        sensorId = sensor.id,
                        onSuccess = {
                            isUpdatingAssignment = false
                            sensorToAssign = null
                            errorMessage = null
                        },
                        onError = { exception ->
                            isUpdatingAssignment = false
                            assignmentError = exception.message
                                ?: "Unable to unassign sensor."
                        }
                    )
                }
            }
        )
    }

    // ---------------------------------------------------------
    // ASSIGN / MOVE / UNASSIGN DEVICE DIALOG
    // ---------------------------------------------------------

    outletToAssign?.let { outlet ->
        TerrariumAssignmentDialog(
            itemName = outlet.name.ifBlank { outlet.id },
            itemSubtitle = "${outlet.type.ifBlank { "Device" }} • " +
                    if (outlet.powerSource == "LOW_POWER") "5V / Low Power" else "Wall Power",
            currentTerrariumId = outlet.assignedTerrariumId,
            terrariums = terrariums,
            isSubmitting = isUpdatingAssignment,
            errorMessage = assignmentError,
            onDismiss = {
                outletToAssign = null
                assignmentError = null
            },
            onAssignOrMove = { targetTerrariumId ->
                isUpdatingAssignment = true
                assignmentError = null
                deviceRepository.moveOutletToTerrarium(
                    outletId = outlet.id,
                    targetTerrariumId = targetTerrariumId,
                    onSuccess = {
                        isUpdatingAssignment = false
                        outletToAssign = null
                        errorMessage = null
                    },
                    onError = { exception ->
                        isUpdatingAssignment = false
                        assignmentError = exception.message
                            ?: "Unable to update device assignment."
                    }
                )
            },
            onUnassign = {
                isUpdatingAssignment = true
                assignmentError = null
                deviceRepository.unassignOutlet(
                    terrariumId = outlet.assignedTerrariumId,
                    outletId = outlet.id,
                    onSuccess = {
                        isUpdatingAssignment = false
                        outletToAssign = null
                        errorMessage = null
                    },
                    onError = { exception ->
                        isUpdatingAssignment = false
                        assignmentError = exception.message
                            ?: "Unable to unassign device."
                    }
                )
            }
        )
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
        color = MaterialTheme.colorScheme.primary,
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
    onAssignMoveClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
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
                    color = MaterialTheme.colorScheme.primary,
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
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Text(
                "Physical Position: (${outlet.physicalColumn}, ${outlet.physicalRow})",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Actual State")

                Text(
                    if (outlet.actualState) "ON" else "OFF",
                    color = if (outlet.actualState) {
                        LocalAppColors.current.statusOnText
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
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
                    color = if (outlet.desiredState) {
                        LocalAppColors.current.statusOnText
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    fontWeight = FontWeight.Bold
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    if (outlet.assignedTerrariumId.isBlank()) {
                        "Status: Unassigned"
                    } else {
                        "Assigned to: ${terrariumName ?: outlet.assignedTerrariumId} →"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .weight(1f)
                        .clickable(
                            enabled = outlet.assignedTerrariumId.isNotBlank(),
                            onClick = onClick
                        )
                )

                TextButton(
                    onClick = onAssignMoveClick,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.SwapHoriz,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        if (outlet.assignedTerrariumId.isBlank()) "Assign" else "Move / Unassign",
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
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
    onAssignMoveClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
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
                    color = MaterialTheme.colorScheme.primary,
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
                sensor.functionLabel,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )

            if (sensor.model.isNotBlank() &&
                !sensor.model.equals(sensor.functionLabel, ignoreCase = true)
            ) {
                Text(
                    sensor.model,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            HorizontalDivider()

            Text("Assigned to: $terrariumName")

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    if (sensor.assignedTerrariumId.isNotBlank()) {
                        "View sensor details →"
                    } else {
                        "Status: Unassigned"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .weight(1f)
                        .clickable(
                            enabled = sensor.assignedTerrariumId.isNotBlank(),
                            onClick = onClick
                        )
                )

                TextButton(
                    onClick = onAssignMoveClick,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.SwapHoriz,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        if (sensor.assignedTerrariumId.isBlank()) "Assign" else "Move / Unassign",
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
        }
    }
}
