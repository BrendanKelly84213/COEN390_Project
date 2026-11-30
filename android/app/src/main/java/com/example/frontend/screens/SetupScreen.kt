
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
import com.example.frontend.data.DeviceRepository
import com.example.frontend.data.SensorReading
import com.example.frontend.data.SensorRepository
import com.example.frontend.data.Terrarium
import com.example.frontend.data.TerrariumDevice
import com.example.frontend.data.TerrariumRepository

private val SetupGreen = Color(0xFF2E5939)
private val SetupCardColor = Color(0xFFF5F7F4)

@Composable
fun SetupScreen(
    onBackClick: () -> Unit = {},
    onSensorClick: (String) -> Unit = {}
) {
    var sensors by remember { mutableStateOf<List<SensorReading>>(emptyList()) }
    var terrariums by remember { mutableStateOf<List<Terrarium>>(emptyList()) }
    var outlets by remember { mutableStateOf<List<TerrariumDevice>>(emptyList()) }

    var isLoadingSensors by remember { mutableStateOf(true) }
    var isLoadingOutlets by remember { mutableStateOf(true) }

    var errorMessage by remember { mutableStateOf<String?>(null) }

    var sensorsExpanded by remember { mutableStateOf(false) }
    var devicesExpanded by remember { mutableStateOf(false) }

    var editingOutlet by remember {
        mutableStateOf<TerrariumDevice?>(null)
    }

    val sensorRepository = remember { SensorRepository.create() }
    val terrariumRepository = remember { TerrariumRepository() }
    val deviceRepository = remember { DeviceRepository() }

    // Listen to sensor updates.
    DisposableEffect(sensorRepository) {
        val listener = sensorRepository?.listenToLatest(
            onUpdate = { readings ->
                sensors = readings
                isLoadingSensors = false
                errorMessage = null
            },
            onError = { error ->
                errorMessage = error.message ?: "Unable to load sensors."
                isLoadingSensors = false
            }
        )

        onDispose {
            listener?.remove()
        }
    }

    // Listen to terrarium updates.
    DisposableEffect(terrariumRepository) {
        val listener = terrariumRepository.listenToTerrariums(
            onUpdate = { updatedTerrariums ->
                terrariums = updatedTerrariums
            },
            onError = { error ->
                errorMessage = error.message ?: "Unable to load terrariums."
            }
        )

        onDispose {
            listener.remove()
        }
    }

    // Listen to all four outlet documents in Firestore.
    DisposableEffect(deviceRepository) {
        val listener = deviceRepository.listenToAllOutlets(
            onUpdate = { updatedOutlets ->
                outlets = updatedOutlets
                isLoadingOutlets = false
            },
            onError = { error ->
                errorMessage = error.message ?: "Unable to load outlets."
                isLoadingOutlets = false
            }
        )

        onDispose {
            listener.remove()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {

        // Heading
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

        // Physical Connections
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
                        text = "Physical Setup Diagram",
                        style = MaterialTheme.typography.titleMedium,
                        color = SetupGreen
                    )

                    Text(
                        text = "Raspberry Pi and Relay",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.Gray
                    )

                    Text(
                        text = "Image placeholder",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.Gray
                    )
                }
            }
        }

        // CONNECTED SENSORS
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
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text(
                            text = "Connected Sensors",
                            style = MaterialTheme.typography.titleMedium,
                            color = SetupGreen,
                            fontWeight = FontWeight.Bold
                        )

                        Text(
                            text = "${sensors.size} sensors connected",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.Gray
                        )
                    }

                    Text(
                        text = if (sensorsExpanded) "▲" else "▼",
                        color = SetupGreen
                    )
                }

                if (sensorsExpanded) {
                    HorizontalDivider(color = Color.LightGray)

                    if (isLoadingSensors) {
                        CircularProgressIndicator(color = SetupGreen)
                    } else if (sensors.isEmpty()) {
                        Text(
                            "No sensors are currently connected.",
                            color = Color.Gray
                        )
                    } else {
                        sensors.forEach { sensor ->
                            val assignedTerrarium = terrariums.firstOrNull {
                                it.id == sensor.terrariumId
                            }

                            SensorSetupCard(
                                sensor = sensor,
                                terrariumName = assignedTerrarium?.name
                                    ?: if (sensor.terrariumId.isBlank()) {
                                        "Not assigned"
                                    } else {
                                        "Unknown terrarium"
                                    },
                                onClick = {
                                    onSensorClick(sensor.id)
                                }
                            )
                        }
                    }
                }
            }
        }

        // CONNECTED DEVICES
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
                            fontWeight = FontWeight.Bold,
                            color = SetupGreen
                        )

                        Text(
                            text = "Manage relay outlets and connected devices",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.Gray
                        )
                    }

                    Text(
                        text = if (devicesExpanded) "▲" else "▼",
                        color = SetupGreen
                    )
                }

                if (devicesExpanded) {
                    HorizontalDivider(color = Color.LightGray)

                    if (isLoadingOutlets) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(color = SetupGreen)
                        }
                    } else {
                        Text(
                            text = "Switchable AC Outlets",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )

                        val switchableOutlets = outlets.filter {
                            it.id in listOf(
                                "outlet_1",
                                "outlet_2",
                                "outlet_3",
                                "outlet_4"
                            )
                        }

                        if (switchableOutlets.isEmpty()) {
                            Text(
                                "No outlet documents were found in Firebase.",
                                color = Color.Gray
                            )
                        }

                        switchableOutlets.forEach { outlet ->
                            val assignedTerrarium = terrariums.firstOrNull {
                                it.id == outlet.terrariumId
                            }

                            OutletCard(
                                outlet = outlet,
                                terrariumName = assignedTerrarium?.name,
                                onEditClick = {
                                    editingOutlet = outlet
                                }
                            )
                        }
                    }

                    HorizontalDivider(color = Color.LightGray)

                    Text(
                        text = "USB Ports",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )

                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("USB Port 1 — Unverified")
                        Text("USB Port 2 — Unverified")

                        Text(
                            text = "USB port functionality has not yet been verified.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.Gray
                        )
                    }
                }
            }
        }

        errorMessage?.let {
            Text(
                text = it,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }

    // OUTLET CONFIGURATION DIALOG
    editingOutlet?.let { outlet ->
        OutletConfigurationDialog(
            outlet = outlet,
            terrariums = terrariums,
            sensors = sensors,
            onDismiss = {
                editingOutlet = null
            },
            onSave = { name, terrariumId, type, automatic, sensorId, low, high ->

                deviceRepository.assignOutlet(
                    outletId = outlet.id,
                    name = name,
                    terrariumId = terrariumId,
                    onError = {
                        Log.e("SetupScreen", "Failed to assign outlet", it)
                    }
                )

                deviceRepository.saveDeviceConfiguration(
                    outletId = outlet.id,
                    type = type,
                    controlModeAuto = automatic,
                    sensorId = sensorId,
                    thresholdLow = low,
                    thresholdHigh = high,
                    onError = {
                        Log.e("SetupScreen", "Failed to save device settings", it)
                    }
                )

                editingOutlet = null
            },
            onUnassign = {
                deviceRepository.unassignOutlet(
                    outletId = outlet.id,
                    onError = {
                        Log.e("SetupScreen", "Failed to unassign outlet", it)
                    }
                )

                editingOutlet = null
            }
        )
    }
}

