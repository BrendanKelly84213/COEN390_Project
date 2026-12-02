package com.example.frontend.screens

import android.util.Log
import android.widget.NumberPicker
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.frontend.components.AddPhysicalDeviceDialog
import com.example.frontend.components.AddSensorDialog
import com.example.frontend.components.LivestreamPlayer
import com.example.frontend.components.TopBar
import com.example.frontend.data.AvailableOutlet
import com.example.frontend.data.AvailableSensor
import com.example.frontend.data.DeviceRepository
import com.example.frontend.data.LivestreamConfig
import com.example.frontend.data.LivestreamRepository
import com.example.frontend.data.SupportedSensorModel
import com.example.frontend.data.Terrarium
import com.example.frontend.data.TerrariumDevice
import com.example.frontend.data.SensorReading
import com.example.frontend.data.SensorRepository
import com.example.frontend.data.TerrariumRepository
import com.example.frontend.ui.theme.sageGreen
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.delay

@Composable
fun TerrariumScreen(
    terrariumId: String,
    onBackClick: () -> Unit = {},
    onLivestreamClick: (() -> Unit)? = null,
    onTerrariumClick: (String) -> Unit = {},
    onSensorClick: (String, String) -> Unit = { _, _ -> },
    onAddSensorClick: () -> Unit = {}
) {
    var sensors by remember { mutableStateOf<List<SensorReading>>(emptyList()) }
    var availableSensors by remember { mutableStateOf<List<AvailableSensor>>(emptyList()) }
    var supportedSensorModels by remember {
        mutableStateOf<List<SupportedSensorModel>>(emptyList())
    }
    var isLoadingSupportedSensors by remember { mutableStateOf(true) }
    var assignedDevices by remember { mutableStateOf<List<TerrariumDevice>>(emptyList()) }
    var availableOutlets by remember { mutableStateOf<List<AvailableOutlet>>(emptyList()) }
    var terrarium by remember { mutableStateOf<Terrarium?>(null) }
    var terrariumName by remember { mutableStateOf("Loading terrarium...") }
    var livestreamConfig by remember { mutableStateOf<LivestreamConfig?>(null) }
    var isEnablingLivestream by remember { mutableStateOf(false) }
    var showRemoveLivestreamDialog by remember { mutableStateOf(false) }
    var isRemovingLivestream by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    var showAddSensorDialog by remember { mutableStateOf(false) }
    var isAddingSensor by remember { mutableStateOf(false) }
    var addSensorError by remember { mutableStateOf<String?>(null) }

    var showAddDeviceDialog by remember { mutableStateOf(false) }
    var isAddingDevice by remember { mutableStateOf(false) }
    var addDeviceError by remember { mutableStateOf<String?>(null) }

    val sensorRepository = remember { SensorRepository.create() }
    val terrariumRepository = remember { TerrariumRepository() }
    val deviceRepository = remember { DeviceRepository() }
    val livestreamRepository = remember { LivestreamRepository() }

    // All terrarium screens observe the same physical camera assignment.
    // Only the terrarium that owns the assignment displays the livestream.
    DisposableEffect(livestreamRepository) {
        val listener = livestreamRepository.listenToStream(
            onUpdate = { config -> livestreamConfig = config },
            onError = { exception ->
                Log.e("TerrariumScreen", "Failed to retrieve camera configuration", exception)
                errorMessage = exception.message ?: "Unable to retrieve camera configuration."
            }
        )
        onDispose { listener.remove() }
    }

    LaunchedEffect(terrariumId) {
        terrariumRepository.getTerrarium(
            terrariumId = terrariumId,
            onSuccess = { loaded ->
                terrarium = loaded
                terrariumName = loaded.name
            },
            onError = { exception ->
                terrariumName = "Terrarium"
                errorMessage = exception.message
            }
        )
    }

    DisposableEffect(sensorRepository, terrariumId) {
        var listener: ListenerRegistration? = null
        if (sensorRepository != null) {
            listener = sensorRepository.listenToLatest(
                onUpdate = { readings ->
                    sensors = readings.filter { it.terrariumId == terrariumId }
                },
                onError = { exception ->
                    errorMessage = exception.message ?: "Unable to retrieve sensors."
                    Log.e("TerrariumScreen", "Failed to retrieve sensors", exception)
                }
            )
        } else {
            errorMessage = "Unable to connect to Firestore."
        }
        onDispose { listener?.remove() }
    }

    DisposableEffect(sensorRepository) {
        val listener = sensorRepository?.listenToAvailableSensors(
            onUpdate = { availableSensors = it },
            onError = { exception ->
                errorMessage = exception.message ?: "Unable to retrieve available sensors."
            }
        )
        onDispose { listener?.remove() }
    }

    DisposableEffect(sensorRepository) {
        val listener = sensorRepository?.listenToSupportedSensors(
            onUpdate = { models ->
                supportedSensorModels = models
                isLoadingSupportedSensors = false
            },
            onError = { exception ->
                isLoadingSupportedSensors = false
                Log.w("TerrariumScreen", "Unable to load supported_sensors", exception)
            }
        )
        if (sensorRepository == null) {
            isLoadingSupportedSensors = false
        }
        onDispose { listener?.remove() }
    }

    DisposableEffect(deviceRepository, terrariumId) {
        val listener = deviceRepository.listenToDevices(
            terrariumId = terrariumId,
            onUpdate = { assignedDevices = it },
            onError = { exception ->
                errorMessage = exception.message ?: "Unable to retrieve configured devices."
                Log.e("TerrariumScreen", "Failed to retrieve configured devices", exception)
            }
        )
        onDispose { listener.remove() }
    }

    DisposableEffect(deviceRepository) {
        val listener = deviceRepository.listenToAvailableOutlets(
            onUpdate = { availableOutlets = it },
            onError = { exception ->
                errorMessage = exception.message ?: "Unable to retrieve outlet states."
                Log.e("TerrariumScreen", "Failed to retrieve outlet states", exception)
            }
        )
        onDispose { listener.remove() }
    }

    val devicesWithStates = assignedDevices.map { device ->
        val physicalOutlet = availableOutlets.firstOrNull { it.id == device.id }
        device.copy(
            actualState = physicalOutlet?.actualState ?: false,
            desiredState = physicalOutlet?.desiredState ?: false
        )
    }

    val unassignedSensors = availableSensors.filter { it.assignedTerrariumId.isBlank() }
    val sensorsAssignedToTerrarium =
        availableSensors.filter { it.assignedTerrariumId == terrariumId }
    val unassignedOutlets =
        availableOutlets.filter { it.switchable && it.assignedTerrariumId.isBlank() }

    val wallOutletsCount =
        availableOutlets.count { it.switchable && it.powerSource == "WALL" }
    val lowPowerOutletsCount =
        availableOutlets.count { it.switchable && it.powerSource == "LOW_POWER" }
    val hasOpenOutletSlot = wallOutletsCount < 4 || lowPowerOutletsCount < 4
    val canAddDevice = (hasOpenOutletSlot || unassignedOutlets.isNotEmpty()) && !isAddingDevice

    val hasOpenSensorSlot = availableSensors.size < 16
    val canAddSensor = (hasOpenSensorSlot || unassignedSensors.isNotEmpty()) && !isAddingSensor

    Scaffold(
        containerColor = sageGreen,
        topBar = {
            TopBar(
                onBackClick = onBackClick,
                onTerrariumClick = { terrariumId ->
                    onTerrariumClick(terrariumId)
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Text(
                    text = terrariumName,
                    style = MaterialTheme.typography.headlineMedium
                )
            }

            if (terrarium != null && terrarium?.deviceId.isNullOrBlank()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = Color(0xFFFFF8E1)
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                "No Controller Linked",
                                style = MaterialTheme.typography.titleSmall,
                                color = Color(0xFF7A5600)
                            )
                            Text(
                                "Link this terrarium to a Raspberry Pi controller in Setup so your sensors and devices can communicate with it.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF5D4600)
                            )
                            TextButton(
                                onClick = onAddSensorClick,
                                contentPadding = PaddingValues(0.dp)
                            ) {
                                Text("Go to Setup →", color = Color(0xFF2E5939))
                            }
                        }
                    }
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Livestream", style = MaterialTheme.typography.titleMedium)

                    when {
                        livestreamConfig?.terrariumId == terrariumId -> {
                            val assignedStream = livestreamConfig
                            if (assignedStream != null) {
                                LivestreamPlayer(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(16f / 9f),
                                    streamUrl = assignedStream.url,
                                    onExpandClick = onLivestreamClick
                                )
                            }

                            OutlinedButton(
                                onClick = { showRemoveLivestreamDialog = true },
                                enabled = !isRemovingLivestream,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Disable Livestream")
                            }
                        }

                        livestreamConfig == null -> {
                            Text(
                                "No camera is assigned to this terrarium. Enable the livestream to retrieve the Raspberry Pi camera URL automatically.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Button(
                                onClick = {
                                    isEnablingLivestream = true
                                    errorMessage = null
                                    livestreamRepository.enableLivestream(
                                        terrariumId = terrariumId,
                                        onSuccess = { isEnablingLivestream = false },
                                        onError = { exception ->
                                            isEnablingLivestream = false
                                            errorMessage = exception.message
                                                ?: "Unable to enable livestream."
                                        }
                                    )
                                },
                                enabled = !isEnablingLivestream,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF2E5939)
                                )
                            ) {
                                if (isEnablingLivestream) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        color = Color.White,
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Enabling...")
                                } else {
                                    Text("Enable Livestream")
                                }
                            }
                        }

                        else -> {
                            Text(
                                "The camera is currently assigned to another terrarium. Disable its livestream there before enabling it here.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                ) {
                    Column(
                        Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            "Environmental Controls",
                            style = MaterialTheme.typography.titleMedium
                        )
                        if (devicesWithStates.isEmpty()) {
                            Text(
                                "Assigned devices will appear here automatically.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            devicesWithStates.forEach { device ->
                                EnvironmentControlRow(
                                    device = device,
                                    onSaveLightingSchedule = { enabled, powerOnTime, powerOffTime ->
                                        deviceRepository.saveLightingSchedule(
                                            terrariumId = terrariumId,
                                            outletId = device.id,
                                            controlModeAuto = enabled,
                                            powerOnTime = powerOnTime,
                                            powerOffTime = powerOffTime,
                                            onError = { exception ->
                                                errorMessage = exception.message
                                                    ?: "Unable to save the lighting schedule."
                                            }
                                        )
                                    },
                                    onManualStateChange = { enabled ->
                                        deviceRepository.setDesiredState(
                                            terrariumId = terrariumId,
                                            outletId = device.id,
                                            enabled = enabled,
                                            onError = { exception ->
                                                errorMessage = exception.message
                                                    ?: "Unable to send device command."
                                            }
                                        )
                                    }
                                )
                            }
                        }
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Devices", style = MaterialTheme.typography.titleLarge)
                    Button(
                        onClick = {
                            addDeviceError = null
                            showAddDeviceDialog = true
                        },
                        enabled = canAddDevice,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF2E5939)
                        )
                    ) {
                        Text("＋ Add Device")
                    }
                }
            }

            if (devicesWithStates.isEmpty()) {
                item {
                    Text(
                        if (!canAddDevice) {
                            "No devices are assigned to this terrarium, and all physical outlet ports are currently in use."
                        } else {
                            "No devices added yet. Tap Add Device to wire and configure an actuator for this terrarium."
                        },
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }

            items(devicesWithStates, key = { it.id }) { device ->
                var showRemoveConfirmation by remember(device.id) {
                    mutableStateOf(false)
                }
                var isRemoving by remember(device.id) { mutableStateOf(false) }

                DeviceStatusCard(
                    device = device,
                    sensors = sensorsAssignedToTerrarium,
                    onSensorSelected = { sensorId ->
                        val supportsSensorRange = device.type.equals("Heat", true) ||
                                device.type.equals("Humidity", true)

                        deviceRepository.saveDeviceConfiguration(
                            terrariumId = terrariumId,
                            outletId = device.id,
                            type = device.type,
                            controlModeAuto = sensorId.isNotBlank() && supportsSensorRange,
                            sensorId = sensorId,
                            thresholdLow = device.sensorThresholdLow,
                            thresholdHigh = device.sensorThresholdHigh,
                            onError = { exception ->
                                errorMessage = exception.message
                                    ?: "Unable to connect sensor to device."
                            }
                        )
                    },
                    onSaveRange = { low, high ->
                        deviceRepository.saveDeviceConfiguration(
                            terrariumId = terrariumId,
                            outletId = device.id,
                            type = device.type,
                            controlModeAuto = device.controlModeAuto,
                            sensorId = device.sensorId,
                            thresholdLow = low,
                            thresholdHigh = high,
                            onError = { exception ->
                                errorMessage = exception.message
                                    ?: "Unable to save the operating range."
                            }
                        )
                    },
                    onAutomaticModeChanged = { automatic ->
                        deviceRepository.saveDeviceConfiguration(
                            terrariumId = terrariumId,
                            outletId = device.id,
                            type = device.type,
                            controlModeAuto = automatic && device.sensorId.isNotBlank(),
                            sensorId = device.sensorId,
                            thresholdLow = device.sensorThresholdLow,
                            thresholdHigh = device.sensorThresholdHigh,
                            onError = { exception ->
                                errorMessage = exception.message
                                    ?: "Unable to update the control mode."
                            }
                        )
                    },
                    onRemoveClick = { showRemoveConfirmation = true }
                )

                if (showRemoveConfirmation) {
                    val isCurrentlyOn = device.actualState || device.desiredState
                    AlertDialog(
                        onDismissRequest = {
                            if (!isRemoving) showRemoveConfirmation = false
                        },
                        title = { Text("Remove Device") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    "Remove \"${device.name.ifBlank { device.id }}\" from this terrarium? " +
                                            "This will also free its physical port so another device can use it."
                                )
                                if (isCurrentlyOn) {
                                    Text(
                                        "Turn this device OFF before removing it.",
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(
                                enabled = !isRemoving && !isCurrentlyOn,
                                onClick = {
                                    isRemoving = true
                                    deviceRepository.deletePhysicalOutlet(
                                        outletId = device.id,
                                        onSuccess = {
                                            isRemoving = false
                                            showRemoveConfirmation = false
                                            errorMessage = null
                                        },
                                        onError = { exception ->
                                            isRemoving = false
                                            showRemoveConfirmation = false
                                            errorMessage = exception.message
                                                ?: "Unable to remove device from terrarium."
                                        }
                                    )
                                }
                            ) {
                                if (isRemoving) {
                                    CircularProgressIndicator(
                                        Modifier.size(18.dp),
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Text("Remove", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        },
                        dismissButton = {
                            TextButton(
                                enabled = !isRemoving,
                                onClick = { showRemoveConfirmation = false }
                            ) {
                                Text("Cancel")
                            }
                        }
                    )
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Sensors", style = MaterialTheme.typography.titleLarge)
                    Button(
                        onClick = {
                            addSensorError = null
                            showAddSensorDialog = true
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF2E5939)
                        ),
                        enabled = canAddSensor
                    ) {
                        Text("＋ Add Sensor")
                    }
                }
            }

            if (errorMessage != null) {
                item {
                    Text(
                        errorMessage ?: "",
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            if (sensors.isEmpty() && errorMessage == null) {
                item {
                    Text(
                        if (!canAddSensor) {
                            "No sensors are assigned to this terrarium, and all physical sensor ports are currently in use."
                        } else {
                            "No sensors added yet. Tap Add Sensor to wire and register a sensor for this terrarium."
                        }
                    )
                }
            }

            items(sensors, key = { it.id }) { sensor ->
                var showRemoveConfirmation by remember(sensor.id) {
                    mutableStateOf(false)
                }
                var isRemoving by remember(sensor.id) { mutableStateOf(false) }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { onSensorClick(sensor.id, terrariumId) },
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                ) {
                    Column(
                        Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                sensor.displayName.ifBlank { sensor.id },
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = { showRemoveConfirmation = true },
                                modifier = Modifier.size(30.dp)
                            ) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = "Remove Sensor",
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        HorizontalDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "Temperature: %.1f °C".format(sensor.temperatureC),
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                "Humidity: %.1f %%".format(sensor.humidityPct),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Text(
                            "Address: ${sensor.address} | Bus: ${sensor.busNum}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (showRemoveConfirmation) {
                    AlertDialog(
                        onDismissRequest = {
                            if (!isRemoving) showRemoveConfirmation = false
                        },
                        title = { Text("Remove Sensor") },
                        text = {
                            Text(
                                "Remove \"${sensor.displayName.ifBlank { sensor.id }}\" from this terrarium? " +
                                        "This will also free its physical port so another sensor can use it."
                            )
                        },
                        confirmButton = {
                            TextButton(
                                enabled = !isRemoving,
                                onClick = {
                                    isRemoving = true
                                    if (sensorRepository != null) {
                                        sensorRepository.deletePhysicalSensor(
                                            sensorId = sensor.id,
                                            onSuccess = {
                                                isRemoving = false
                                                showRemoveConfirmation = false
                                                errorMessage = null
                                            },
                                            onError = { exception ->
                                                isRemoving = false
                                                showRemoveConfirmation = false
                                                errorMessage = exception.message
                                                    ?: "Failed to remove sensor."
                                            }
                                        )
                                    } else {
                                        isRemoving = false
                                        showRemoveConfirmation = false
                                        errorMessage = "Unable to connect to Firestore."
                                    }
                                }
                            ) {
                                if (isRemoving) {
                                    CircularProgressIndicator(
                                        Modifier.size(18.dp),
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Text("Remove", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        },
                        dismissButton = {
                            TextButton(
                                enabled = !isRemoving,
                                onClick = { showRemoveConfirmation = false }
                            ) {
                                Text("Cancel")
                            }
                        }
                    )
                }
            }
        }
    }

    if (showAddSensorDialog) {
        AddSensorDialog(
            registeredSensors = availableSensors,
            supportedSensors = supportedSensorModels,
            unassignedSensors = unassignedSensors,
            isLoadingModels = isLoadingSupportedSensors,
            isSubmitting = isAddingSensor,
            errorMessage = addSensorError,
            title = "Add Sensor to $terrariumName",
            confirmLabel = "Add Sensor",
            onDismiss = {
                showAddSensorDialog = false
                addSensorError = null
            },
            onAddNew = { model, displayName, column, row, i2cAddress, sensorType ->
                if (sensorRepository == null) {
                    addSensorError = "Sensor repository is unavailable."
                } else {
                    isAddingSensor = true
                    addSensorError = null
                    sensorRepository.addAndAssignSensor(
                        terrariumId = terrariumId,
                        model = model,
                        displayName = displayName,
                        column = column,
                        row = row,
                        i2cAddress = i2cAddress,
                        sensorType = sensorType,
                        onSuccess = {
                            isAddingSensor = false
                            showAddSensorDialog = false
                            errorMessage = null
                        },
                        onError = { exception ->
                            isAddingSensor = false
                            addSensorError = exception.message
                                ?: "Unable to add sensor."
                        }
                    )
                }
            },
            onAssignExisting = { sensor ->
                if (sensorRepository == null) {
                    addSensorError = "Sensor repository is unavailable."
                } else {
                    isAddingSensor = true
                    addSensorError = null
                    sensorRepository.assignSensorToTerrarium(
                        terrariumId = terrariumId,
                        sensorId = sensor.id,
                        onSuccess = {
                            isAddingSensor = false
                            showAddSensorDialog = false
                            errorMessage = null
                        },
                        onError = { exception ->
                            isAddingSensor = false
                            addSensorError = exception.message
                                ?: "Failed to assign sensor."
                        }
                    )
                }
            }
        )
    }

    if (showAddDeviceDialog) {
        AddPhysicalDeviceDialog(
            registeredOutlets = availableOutlets,
            unassignedOutlets = unassignedOutlets,
            isSubmitting = isAddingDevice,
            errorMessage = addDeviceError,
            title = "Add Device to $terrariumName",
            confirmLabel = "Add Device",
            onDismiss = {
                showAddDeviceDialog = false
                addDeviceError = null
            },
            onAddNew = { name, type, powerSource, column, row ->
                isAddingDevice = true
                addDeviceError = null
                deviceRepository.addAndAssignOutlet(
                    terrariumId = terrariumId,
                    name = name,
                    type = type,
                    column = column,
                    row = row,
                    powerSource = powerSource,
                    onSuccess = {
                        isAddingDevice = false
                        showAddDeviceDialog = false
                        errorMessage = null
                    },
                    onError = { exception ->
                        isAddingDevice = false
                        addDeviceError = exception.message
                            ?: "Unable to add device."
                    }
                )
            },
            onAssignExisting = { outlet ->
                isAddingDevice = true
                addDeviceError = null
                deviceRepository.assignOutlet(
                    outletId = outlet.id,
                    name = outlet.name,
                    terrariumId = terrariumId,
                    type = outlet.type,
                    controlModeAuto = false,
                    onSuccess = {
                        isAddingDevice = false
                        showAddDeviceDialog = false
                        errorMessage = null
                    },
                    onError = { exception ->
                        isAddingDevice = false
                        addDeviceError = exception.message
                            ?: "Unable to assign device."
                    }
                )
            }
        )
    }

    if (showRemoveLivestreamDialog) {
        AlertDialog(
            onDismissRequest = {
                if (!isRemovingLivestream) showRemoveLivestreamDialog = false
            },
            title = { Text("Remove Livestream") },
            text = {
                Text("Remove the camera assignment from this terrarium? The camera will then be available to another terrarium.")
            },
            confirmButton = {
                TextButton(
                    enabled = !isRemovingLivestream,
                    onClick = {
                        isRemovingLivestream = true
                        livestreamRepository.removeStream(
                            terrariumId = terrariumId,
                            onSuccess = {
                                isRemovingLivestream = false
                                showRemoveLivestreamDialog = false
                                errorMessage = null
                            },
                            onError = { exception ->
                                isRemovingLivestream = false
                                errorMessage = exception.message
                                    ?: "Unable to remove the livestream assignment."
                                showRemoveLivestreamDialog = false
                            }
                        )
                    }
                ) {
                    if (isRemovingLivestream) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Text("Remove", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isRemovingLivestream,
                    onClick = { showRemoveLivestreamDialog = false }
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun EnvironmentControlRow(
    device: TerrariumDevice,
    onSaveLightingSchedule: (Boolean, Int, Int) -> Unit,
    onManualStateChange: (Boolean) -> Unit
) {
    val isLight = device.type.equals("Light", ignoreCase = true)

    if (!isLight) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    device.name.ifBlank { device.id },
                    style = MaterialTheme.typography.bodyLarge
                )
                Text(
                    when {
                        device.controlModeAuto -> "Automatic sensor control"
                        device.sensorId.isNotBlank() -> "Manual override"
                        else -> "Manual control"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                if (device.actualState) "ON" else "OFF",
                style = MaterialTheme.typography.labelLarge,
                color = if (device.actualState) Color(0xFF2E7D32)
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.width(8.dp))
            Switch(
                checked = if (device.controlModeAuto) device.actualState
                else device.desiredState,
                onCheckedChange = onManualStateChange,
                enabled = !device.controlModeAuto
            )
        }
        return
    }

    var expanded by remember(device.id) { mutableStateOf(false) }
    var powerOnHour by remember(device.id) {
        mutableIntStateOf((device.powerOnTime / 100).coerceIn(0, 23))
    }
    var powerOnMinute by remember(device.id) {
        mutableIntStateOf((device.powerOnTime % 100).coerceIn(0, 59))
    }
    var powerOffHour by remember(device.id) {
        mutableIntStateOf((device.powerOffTime / 100).coerceIn(0, 23))
    }
    var powerOffMinute by remember(device.id) {
        mutableIntStateOf((device.powerOffTime % 100).coerceIn(0, 59))
    }

    var scheduleError by remember(device.id) { mutableStateOf<String?>(null) }

    LaunchedEffect(device.powerOnTime, device.powerOffTime) {
        powerOnHour = (device.powerOnTime / 100).coerceIn(0, 23)
        powerOnMinute = (device.powerOnTime % 100).coerceIn(0, 59)
        powerOffHour = (device.powerOffTime / 100).coerceIn(0, 23)
        powerOffMinute = (device.powerOffTime % 100).coerceIn(0, 59)
    }

    val powerOnTime = powerOnHour * 100 + powerOnMinute
    val powerOffTime = powerOffHour * 100 + powerOffMinute

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    device.name.ifBlank { device.id },
                    style = MaterialTheme.typography.bodyLarge
                )
                Text(
                    if (device.controlModeAuto) "Daily schedule enabled"
                    else "Manual lighting control",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                if (device.actualState) "ON" else "OFF",
                style = MaterialTheme.typography.labelLarge,
                color = if (device.actualState) Color(0xFF2E7D32)
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.width(8.dp))
            TextButton(
                onClick = { expanded = !expanded },
                contentPadding = PaddingValues(horizontal = 4.dp)
            ) {
                Text(if (expanded) "Hide ▲" else "Schedule ▼")
            }
        }

        if (expanded) {
            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Automatic schedule", style = MaterialTheme.typography.titleSmall)
                    Text(
                        if (device.controlModeAuto) {
                            "This light follows its daily ON and OFF times."
                        } else {
                            "Enable this to run the daily lighting schedule."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = device.controlModeAuto,
                    onCheckedChange = { enabled ->
                        onSaveLightingSchedule(enabled, powerOnTime, powerOffTime)
                    }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Power ON", style = MaterialTheme.typography.labelLarge)
                    Text(
                        "%02d:%02d".format(powerOnHour, powerOnMinute),
                        style = MaterialTheme.typography.titleMedium,
                        color = Color(0xFF2E5939)
                    )
                    WheelTimePicker(
                        hour = powerOnHour,
                        minute = powerOnMinute,
                        onTimeChange = { hour, minute ->
                            powerOnHour = hour
                            powerOnMinute = minute
                            scheduleError = null
                        }
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text("Power OFF", style = MaterialTheme.typography.labelLarge)
                    Text(
                        "%02d:%02d".format(powerOffHour, powerOffMinute),
                        style = MaterialTheme.typography.titleMedium,
                        color = Color(0xFF2E5939)
                    )
                    WheelTimePicker(
                        hour = powerOffHour,
                        minute = powerOffMinute,
                        onTimeChange = { hour, minute ->
                            powerOffHour = hour
                            powerOffMinute = minute
                            scheduleError = null
                        }
                    )
                }
            }

            Text(
                "Scroll the hour and minute wheels to choose a time. Times use the 24-hour clock, and the schedule repeats every day.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (scheduleError != null) {
                Text(
                    scheduleError ?: "",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            Button(
                onClick = {
                    onSaveLightingSchedule(
                        device.controlModeAuto,
                        powerOnTime,
                        powerOffTime
                    )
                    scheduleError = null
                    expanded = false
                },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF2E5939)
                )
            ) {
                Text("Save Lighting Schedule")
            }

            if (!device.controlModeAuto) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Manual power",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Switch(
                        checked = device.desiredState,
                        onCheckedChange = onManualStateChange
                    )
                }
            }
        }
    }
}

@Composable
private fun WheelTimePicker(
    hour: Int,
    minute: Int,
    onTimeChange: (Int, Int) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        AndroidView(
            modifier = Modifier.weight(1f).height(132.dp),
            factory = { context ->
                NumberPicker(context).apply {
                    minValue = 0
                    maxValue = 23
                    wrapSelectorWheel = true
                    setFormatter { value -> "%02d".format(value) }
                    setOnValueChangedListener { _, _, newValue ->
                        onTimeChange(newValue, minute)
                    }
                }
            },
            update = { picker ->
                if (picker.value != hour) picker.value = hour
                picker.setOnValueChangedListener { _, _, newValue ->
                    onTimeChange(newValue, minute)
                }
            }
        )
        Text(":", style = MaterialTheme.typography.titleLarge)
        AndroidView(
            modifier = Modifier.weight(1f).height(132.dp),
            factory = { context ->
                NumberPicker(context).apply {
                    minValue = 0
                    maxValue = 59
                    wrapSelectorWheel = true
                    setFormatter { value -> "%02d".format(value) }
                    setOnValueChangedListener { _, _, newValue ->
                        onTimeChange(hour, newValue)
                    }
                }
            },
            update = { picker ->
                if (picker.value != minute) picker.value = minute
                picker.setOnValueChangedListener { _, _, newValue ->
                    onTimeChange(hour, newValue)
                }
            }
        )
    }
}

@Composable
private fun DeviceStatusCard(
    device: TerrariumDevice,
    sensors: List<AvailableSensor>,
    onSensorSelected: (String) -> Unit,
    onSaveRange: (Double, Double) -> Unit,
    onAutomaticModeChanged: (Boolean) -> Unit,
    onRemoveClick: () -> Unit
) {
    var expanded by remember(device.id) { mutableStateOf(false) }
    var sensorMenuExpanded by remember(device.id) { mutableStateOf(false) }
    var lowText by remember(device.id) {
        mutableStateOf(device.sensorThresholdLow.toString())
    }
    var highText by remember(device.id) {
        mutableStateOf(device.sensorThresholdHigh.toString())
    }
    var rangeError by remember(device.id) { mutableStateOf<String?>(null) }

    // Character-limit warnings for the two operating-range fields.
    var lowLimitWarning by remember(device.id) { mutableStateOf(false) }
    var highLimitWarning by remember(device.id) { mutableStateOf(false) }

    LaunchedEffect(lowLimitWarning) {
        if (lowLimitWarning) {
            delay(2000)
            lowLimitWarning = false
        }
    }

    LaunchedEffect(highLimitWarning) {
        if (highLimitWarning) {
            delay(2000)
            highLimitWarning = false
        }
    }

    LaunchedEffect(device.sensorThresholdLow, device.sensorThresholdHigh) {
        lowText = device.sensorThresholdLow.toString()
        highText = device.sensorThresholdHigh.toString()
    }

    val selectedSensor = sensors.firstOrNull { it.id == device.sensorId }
    val deviceType = device.type.lowercase()
    val isHeat = deviceType.contains("heat")
    val isHumidity = deviceType.contains("humid")
    val supportsSensorRange = isHeat || isHumidity
    val isLight = deviceType.contains("light")
    val rangeLabel = if (isHumidity) "Humidity" else "Temperature"
    val rangeUnit = if (isHumidity) "%" else "°C"
    val hasSensor = device.sensorId.isNotBlank()

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        device.name.ifBlank { device.id },
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        device.type.ifBlank { "Device" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        if (device.actualState) "ON" else "OFF",
                        style = MaterialTheme.typography.titleSmall,
                        color = if (device.actualState) Color(0xFF2E7D32)
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        when {
                            isLight && device.controlModeAuto -> "Scheduled"
                            isLight -> "Manual"
                            device.controlModeAuto -> "Automatic"
                            hasSensor -> "Manual override"
                            else -> "Manual"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(4.dp))
                IconButton(
                    onClick = onRemoveClick,
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "Remove device from terrarium",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(19.dp)
                    )
                }
                TextButton(
                    onClick = { expanded = !expanded },
                    contentPadding = PaddingValues(horizontal = 4.dp)
                ) {
                    Text(if (expanded) "▲" else "▼")
                }
            }

            if (expanded) {
                HorizontalDivider()
                Text("Device Specifications", style = MaterialTheme.typography.titleSmall)
                Text("Outlet ID: ${device.id}", style = MaterialTheme.typography.bodySmall)
                if (device.gpio >= 0) {
                    Text("GPIO Pin: ${device.gpio}", style = MaterialTheme.typography.bodySmall)
                }
                Text(
                    "Actual state: ${if (device.actualState) "ON" else "OFF"}",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Desired state: ${if (device.desiredState) "ON" else "OFF"}",
                    style = MaterialTheme.typography.bodySmall
                )

                if (!isLight) {
                    HorizontalDivider()
                    Text("Connected Sensor", style = MaterialTheme.typography.titleSmall)
                    Box {
                        OutlinedButton(
                            onClick = { sensorMenuExpanded = true },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                selectedSensor?.displayName?.takeIf { it.isNotBlank() }
                                    ?: device.sensorId.takeIf { it.isNotBlank() }
                                    ?: "Select a sensor"
                            )
                        }
                        DropdownMenu(
                            expanded = sensorMenuExpanded,
                            onDismissRequest = { sensorMenuExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("No sensor") },
                                onClick = {
                                    onSensorSelected("")
                                    sensorMenuExpanded = false
                                }
                            )
                            sensors.forEach { sensor ->
                                DropdownMenuItem(
                                    text = {
                                        Text(sensor.displayName.ifBlank { sensor.id })
                                    },
                                    onClick = {
                                        onSensorSelected(sensor.id)
                                        sensorMenuExpanded = false
                                    }
                                )
                            }
                        }
                    }

                    if (hasSensor) {
                        if (supportsSensorRange) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "Automatic control",
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    Text(
                                        if (device.controlModeAuto) {
                                            "The sensor controls this device."
                                        } else {
                                            "Manual override is active."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = !device.controlModeAuto,
                                    onCheckedChange = { manualOverride ->
                                        onAutomaticModeChanged(!manualOverride)
                                    }
                                )
                            }
                            Text(
                                "Manual override",
                                style = MaterialTheme.typography.labelMedium
                            )
                            Text(
                                "Turn this on to disable automatic control and operate the device manually.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            Text(
                                "Sensor-based range control is not configured for this device type. " +
                                        "It remains in manual mode.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (supportsSensorRange && hasSensor) {
                        HorizontalDivider()
                        Text(
                            "Operating Range",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            if (isHeat) {
                                "The heat pad turns on below the minimum temperature and off above the maximum."
                            } else {
                                "The humidifier turns on below the minimum humidity and off above the maximum."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = lowText,
                                onValueChange = { newValue ->
                                    if (newValue.length <= 30) {
                                        lowText = newValue
                                        rangeError = null
                                    } else {
                                        lowLimitWarning = true
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                label = { Text("Minimum ($rangeUnit)") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Decimal
                                )
                            )

                            OutlinedTextField(
                                value = highText,
                                onValueChange = { newValue ->
                                    if (newValue.length <= 30) {
                                        highText = newValue
                                        rangeError = null
                                    } else {
                                        highLimitWarning = true
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                label = { Text("Maximum ($rangeUnit)") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Decimal
                                )
                            )
                        }

                        if (lowLimitWarning) {
                            Text(
                                "Maximum of 30 characters.",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }

                        if (highLimitWarning) {
                            Text(
                                "Maximum of 30 characters.",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }

                        if (rangeError != null) {
                            Text(
                                rangeError ?: "",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }

                        Button(
                            onClick = {
                                val low = lowText.toDoubleOrNull()
                                val high = highText.toDoubleOrNull()

                                when {
                                    low == null || high == null ->
                                        rangeError =
                                            "Enter valid numeric minimum and maximum values."

                                    low >= high ->
                                        rangeError =
                                            "The minimum must be lower than the maximum."

                                    else -> {
                                        onSaveRange(low, high)
                                        rangeError = null
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF2E5939)
                            )
                        ) {
                            Text("Save Operating Range")
                        }
                    } else if (supportsSensorRange) {
                        Text(
                            "Assign a sensor to configure automatic control and its operating range.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    HorizontalDivider()
                    Text(
                        "Lighting devices do not use sensors. Configure their daily power ON and OFF schedule in Environmental Controls above.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
