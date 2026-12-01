package com.example.frontend.screens

import android.util.Log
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
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.ui.text.style.TextAlign
import com.example.frontend.components.TopBar
import com.example.frontend.data.AvailableOutlet
import com.example.frontend.data.AvailableSensor
import com.example.frontend.data.DeviceRepository
import com.example.frontend.data.SensorRepository
import com.example.frontend.data.Terrarium
import com.example.frontend.data.TerrariumRepository
import kotlinx.coroutines.delay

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

    var outletToDelete by remember {
        mutableStateOf<AvailableOutlet?>(null)
    }

    var sensorToDelete by remember {
        mutableStateOf<AvailableSensor?>(null)
    }

    var isLoadingSensors by remember { mutableStateOf(true) }
    var isLoadingOutlets by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    var sensorsExpanded by remember { mutableStateOf(false) }
    var devicesExpanded by remember { mutableStateOf(false) }

    var showAddSensorDialog by remember { mutableStateOf(false) }
    var showAddDeviceDialog by remember { mutableStateOf(false) }

    val sensorRepository = remember { SensorRepository.create() }
    val terrariumRepository = remember { TerrariumRepository() }
    val deviceRepository = remember { DeviceRepository() }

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
                errorMessage = it.message ?: "Unable to load outlets."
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
            compareBy<AvailableOutlet> { it.physicalRow }
                .thenBy { it.physicalColumn }
        )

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
                    text = "Manage your physical connections, devices and sensors.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.Gray
                )
            }

            // PHYSICAL CONNECTIONS

            SetupSectionTitle("Physical Connections")

            // SENSOR INVENTORY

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

                        Button(
                            onClick = {
                                showAddSensorDialog = true
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = SetupGreen
                            )
                        ) {
                            Text("＋ Add Sensor")
                        }

                        HorizontalDivider()

                        when {
                            isLoadingSensors -> {
                                CircularProgressIndicator(color = SetupGreen)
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

            // PHYSICAL DEVICE INVENTORY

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
                                "Connected Devices",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = SetupGreen
                            )

                            Text(
                                "${switchableOutlets.size} of 4 physical outlets registered",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.Gray
                            )

                            Text(
                                "$assignedOutletCount currently assigned to terrariums",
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

                        Button(
                            onClick = {
                                showAddDeviceDialog = true
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = SetupGreen
                            ),
                            enabled = switchableOutlets.size < 4
                        ) {
                            Text("＋ Add Device")
                        }

                        Text(
                            "Register a physical device connected to one of the four switchable relay outlets. " +
                                    "Terrarium assignment is done separately from the terrarium screen.",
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
                                CircularProgressIndicator(color = SetupGreen)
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
    // ADD SENSOR DIALOG
    // ---------------------------------------------------------

    if (showAddSensorDialog) {
        AddSensorDialog(
            registeredSensors = sensors,
            onDismiss = {
                showAddSensorDialog = false
            },
            onAdd = { model, displayName, column, row ->

                if (sensorRepository == null) {
                    errorMessage = "Sensor repository is unavailable."
                } else {
                    sensorRepository.addSensor(
                        model = model,
                        displayName = displayName,
                        column = column,
                        row = row,
                        onSuccess = { sensorId ->
                            Log.d(
                                "SetupScreen",
                                "Registered physical sensor: $sensorId"
                            )

                            showAddSensorDialog = false
                            errorMessage = null
                            sensorsExpanded = true
                        },
                        onError = { exception ->
                            errorMessage = exception.message
                                ?: "Unable to register physical sensor."
                        }
                    )
                }
            }
        )
    }

    // ---------------------------------------------------------
    // ADD PHYSICAL DEVICE DIALOG
    // ---------------------------------------------------------

    if (showAddDeviceDialog) {
        AddPhysicalDeviceDialog(
            registeredOutlets = switchableOutlets,
            onDismiss = {
                showAddDeviceDialog = false
            },
            onAdd = { name, type, column, row ->
                deviceRepository.addPhysicalOutlet(
                    name = name,
                    type = type,
                    column = column,
                    row = row,
                    onSuccess = { outletId ->
                        Log.d(
                            "SetupScreen",
                            "Registered physical device: $outletId"
                        )

                        showAddDeviceDialog = false
                        errorMessage = null
                        devicesExpanded = true
                    },
                    onError = {
                        errorMessage = it.message
                            ?: "Unable to register physical device."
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
                            onError = { exception ->
                                errorMessage = exception.message
                                    ?: "Unable to delete device."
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
                    modifier = Modifier.weight(1f)
                )

                IconButton(onClick = onDeleteClick) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Delete device",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }

            Text(
                "Type: ${outlet.type.ifBlank { "Not specified" }}"
            )

            Text(
                "Physical ID: ${outlet.id}",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray
            )

            Text(
                "Physical Position: (${outlet.physicalColumn}, ${outlet.physicalRow})",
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
                    color = if (outlet.actualState) {
                        SetupGreen
                    } else {
                        Color.Gray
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
                        SetupGreen
                    } else {
                        Color.Gray
                    },
                    fontWeight = FontWeight.Bold
                )
            }

            Text(
                if (outlet.assignedTerrariumId.isBlank()) {
                    "Status: Available for terrarium assignment"
                } else {
                    "Assigned to: ${terrariumName ?: outlet.assignedTerrariumId}"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (outlet.assignedTerrariumId.isBlank()) {
                    SetupGreen
                } else {
                    Color.Gray
                }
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

                IconButton(onClick = onDeleteClick) {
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

            Text(
                "Model: ${sensor.model.ifBlank { "Not specified" }}"
            )

            Text(
                "Assigned to: $terrariumName"
            )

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

// ---------------------------------------------------------
// ADD PHYSICAL DEVICE DIALOG
// ---------------------------------------------------------

@Composable
private fun AddPhysicalDeviceDialog(
    registeredOutlets: List<AvailableOutlet>,
    onDismiss: () -> Unit,
    onAdd: (String, String, Int, Int) -> Unit
) {
    var deviceName by remember { mutableStateOf("") }
    var selectedType by remember { mutableStateOf("Heat") }
    var selectedColumn by remember { mutableIntStateOf(-1) }
    var selectedRow by remember { mutableIntStateOf(-1) }
    var typeExpanded by remember { mutableStateOf(false) }
    var validationError by remember { mutableStateOf<String?>(null) }
    var nameLimitWarning by remember { mutableStateOf(false) }

    val deviceTypes = listOf(
        "Heat",
        "Light",
        "Humidity"
    )

    val occupiedPositions = registeredOutlets.map {
        it.physicalColumn to it.physicalRow
    }.toSet()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("Register Physical Device")
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 600.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    "Device Information",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = SetupGreen
                )

                OutlinedTextField(
                    value = deviceName,
                    onValueChange = { newValue ->
                        if (newValue.length <= 30) {
                            deviceName = newValue
                            validationError = null
                        } else {
                            nameLimitWarning = true
                        }
                    },
                    label = {
                        Text("Device Name")
                    },
                    placeholder = {
                        Text("e.g. Heat Lamp")
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (nameLimitWarning) {
                    LaunchedEffect(nameLimitWarning) {
                        delay(2000)
                        nameLimitWarning = false
                    }

                    Text(
                        "Maximum of 30 characters.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                Text(
                    "Device Type",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )

                Box {
                    OutlinedButton(
                        onClick = {
                            typeExpanded = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(selectedType)
                    }

                    DropdownMenu(
                        expanded = typeExpanded,
                        onDismissRequest = {
                            typeExpanded = false
                        },
                        modifier = Modifier.fillMaxWidth(0.8f)
                    ) {
                        deviceTypes.forEach { type ->
                            DropdownMenuItem(
                                text = {
                                    Text(type)
                                },
                                onClick = {
                                    selectedType = type
                                    typeExpanded = false
                                }
                            )
                        }
                    }
                }

                HorizontalDivider()

                Text(
                    "Select Physical Outlet",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = SetupGreen
                )

                Text(
                    "The first column contains the two always-on connections. Select one of the four remaining positions.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.Gray
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    repeat(3) { column ->
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                "Column $column",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.Gray
                            )
                        }
                    }
                }

                repeat(2) { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        repeat(3) { column ->

                            val isAlwaysOn = column == 0
                            val isOccupied =
                                (column to row) in occupiedPositions

                            val isSelected =
                                selectedColumn == column &&
                                        selectedRow == row

                            val enabled =
                                !isAlwaysOn && !isOccupied

                            Button(
                                onClick = {
                                    selectedColumn = column
                                    selectedRow = row
                                    validationError = null
                                },
                                enabled = enabled,
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(1f),
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(2.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = when {
                                        isSelected -> SetupGreen
                                        isAlwaysOn ->
                                            Color(0xFFD7DDD5)

                                        isOccupied ->
                                            Color(0xFFE1E1E1)

                                        else ->
                                            Color(0xFFE9EEE8)
                                    },
                                    contentColor = when {
                                        isSelected -> Color.White

                                        isAlwaysOn || isOccupied ->
                                            Color.Gray

                                        else ->
                                            SetupGreen
                                    },
                                    disabledContainerColor = when {
                                        isAlwaysOn ->
                                            Color(0xFFD7DDD5)

                                        else ->
                                            Color(0xFFE1E1E1)
                                    },
                                    disabledContentColor = Color.Gray
                                )
                            ) {
                                Column(
                                    horizontalAlignment =
                                        Alignment.CenterHorizontally,
                                    verticalArrangement =
                                        Arrangement.Center
                                ) {
                                    Text(
                                        "($column,$row)",
                                        style =
                                            MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold
                                    )

                                    Text(
                                        when {
                                            isAlwaysOn ->
                                                "Always On"

                                            isOccupied ->
                                                "Registered"

                                            isSelected ->
                                                "Selected"

                                            else ->
                                                "Available"
                                        },
                                        style =
                                            MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider()

                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = SetupCardColor
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            "Device Type: $selectedType"
                        )

                        Text(
                            "Physical Position: ${
                                if (
                                    selectedColumn >= 0 &&
                                    selectedRow >= 0
                                ) {
                                    "($selectedColumn, $selectedRow)"
                                } else {
                                    "Not selected"
                                }
                            }"
                        )

                        if (
                            selectedColumn >= 0 &&
                            selectedRow >= 0
                        ) {
                            val selectedGpio =
                                when (selectedColumn to selectedRow) {
                                    1 to 0 -> 17
                                    1 to 1 -> 19
                                    2 to 0 -> 24
                                    2 to 1 -> 25
                                    else -> -1
                                }

                            Text(
                                "Generated Outlet ID: outlet_${selectedColumn}_${selectedRow}",
                                fontWeight = FontWeight.Bold,
                                color = SetupGreen
                            )

                            Text(
                                "GPIO: ${
                                    if (selectedGpio >= 0) {
                                        selectedGpio
                                    } else {
                                        "Not assigned"
                                    }
                                }"
                            )
                        }
                    }
                }

                validationError?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    when {
                        deviceName.isBlank() -> {
                            validationError =
                                "Enter a device name."
                        }

                        selectedColumn !in 1..2 ||
                                selectedRow !in 0..1 -> {
                            validationError =
                                "Select an available switchable outlet."
                        }

                        (selectedColumn to selectedRow) in
                                occupiedPositions -> {
                            validationError =
                                "That physical outlet is already registered."
                        }

                        else -> {
                            onAdd(
                                deviceName.trim(),
                                selectedType,
                                selectedColumn,
                                selectedRow
                            )
                        }
                    }
                }
            ) {
                Text(
                    "Register Device",
                    color = SetupGreen
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

// ---------------------------------------------------------
// ADD SENSOR DIALOG
// ---------------------------------------------------------

@Composable
private fun AddSensorDialog(
    registeredSensors: List<AvailableSensor>,
    onDismiss: () -> Unit,
    onAdd: (String, String, Int, Int) -> Unit
) {
    var sensorName by remember { mutableStateOf("") }
    var selectedColumn by remember { mutableIntStateOf(-1) }
    var selectedRow by remember { mutableIntStateOf(-1) }
    var validationError by remember { mutableStateOf<String?>(null) }
    var sensorNameLimitWarning by remember { mutableStateOf(false) }
    var sensorModel by remember { mutableStateOf("") }
    var modelExpanded by remember { mutableStateOf(false) }

    val sensorModels = listOf(
        "SHT31"
    )

    val i2cAddress = if (selectedColumn >= 0) {
        "0x${(0x44 + selectedColumn).toString(16)}"
    } else {
        "Not selected"
    }

    // ---------------------------------------------------------
    // FIND OCCUPIED PHYSICAL POSITIONS
    // ---------------------------------------------------------

    val occupiedPositions = registeredSensors.mapNotNull { sensor ->
        val position = sensor.id.removePrefix("sensor_")

        if (position.length == 2) {
            val column = position[0].digitToIntOrNull()
            val row = position[1].digitToIntOrNull()

            if (
                column != null &&
                row != null &&
                column in 0..3 &&
                row in 0..3
            ) {
                column to row
            } else {
                null
            }
        } else {
            null
        }
    }.toSet()

    // ---------------------------------------------------------
    // CHECK WHETHER THIS MODEL ALREADY EXISTS ON THIS COLUMN
    // ---------------------------------------------------------

    val duplicateModelInColumn =
        selectedColumn >= 0 &&
                sensorModel.isNotBlank() &&
                registeredSensors.any { sensor ->

                    val position =
                        sensor.id.removePrefix("sensor_")

                    val sensorColumn =
                        if (position.length == 2) {
                            position[0].digitToIntOrNull()
                        } else {
                            null
                        }

                    sensorColumn == selectedColumn &&
                            sensor.model.equals(
                                sensorModel,
                                ignoreCase = true
                            )
                }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("Add Physical Sensor")
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 600.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {

                Text(
                    "Sensor Information",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = SetupGreen
                )

                // SENSOR NAME

                OutlinedTextField(
                    value = sensorName,
                    onValueChange = { newValue ->
                        if (newValue.length <= 30) {
                            sensorName = newValue
                            validationError = null
                        } else {
                            sensorNameLimitWarning = true
                        }
                    },
                    label = {
                        Text("Sensor Name")
                    },
                    placeholder = {
                        Text("e.g. Left Side")
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (sensorNameLimitWarning) {
                    LaunchedEffect(sensorNameLimitWarning) {
                        delay(2000)
                        sensorNameLimitWarning = false
                    }

                    Text(
                        "Maximum of 30 characters.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                // SENSOR MODEL DROPDOWN

                ExposedDropdownMenuBox(
                    expanded = modelExpanded,
                    onExpandedChange = {
                        modelExpanded = !modelExpanded
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = sensorModel,
                        onValueChange = {},
                        readOnly = true,
                        label = {
                            Text("Sensor Model")
                        },
                        placeholder = {
                            Text("Select a sensor model")
                        },
                        trailingIcon = {
                            ExposedDropdownMenuDefaults.TrailingIcon(
                                expanded = modelExpanded
                            )
                        },
                        modifier = Modifier
                            .menuAnchor(
                                ExposedDropdownMenuAnchorType.PrimaryNotEditable
                            )
                            .fillMaxWidth(),
                        isError =
                            validationError ==
                                    "Select a sensor model."
                    )

                    ExposedDropdownMenu(
                        expanded = modelExpanded,
                        onDismissRequest = {
                            modelExpanded = false
                        }
                    ) {
                        sensorModels.forEach { model ->
                            DropdownMenuItem(
                                text = {
                                    Text(model)
                                },
                                onClick = {
                                    sensorModel = model
                                    validationError = null
                                    modelExpanded = false
                                }
                            )
                        }
                    }
                }

                // SHOW DUPLICATE MODEL WARNING

                if (duplicateModelInColumn) {
                    Text(
                        "A $sensorModel sensor is already registered on column $selectedColumn.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                HorizontalDivider()

                // PHYSICAL PORT

                Text(
                    "Select Physical Port",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = SetupGreen
                )

                Text(
                    "Select the position where the sensor is plugged into the device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.Gray
                )

                repeat(4) { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {

                        repeat(4) { column ->

                            val selected =
                                selectedColumn == column &&
                                        selectedRow == row

                            val isOccupied =
                                (column to row) in occupiedPositions

                            // Check whether this column already contains
                            // the selected sensor model.
                            val modelAlreadyOnThisColumn =
                                sensorModel.isNotBlank() &&
                                        registeredSensors.any { sensor ->

                                            val position =
                                                sensor.id
                                                    .removePrefix("sensor_")

                                            val sensorColumn =
                                                if (position.length == 2) {
                                                    position[0]
                                                        .digitToIntOrNull()
                                                } else {
                                                    null
                                                }

                                            sensorColumn == column &&
                                                    sensor.model.equals(
                                                        sensorModel,
                                                        ignoreCase = true
                                                    )
                                        }

                            val duplicateModel =
                                modelAlreadyOnThisColumn &&
                                        !isOccupied

                            val buttonEnabled =
                                !isOccupied &&
                                        !duplicateModel

                            Button(
                                onClick = {
                                    selectedColumn = column
                                    selectedRow = row
                                    validationError = null
                                },
                                enabled = buttonEnabled,
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(1f),
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(2.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = when {
                                        selected -> SetupGreen

                                        isOccupied ||
                                                duplicateModel ->
                                            Color(0xFFD1D1D1)

                                        else ->
                                            Color(0xFFE9EEE8)
                                    },
                                    contentColor = when {
                                        selected -> Color.White

                                        isOccupied ||
                                                duplicateModel ->
                                            Color.Gray

                                        else ->
                                            SetupGreen
                                    },
                                    disabledContainerColor =
                                        Color(0xFFD1D1D1),
                                    disabledContentColor =
                                        Color.Gray
                                )
                            ) {
                                Column(
                                    horizontalAlignment =
                                        Alignment.CenterHorizontally,
                                    verticalArrangement =
                                        Arrangement.Center
                                ) {

                                    Text(
                                        "($column,$row)",
                                        style =
                                            MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold
                                    )

                                    Text(
                                        when {
                                            isOccupied ->
                                                "Registered"

                                            duplicateModel ->
                                                "Same Model"

                                            selected ->
                                                "Selected"

                                            else ->
                                                "Available"
                                        },
                                        textAlign = TextAlign.Center,
                                        style =
                                            MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider()

                // SENSOR INFORMATION PREVIEW

                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = SetupCardColor
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {

                        Text(
                            "Bus Number: ${
                                if (selectedColumn >= 0) {
                                    selectedColumn
                                } else {
                                    "Not selected"
                                }
                            }"
                        )

                        Text(
                            "I²C Address: $i2cAddress"
                        )

                        Text(
                            "Matrix Position: ${
                                if (
                                    selectedColumn >= 0 &&
                                    selectedRow >= 0
                                ) {
                                    "($selectedColumn, $selectedRow)"
                                } else {
                                    "Not selected"
                                }
                            }"
                        )

                        if (
                            selectedColumn >= 0 &&
                            selectedRow >= 0
                        ) {
                            Text(
                                "Generated Sensor ID: sensor_${selectedColumn}${selectedRow}",
                                fontWeight = FontWeight.Bold,
                                color = SetupGreen
                            )
                        }
                    }
                }

                validationError?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    when {

                        sensorName.isBlank() -> {
                            validationError =
                                "Enter a sensor name."
                        }

                        sensorModel.isBlank() -> {
                            validationError =
                                "Select a sensor model."
                        }

                        selectedColumn !in 0..3 ||
                                selectedRow !in 0..3 -> {
                            validationError =
                                "Select a physical port."
                        }

                        (selectedColumn to selectedRow) in
                                occupiedPositions -> {
                            validationError =
                                "That physical port is already registered."
                        }

                        duplicateModelInColumn -> {
                            validationError =
                                "A $sensorModel sensor is already registered on column $selectedColumn."
                        }

                        else -> {
                            onAdd(
                                sensorModel.trim(),
                                sensorName.trim(),
                                selectedColumn,
                                selectedRow
                            )
                        }
                    }
                }
            ) {
                Text(
                    "Add Sensor",
                    color = SetupGreen
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss
            ) {
                Text("Cancel")
            }
        }
    )
}