// SECTION TITLE
@Composable
private fun SetupSectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        color = SetupGreen,
        fontWeight = FontWeight.Bold
    )
}

// OUTLET CARD
@Composable
private fun OutletCard(
    outlet: TerrariumDevice,
    terrariumName: String?,
    onEditClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = Color.White
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = outlet.id.replace("_", " ")
                        .replaceFirstChar { it.uppercase() },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )

                Text(
                    text = if (outlet.actualState) "ON" else "OFF",
                    color = if (outlet.actualState) SetupGreen else Color.Gray,
                    fontWeight = FontWeight.Bold
                )
            }

            Text(
                text = outlet.name.ifBlank { "Unassigned device" },
                style = MaterialTheme.typography.bodyLarge,
                color = if (outlet.name.isBlank()) Color.Gray else Color.DarkGray
            )

            Text(
                text = "Type: ${outlet.type.ifBlank { "Not configured" }}",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray
            )

            Text(
                text = "Terrarium: ${
                    terrariumName
                        ?: if (outlet.terrariumId.isBlank()) {
                            "Not assigned"
                        } else {
                            "Unknown terrarium"
                        }
                }",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray
            )

            Text(
                text = if (outlet.controlModeAuto) {
                    "Control mode: Automatic"
                } else {
                    "Control mode: Manual"
                },
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray
            )

            HorizontalDivider(color = Color.LightGray)

            TextButton(
                onClick = onEditClick,
                modifier = Modifier.align(Alignment.End)
            ) {
                Text("Configure Device", color = SetupGreen)
            }
        }
    }
}

// OUTLET CONFIGURATION DIALOG
@Composable
private fun OutletConfigurationDialog(
    outlet: TerrariumDevice,
    terrariums: List<Terrarium>,
    sensors: List<SensorReading>,
    onDismiss: () -> Unit,
    onSave: (
        String,
        String,
        String,
        Boolean,
        String,
        Double,
        Double
    ) -> Unit,
    onUnassign: () -> Unit
) {
    var deviceName by remember(outlet.id) {
        mutableStateOf(outlet.name)
    }

    var selectedTerrariumId by remember(outlet.id) {
        mutableStateOf(outlet.terrariumId)
    }

    var selectedType by remember(outlet.id) {
        mutableStateOf(outlet.type)
    }

    var automatic by remember(outlet.id) {
        mutableStateOf(outlet.controlModeAuto)
    }

    var selectedSensorId by remember(outlet.id) {
        mutableStateOf(outlet.sensorId)
    }

    var thresholdLow by remember(outlet.id) {
        mutableStateOf(
            if (outlet.sensorThresholdLow == 0.0) ""
            else outlet.sensorThresholdLow.toString()
        )
    }

    var thresholdHigh by remember(outlet.id) {
        mutableStateOf(
            if (outlet.sensorThresholdHigh == 0.0) ""
            else outlet.sensorThresholdHigh.toString()
        )
    }

    var terrariumMenuExpanded by remember { mutableStateOf(false) }
    var typeMenuExpanded by remember { mutableStateOf(false) }
    var sensorMenuExpanded by remember { mutableStateOf(false) }

    var validationError by remember { mutableStateOf<String?>(null) }

    val selectedTerrarium = terrariums.firstOrNull {
        it.id == selectedTerrariumId
    }

    val selectedSensor = sensors.firstOrNull {
        it.id == selectedSensorId
    }

    val availableSensors = sensors.filter {
        selectedTerrariumId.isBlank() ||
                it.terrariumId == selectedTerrariumId
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("Configure ${outlet.id.replace("_", " ")}")
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = deviceName,
                    onValueChange = { deviceName = it },
                    label = { Text("Device name") },
                    placeholder = { Text("e.g. Heating Pad") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                // Terrarium selection
                Text(
                    "Assigned Terrarium",
                    style = MaterialTheme.typography.labelLarge
                )

                Box {
                    OutlinedButton(
                        onClick = {
                            terrariumMenuExpanded = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            selectedTerrarium?.name
                                ?: if (selectedTerrariumId.isBlank()) {
                                    "No terrarium assigned"
                                } else {
                                    "Unknown terrarium"
                                }
                        )
                    }

                    DropdownMenu(
                        expanded = terrariumMenuExpanded,
                        onDismissRequest = {
                            terrariumMenuExpanded = false
                        }
                    ) {
                        DropdownMenuItem(
                            text = { Text("No terrarium assigned") },
                            onClick = {
                                selectedTerrariumId = ""
                                selectedSensorId = ""
                                terrariumMenuExpanded = false
                            }
                        )

                        terrariums.forEach { terrarium ->
                            DropdownMenuItem(
                                text = { Text(terrarium.name) },
                                onClick = {
                                    selectedTerrariumId = terrarium.id
                                    selectedSensorId = ""
                                    terrariumMenuExpanded = false
                                }
                            )
                        }
                    }
                }

                // Device type
                Text(
                    "Device Type",
                    style = MaterialTheme.typography.labelLarge
                )

                Box {
                    OutlinedButton(
                        onClick = {
                            typeMenuExpanded = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            when (selectedType) {
                                "heat" -> "Heating"
                                "humid" -> "Humidifying"
                                "lighting" -> "Lighting"
                                else -> "Select device type"
                            }
                        )
                    }

                    DropdownMenu(
                        expanded = typeMenuExpanded,
                        onDismissRequest = {
                            typeMenuExpanded = false
                        }
                    ) {
                        listOf(
                            "heat" to "Heating",
                            "humid" to "Humidifying",
                            "lighting" to "Lighting"
                        ).forEach { (value, label) ->
                            DropdownMenuItem(
                                text = { Text(label) },
                                onClick = {
                                    selectedType = value

                                    if (value == "lighting") {
                                        automatic = false
                                        selectedSensorId = ""
                                    }

                                    typeMenuExpanded = false
                                }
                            )
                        }
                    }
                }

                // Manual / automatic mode
                if (selectedType.isNotBlank() && selectedType != "lighting") {
                    HorizontalDivider(color = Color.LightGray)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                "Automatic Control",
                                fontWeight = FontWeight.Bold
                            )

                            Text(
                                if (automatic) {
                                    "The Raspberry Pi controls this device using sensor readings."
                                } else {
                                    "The device is controlled manually."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.Gray
                            )
                        }

                        Switch(
                            checked = automatic,
                            onCheckedChange = {
                                automatic = it
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = SetupGreen
                            )
                        )
                    }
                }

                // Automatic configuration
                if (automatic && selectedType != "lighting") {
                    HorizontalDivider(color = Color.LightGray)

                    Text(
                        "Automatic Control Settings",
                        fontWeight = FontWeight.Bold
                    )

                    Text(
                        "Select the sensor that will control this device.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.Gray
                    )

                    Box {
                        OutlinedButton(
                            onClick = {
                                sensorMenuExpanded = true
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                selectedSensor?.displayName
                                    ?.takeIf { it.isNotBlank() }
                                    ?: selectedSensor?.id
                                    ?: "Select sensor"
                            )
                        }

                        DropdownMenu(
                            expanded = sensorMenuExpanded,
                            onDismissRequest = {
                                sensorMenuExpanded = false
                            }
                        ) {
                            if (availableSensors.isEmpty()) {
                                DropdownMenuItem(
                                    text = {
                                        Text("No sensors available for this terrarium")
                                    },
                                    onClick = {
                                        sensorMenuExpanded = false
                                    },
                                    enabled = false
                                )
                            }

                            availableSensors.forEach { sensor ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            sensor.displayName.ifBlank {
                                                sensor.id
                                            }
                                        )
                                    },
                                    onClick = {
                                        selectedSensorId = sensor.id
                                        sensorMenuExpanded = false
                                    }
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = thresholdLow,
                        onValueChange = { thresholdLow = it },
                        label = {
                            Text(
                                if (selectedType == "heat") {
                                    "Lower temperature threshold (°C)"
                                } else {
                                    "Lower humidity threshold (%)"
                                }
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = thresholdHigh,
                        onValueChange = { thresholdHigh = it },
                        label = {
                            Text(
                                if (selectedType == "heat") {
                                    "Upper temperature threshold (°C)"
                                } else {
                                    "Upper humidity threshold (%)"
                                }
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                validationError?.let {
                    Text(
                        text = it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val low = thresholdLow.toDoubleOrNull()
                    val high = thresholdHigh.toDoubleOrNull()

                    when {
                        deviceName.isBlank() -> {
                            validationError = "Enter a device name."
                        }

                        selectedTerrariumId.isBlank() -> {
                            validationError = "Select a terrarium."
                        }

                        selectedType !in listOf("heat", "humid", "lighting") -> {
                            validationError = "Select a device type."
                        }

                        automatic && selectedSensorId.isBlank() -> {
                            validationError = "Select a sensor for automatic control."
                        }

                        automatic && (low == null || high == null) -> {
                            validationError = "Enter valid lower and upper thresholds."
                        }

                        automatic && low!! >= high!! -> {
                            validationError = "The lower threshold must be less than the upper threshold."
                        }

                        else -> {
                            onSave(
                                deviceName.trim(),
                                selectedTerrariumId,
                                selectedType,
                                automatic,
                                if (automatic) selectedSensorId else "",
                                if (automatic) low!! else 0.0,
                                if (automatic) high!! else 0.0
                            )
                        }
                    }
                }
            ) {
                Text("Save", color = SetupGreen)
            }
        },
        dismissButton = {
            Row {
                if (outlet.name.isNotBlank() || outlet.terrariumId.isNotBlank()) {
                    TextButton(onClick = onUnassign) {
                        Text("Unassign", color = MaterialTheme.colorScheme.error)
                    }
                }

                TextButton(onClick = onDismiss) {
                    Text("Cancel")
                }
            }
        }
    )
}

// SENSOR CARD
@Composable
private fun SensorSetupCard(
    sensor: SensorReading,
    terrariumName: String,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(
            containerColor = Color.White
        )
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = sensor.displayName.ifBlank { sensor.id },
                style = MaterialTheme.typography.titleMedium,
                color = SetupGreen,
                fontWeight = FontWeight.Bold
            )

            Text(
                text = "Sensor ID: ${sensor.id}",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray
            )

            Text(
                text = "Assigned to: $terrariumName",
                style = MaterialTheme.typography.bodyMedium
            )

            HorizontalDivider(color = Color.LightGray)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        "Temperature",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.Gray
                    )
                    Text(
                        "${sensor.temperatureC} °C",
                        style = MaterialTheme.typography.titleMedium
                    )
                }

                Column {
                    Text(
                        "Humidity",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.Gray
                    )
                    Text(
                        "${sensor.humidityPct} %",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
            }

            Text(
                text = "Bus ${sensor.busNum} • Address ${sensor.address}",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray
            )

            Text(
                text = "View sensor details →",
                style = MaterialTheme.typography.labelMedium,
                color = SetupGreen
            )
        }
    }
}
