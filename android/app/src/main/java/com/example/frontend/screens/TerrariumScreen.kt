package com.example.frontend.screens

import android.os.Build
import android.util.Log
import android.widget.NumberPicker
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.frontend.components.AddPhysicalDeviceDialog
import com.example.frontend.components.AddSensorDialog
import com.example.frontend.components.LivestreamPlayer
import com.example.frontend.components.TerrariumAssignmentDialog
import com.example.frontend.components.TopBar
import com.example.frontend.data.AvailableOutlet
import com.example.frontend.data.AvailableSensor
import com.example.frontend.data.ControllerCameraState
import com.example.frontend.data.DeviceRepository
import com.example.frontend.data.LivestreamRepository
import com.example.frontend.data.OutletControlMode
import com.example.frontend.data.SupportedSensorModel
import com.example.frontend.data.Terrarium
import com.example.frontend.data.TerrariumDevice
import com.example.frontend.data.SensorReading
import com.example.frontend.data.SensorRepository
import com.example.frontend.data.TerrariumRepository
import com.example.frontend.ui.theme.LocalAppColors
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
    var allTerrariums by remember { mutableStateOf<List<Terrarium>>(emptyList()) }
    var terrarium by remember { mutableStateOf<Terrarium?>(null) }
    var terrariumName by remember { mutableStateOf("Loading terrarium...") }
    var cameraState by remember { mutableStateOf(ControllerCameraState()) }
    var showLivestreamDialog by remember { mutableStateOf(false) }
    var isEnablingLivestream by remember { mutableStateOf(false) }
    var livestreamDialogError by remember { mutableStateOf<String?>(null) }
    var showRemoveLivestreamDialog by remember { mutableStateOf(false) }
    var isRemovingLivestream by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    var showAddSensorDialog by remember { mutableStateOf(false) }
    var isAddingSensor by remember { mutableStateOf(false) }
    var addSensorError by remember { mutableStateOf<String?>(null) }

    var showAddDeviceDialog by remember { mutableStateOf(false) }
    var isAddingDevice by remember { mutableStateOf(false) }
    var addDeviceError by remember { mutableStateOf<String?>(null) }

    var deviceToMove by remember { mutableStateOf<TerrariumDevice?>(null) }
    var sensorToMove by remember { mutableStateOf<SensorReading?>(null) }
    var isMovingHardware by remember { mutableStateOf(false) }
    var moveError by remember { mutableStateOf<String?>(null) }

    val sensorRepository = remember { SensorRepository.create() }
    val terrariumRepository = remember { TerrariumRepository() }
    val deviceRepository = remember { DeviceRepository() }
    val livestreamRepository = remember { LivestreamRepository() }

    val currentTerrarium = allTerrariums.firstOrNull { it.id == terrariumId } ?: terrarium
    val linkedDeviceId = currentTerrarium?.deviceId.orEmpty()

    // Observe only the paired Raspberry Pi's camera slots (0–2) and server base URL.
    DisposableEffect(livestreamRepository, linkedDeviceId) {
        val listener = livestreamRepository.listenToControllerCameras(
            deviceId = linkedDeviceId,
            onUpdate = { state -> cameraState = state },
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

    DisposableEffect(terrariumRepository) {
        val listener = terrariumRepository.listenToTerrariums(
            onUpdate = { allTerrariums = it },
            onError = { exception ->
                Log.w("TerrariumScreen", "Unable to load terrariums for move dialog", exception)
            }
        )
        onDispose { listener.remove() }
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
        containerColor = MaterialTheme.colorScheme.background,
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
                            containerColor = LocalAppColors.current.warningContainer
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                "No Controller Linked",
                                style = MaterialTheme.typography.titleSmall,
                                color = LocalAppColors.current.warningTitle
                            )
                            Text(
                                "Link this terrarium to a Raspberry Pi controller in Setup so your sensors and devices can communicate with it.",
                                style = MaterialTheme.typography.bodySmall,
                                color = LocalAppColors.current.warningBody
                            )
                            TextButton(
                                onClick = onAddSensorClick,
                                contentPadding = PaddingValues(0.dp)
                            ) {
                                Text(
                                    "Go to Setup →",
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }

            item {
                val assignedCamera = cameraState.assignmentForTerrarium(terrariumId)
                val liveStreamUrl = cameraState.hlsUrlForTerrarium(terrariumId)
                val slotsUsedByOthers = cameraState.slots.values.count {
                    it.terrariumId != terrariumId
                }
                val availableSlotCount =
                    (LivestreamRepository.MAX_CAMERAS_PER_CONTROLLER - slotsUsedByOthers)
                        .coerceAtLeast(0)

                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Livestream", style = MaterialTheme.typography.titleMedium)
                        if (assignedCamera != null) {
                            Text(
                                text = "Camera ${assignedCamera.slot} • /${assignedCamera.streamPath}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    when {
                        linkedDeviceId.isBlank() -> {
                            Text(
                                "Link this terrarium to a Raspberry Pi controller in Setup to assign one of its cameras.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        assignedCamera != null -> {
                            if (liveStreamUrl != null) {
                                LivestreamPlayer(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(16f / 9f),
                                    streamUrl = liveStreamUrl,
                                    onExpandClick = onLivestreamClick
                                )
                            } else {
                                Text(
                                    "Camera ${assignedCamera.slot} (/${assignedCamera.streamPath}) is assigned, waiting for the livestream server URL.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        livestreamDialogError = null
                                        showLivestreamDialog = true
                                    },
                                    enabled = !isEnablingLivestream && !isRemovingLivestream,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Change Camera")
                                }

                                OutlinedButton(
                                    onClick = { showRemoveLivestreamDialog = true },
                                    enabled = !isRemovingLivestream,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Disable")
                                }
                            }
                        }

                        else -> {
                            Text(
                                if (availableSlotCount > 0) {
                                    "No camera assigned ($availableSlotCount of ${LivestreamRepository.MAX_CAMERAS_PER_CONTROLLER} controller camera slots available)."
                                } else {
                                    "Both camera slots on this controller are currently assigned to other terrariums. Disable one there to reassign it here."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Button(
                                onClick = {
                                    livestreamDialogError = null
                                    showLivestreamDialog = true
                                },
                                enabled = !isEnablingLivestream && availableSlotCount > 0,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = LocalAppColors.current.actionButton,
                                    contentColor = Color.White
                                )
                            ) {
                                Text("Assign Camera")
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
                            containerColor = LocalAppColors.current.actionButton,
                            contentColor = Color.White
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
                    onModeSelected = { mode ->
                        deviceRepository.setOutletControlMode(
                            terrariumId = terrariumId,
                            outletId = device.id,
                            mode = mode,
                            onError = { exception ->
                                errorMessage = exception.message
                                    ?: "Unable to update device control mode."
                            }
                        )
                    },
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
                    onMoveClick = {
                        moveError = null
                        deviceToMove = device
                    },
                    onRemoveClick = { showRemoveConfirmation = true }
                )

                if (showRemoveConfirmation) {
                    val isCurrentlyOn = device.actualState || device.desiredState
                    AlertDialog(
                        onDismissRequest = {
                            if (!isRemoving) showRemoveConfirmation = false
                        },
                        title = { Text("Unassign Device") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    "Unassign \"${device.name.ifBlank { device.id }}\" from this terrarium? " +
                                            "It will stay wired to your controller box so you can assign it to another terrarium later."
                                )
                                HorizontalDivider()
                                TextButton(
                                    enabled = !isRemoving && !isCurrentlyOn,
                                    contentPadding = PaddingValues(0.dp),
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
                                                    ?: "Unable to delete physical device."
                                            }
                                        )
                                    }
                                ) {
                                    Text(
                                        "Or delete permanently from controller",
                                        color = if (isCurrentlyOn) {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        } else {
                                            MaterialTheme.colorScheme.error
                                        },
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                if (isCurrentlyOn) {
                                    Text(
                                        "Turn this device OFF first if you want to delete it permanently.",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(
                                enabled = !isRemoving,
                                onClick = {
                                    isRemoving = true
                                    deviceRepository.unassignOutlet(
                                        terrariumId = terrariumId,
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
                                                ?: "Unable to unassign device from terrarium."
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
                                    Text("Unassign", color = MaterialTheme.colorScheme.primary)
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
                            containerColor = LocalAppColors.current.actionButton,
                            contentColor = Color.White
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
                                onClick = {
                                    moveError = null
                                    sensorToMove = sensor
                                },
                                modifier = Modifier.size(30.dp)
                            ) {
                                Icon(
                                    Icons.Default.SwapHoriz,
                                    contentDescription = "Move or unassign sensor",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            IconButton(
                                onClick = { showRemoveConfirmation = true },
                                modifier = Modifier.size(30.dp)
                            ) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = "Unassign or remove sensor",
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
                        title = { Text("Unassign Sensor") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    "Unassign \"${sensor.displayName.ifBlank { sensor.id }}\" from this terrarium? " +
                                            "It will stay wired to your controller box so you can assign it to another terrarium later."
                                )
                                HorizontalDivider()
                                TextButton(
                                    enabled = !isRemoving,
                                    contentPadding = PaddingValues(0.dp),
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
                                                        ?: "Failed to delete physical sensor."
                                                }
                                            )
                                        } else {
                                            isRemoving = false
                                            showRemoveConfirmation = false
                                            errorMessage = "Unable to connect to Firestore."
                                        }
                                    }
                                ) {
                                    Text(
                                        "Or delete permanently from controller",
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(
                                enabled = !isRemoving,
                                onClick = {
                                    isRemoving = true
                                    if (sensorRepository != null) {
                                        sensorRepository.removeSensorFromTerrarium(
                                            terrariumId = terrariumId,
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
                                                    ?: "Failed to unassign sensor."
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
                                    Text("Unassign", color = MaterialTheme.colorScheme.primary)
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
    if (showLivestreamDialog) {
        val currentAssignment = cameraState.assignmentForTerrarium(terrariumId)
        ControllerCameraDialog(
            terrariumId = terrariumId,
            deviceId = linkedDeviceId,
            cameraState = cameraState,
            allTerrariums = allTerrariums,
            currentSlot = currentAssignment?.slot ?: 0,
            currentStreamPath = currentAssignment?.streamPath.orEmpty(),
            isSubmitting = isEnablingLivestream,
            errorMessage = livestreamDialogError,
            onDismiss = {
                showLivestreamDialog = false
                livestreamDialogError = null
            },
            onConfirm = { selectedSlot, customPath ->
                isEnablingLivestream = true
                livestreamDialogError = null
                livestreamRepository.assignCameraToTerrarium(
                    terrariumId = terrariumId,
                    slot = selectedSlot,
                    customStreamPath = customPath,
                    onSuccess = {
                        isEnablingLivestream = false
                        showLivestreamDialog = false
                        errorMessage = null
                    },
                    onError = { exception ->
                        isEnablingLivestream = false
                        livestreamDialogError = exception.message
                            ?: "Unable to assign camera."
                    }
                )
            }
        )
    }

    if (showRemoveLivestreamDialog) {
        val currentAssignment = cameraState.assignmentForTerrarium(terrariumId)
        AlertDialog(
            onDismissRequest = {
                if (!isRemovingLivestream) showRemoveLivestreamDialog = false
            },
            title = { Text("Disable Livestream") },
            text = {
                Text(
                    if (currentAssignment != null) {
                        "Unassign Camera ${currentAssignment.slot} (/${currentAssignment.streamPath}) from this terrarium? " +
                                "That camera slot will become available for another terrarium on this controller."
                    } else {
                        "Remove the livestream assignment from this terrarium?"
                    }
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !isRemovingLivestream,
                    onClick = {
                        isRemovingLivestream = true
                        livestreamRepository.removeCameraFromTerrarium(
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
                        Text("Disable", color = MaterialTheme.colorScheme.error)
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

    deviceToMove?.let { device ->
        TerrariumAssignmentDialog(
            itemName = device.name.ifBlank { device.id },
            itemSubtitle = "${device.type.ifBlank { "Device" }} • GPIO ${device.gpio}",
            currentTerrariumId = terrariumId,
            terrariums = allTerrariums,
            isSubmitting = isMovingHardware,
            errorMessage = moveError,
            onDismiss = {
                deviceToMove = null
                moveError = null
            },
            onAssignOrMove = { targetTerrariumId ->
                isMovingHardware = true
                moveError = null
                deviceRepository.moveOutletToTerrarium(
                    outletId = device.id,
                    targetTerrariumId = targetTerrariumId,
                    onSuccess = {
                        isMovingHardware = false
                        deviceToMove = null
                        errorMessage = null
                    },
                    onError = { exception ->
                        isMovingHardware = false
                        moveError = exception.message
                            ?: "Unable to move device."
                    }
                )
            },
            onUnassign = {
                isMovingHardware = true
                moveError = null
                deviceRepository.unassignOutlet(
                    terrariumId = terrariumId,
                    outletId = device.id,
                    onSuccess = {
                        isMovingHardware = false
                        deviceToMove = null
                        errorMessage = null
                    },
                    onError = { exception ->
                        isMovingHardware = false
                        moveError = exception.message
                            ?: "Unable to unassign device."
                    }
                )
            }
        )
    }

    sensorToMove?.let { sensor ->
        TerrariumAssignmentDialog(
            itemName = sensor.displayName.ifBlank { sensor.id },
            itemSubtitle = "Bus ${sensor.busNum} (${sensor.address})",
            currentTerrariumId = terrariumId,
            terrariums = allTerrariums,
            isSubmitting = isMovingHardware,
            errorMessage = moveError,
            onDismiss = {
                sensorToMove = null
                moveError = null
            },
            onAssignOrMove = { targetTerrariumId ->
                if (sensorRepository == null) {
                    moveError = "Sensor repository is unavailable."
                } else {
                    isMovingHardware = true
                    moveError = null
                    sensorRepository.moveSensorToTerrarium(
                        sensorId = sensor.id,
                        targetTerrariumId = targetTerrariumId,
                        onSuccess = {
                            isMovingHardware = false
                            sensorToMove = null
                            errorMessage = null
                        },
                        onError = { exception ->
                            isMovingHardware = false
                            moveError = exception.message
                                ?: "Unable to move sensor."
                        }
                    )
                }
            },
            onUnassign = {
                if (sensorRepository == null) {
                    moveError = "Sensor repository is unavailable."
                } else {
                    isMovingHardware = true
                    moveError = null
                    sensorRepository.removeSensorFromTerrarium(
                        terrariumId = terrariumId,
                        sensorId = sensor.id,
                        onSuccess = {
                            isMovingHardware = false
                            sensorToMove = null
                            errorMessage = null
                        },
                        onError = { exception ->
                            isMovingHardware = false
                            moveError = exception.message
                                ?: "Unable to unassign sensor."
                        }
                    )
                }
            }
        )
    }
}

@Composable
private fun ThreePositionModeSwitch(
    selectedMode: OutletControlMode,
    autoEnabled: Boolean,
    onModeSelected: (OutletControlMode) -> Unit,
    modifier: Modifier = Modifier,
    onAutoUnavailableClick: () -> Unit = {}
) {
    val options = listOf(
        OutletControlMode.OFF to "OFF",
        OutletControlMode.ON to "ON",
        OutletControlMode.AUTO to "AUTO"
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(40.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(20.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        options.forEach { (mode, label) ->
            val isSelected = selectedMode == mode
            val isModeEnabled = mode != OutletControlMode.AUTO || autoEnabled

            val targetBgColor = when {
                !isSelected -> Color.Transparent
                mode == OutletControlMode.OFF -> Color(0xFF546E7A)
                mode == OutletControlMode.ON -> Color(0xFF2E7D32)
                else -> LocalAppColors.current.actionButton
            }
            val bgColor by animateColorAsState(
                targetValue = targetBgColor,
                label = "modeSwitchBg_$label"
            )

            val targetTextColor = when {
                isSelected -> Color.White
                !isModeEnabled -> LocalAppColors.current.disabledContent
                else -> MaterialTheme.colorScheme.onSurface
            }
            val textColor by animateColorAsState(
                targetValue = targetTextColor,
                label = "modeSwitchText_$label"
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(17.dp))
                    .background(bgColor)
                    .clickable(role = Role.RadioButton) {
                        if (!isModeEnabled) {
                            onAutoUnavailableClick()
                        } else if (!isSelected) {
                            onModeSelected(mode)
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    color = textColor
                )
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
    val textColorArgb = MaterialTheme.colorScheme.onSurface.toArgb()
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        AndroidView(
            modifier = Modifier
                .weight(1f)
                .height(132.dp),
            factory = { context ->
                NumberPicker(context).apply {
                    minValue = 0
                    maxValue = 23
                    wrapSelectorWheel = true
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        textColor = textColorArgb
                    }
                    setFormatter { value -> "%02d".format(value) }
                    setOnValueChangedListener { _, _, newValue ->
                        onTimeChange(newValue, minute)
                    }
                }
            },
            update = { picker ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    picker.textColor = textColorArgb
                }
                if (picker.value != hour) picker.value = hour
                picker.setOnValueChangedListener { _, _, newValue ->
                    onTimeChange(newValue, minute)
                }
            }
        )
        Text(":", style = MaterialTheme.typography.titleLarge)
        AndroidView(
            modifier = Modifier
                .weight(1f)
                .height(132.dp),
            factory = { context ->
                NumberPicker(context).apply {
                    minValue = 0
                    maxValue = 59
                    wrapSelectorWheel = true
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        textColor = textColorArgb
                    }
                    setFormatter { value -> "%02d".format(value) }
                    setOnValueChangedListener { _, _, newValue ->
                        onTimeChange(hour, newValue)
                    }
                }
            },
            update = { picker ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    picker.textColor = textColorArgb
                }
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
    onModeSelected: (OutletControlMode) -> Unit,
    onSaveLightingSchedule: (Boolean, Int, Int) -> Unit,
    onSensorSelected: (String) -> Unit,
    onSaveRange: (Double, Double) -> Unit,
    onMoveClick: () -> Unit,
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
    var modeHint by remember(device.id) { mutableStateOf<String?>(null) }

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
    var scheduleSavedMessage by remember(device.id) { mutableStateOf(false) }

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

    LaunchedEffect(modeHint) {
        if (modeHint != null) {
            delay(3500)
            modeHint = null
        }
    }

    LaunchedEffect(scheduleSavedMessage) {
        if (scheduleSavedMessage) {
            delay(2000)
            scheduleSavedMessage = false
        }
    }

    LaunchedEffect(device.sensorThresholdLow, device.sensorThresholdHigh) {
        lowText = device.sensorThresholdLow.toString()
        highText = device.sensorThresholdHigh.toString()
    }

    LaunchedEffect(device.powerOnTime, device.powerOffTime) {
        powerOnHour = (device.powerOnTime / 100).coerceIn(0, 23)
        powerOnMinute = (device.powerOnTime % 100).coerceIn(0, 59)
        powerOffHour = (device.powerOffTime / 100).coerceIn(0, 23)
        powerOffMinute = (device.powerOffTime % 100).coerceIn(0, 59)
    }

    val selectedSensor = sensors.firstOrNull { it.id == device.sensorId }
    val selectedSensorName = selectedSensor?.displayName?.takeIf { it.isNotBlank() }
        ?: device.sensorId.takeIf { it.isNotBlank() }
    val deviceType = device.type.lowercase()
    val isHeat = deviceType.contains("heat")
    val isHumidity = deviceType.contains("humid")
    val supportsSensorRange = isHeat || isHumidity
    val isLight = deviceType.contains("light")
    val rangeUnit = if (isHumidity) "%" else "°C"
    val hasSensor = device.sensorId.isNotBlank()
    val canUseAuto = isLight || (supportsSensorRange && hasSensor)

    val currentMode = when {
        device.controlModeAuto -> OutletControlMode.AUTO
        device.desiredState -> OutletControlMode.ON
        else -> OutletControlMode.OFF
    }

    val savedPowerOnFormatted = "%02d:%02d".format(
        (device.powerOnTime / 100).coerceIn(0, 23),
        (device.powerOnTime % 100).coerceIn(0, 59)
    )
    val savedPowerOffFormatted = "%02d:%02d".format(
        (device.powerOffTime / 100).coerceIn(0, 23),
        (device.powerOffTime % 100).coerceIn(0, 59)
    )
    val powerOnTime = (powerOnHour * 100) + powerOnMinute
    val powerOffTime = (powerOffHour * 100) + powerOffMinute

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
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
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        device.type.ifBlank { "Device" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (device.actualState) {
                        LocalAppColors.current.statusOnBg
                    } else {
                        LocalAppColors.current.statusOffBg
                    }
                ) {
                    Text(
                        text = if (device.actualState) "ON" else "OFF",
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (device.actualState) {
                            LocalAppColors.current.statusOnText
                        } else {
                            LocalAppColors.current.statusOffText
                        }
                    )
                }

                Spacer(Modifier.width(4.dp))
                IconButton(
                    onClick = onMoveClick,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        Icons.Default.SwapHoriz,
                        contentDescription = "Move or unassign device",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(19.dp)
                    )
                }
                IconButton(
                    onClick = onRemoveClick,
                    modifier = Modifier.size(34.dp)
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

            ThreePositionModeSwitch(
                selectedMode = currentMode,
                autoEnabled = canUseAuto,
                onModeSelected = { newMode ->
                    modeHint = null
                    onModeSelected(newMode)
                },
                onAutoUnavailableClick = {
                    expanded = true
                    modeHint = if (supportsSensorRange) {
                        "Connect a sensor below to enable Auto mode."
                    } else {
                        "Auto mode is not supported for this device type."
                    }
                }
            )

            Text(
                text = modeHint ?: when {
                    isLight && currentMode == OutletControlMode.AUTO ->
                        "Daily schedule: $savedPowerOnFormatted – $savedPowerOffFormatted"
                    isLight ->
                        "Manual lighting control • Expand to edit schedule"
                    currentMode == OutletControlMode.AUTO && selectedSensorName != null ->
                        "Auto via $selectedSensorName (${device.sensorThresholdLow}–${device.sensorThresholdHigh} $rangeUnit)"
                    hasSensor && selectedSensorName != null ->
                        "Manual override • Linked to $selectedSensorName"
                    supportsSensorRange ->
                        "Manual control • Expand to link a sensor for Auto"
                    else ->
                        "Manual control"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (modeHint != null) {
                    LocalAppColors.current.warningTitle
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )

            if (expanded) {
                HorizontalDivider()

                if (isLight) {
                    Text(
                        "Daily Lighting Schedule",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Power ON", style = MaterialTheme.typography.labelLarge)
                            Text(
                                "%02d:%02d".format(powerOnHour, powerOnMinute),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            WheelTimePicker(
                                hour = powerOnHour,
                                minute = powerOnMinute,
                                onTimeChange = { hour, minute ->
                                    powerOnHour = hour
                                    powerOnMinute = minute
                                    scheduleSavedMessage = false
                                }
                            )
                        }
                        Column(Modifier.weight(1f)) {
                            Text("Power OFF", style = MaterialTheme.typography.labelLarge)
                            Text(
                                "%02d:%02d".format(powerOffHour, powerOffMinute),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            WheelTimePicker(
                                hour = powerOffHour,
                                minute = powerOffMinute,
                                onTimeChange = { hour, minute ->
                                    powerOffHour = hour
                                    powerOffMinute = minute
                                    scheduleSavedMessage = false
                                }
                            )
                        }
                    }

                    Text(
                        "Scroll the hour and minute wheels to choose a time. Times use the 24-hour clock, and the schedule repeats daily when set to AUTO.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (scheduleSavedMessage) {
                        Text(
                            "Lighting schedule saved.",
                            style = MaterialTheme.typography.bodySmall,
                            color = LocalAppColors.current.statusOnText
                        )
                    }

                    Button(
                        onClick = {
                            onSaveLightingSchedule(
                                device.controlModeAuto,
                                powerOnTime,
                                powerOffTime
                            )
                            scheduleSavedMessage = true
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = LocalAppColors.current.actionButton,
                            contentColor = Color.White
                        )
                    ) {
                        Text("Save Lighting Schedule")
                    }
                } else {
                    Text("Connected Sensor", style = MaterialTheme.typography.titleSmall)
                    Box {
                        OutlinedButton(
                            onClick = { sensorMenuExpanded = true },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                selectedSensorName ?: "Select a sensor"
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
                                        modeHint = null
                                        onSensorSelected(sensor.id)
                                        sensorMenuExpanded = false
                                    }
                                )
                            }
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
                                "In AUTO mode, the heat pad turns on below the minimum temperature and off above the maximum."
                            } else {
                                "In AUTO mode, the humidifier turns on below the minimum humidity and off above the maximum."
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
                                containerColor = LocalAppColors.current.actionButton,
                                contentColor = Color.White
                            )
                        ) {
                            Text("Save Operating Range")
                        }
                    } else if (supportsSensorRange) {
                        Text(
                            "Assign a sensor above to enable Auto mode and configure its operating range.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            "Sensor-based automatic control is not configured for this device type.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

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
            }
        }
    }
}

@Composable
private fun ControllerCameraDialog(
    terrariumId: String,
    deviceId: String,
    cameraState: ControllerCameraState,
    allTerrariums: List<Terrarium>,
    currentSlot: Int,
    currentStreamPath: String,
    isSubmitting: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onConfirm: (slot: Int, streamPath: String) -> Unit
) {
    val firstAvailableSlot = (1..LivestreamRepository.MAX_CAMERAS_PER_CONTROLLER)
        .firstOrNull { slot ->
            val existing = cameraState.slots[slot]
            existing == null || existing.terrariumId == terrariumId
        } ?: 1

    var selectedSlot by remember(currentSlot, deviceId) {
        mutableIntStateOf(
            if (currentSlot in 1..LivestreamRepository.MAX_CAMERAS_PER_CONTROLLER) {
                currentSlot
            } else {
                firstAvailableSlot
            }
        )
    }
    var streamPathInput by remember(currentSlot, currentStreamPath, deviceId) {
        mutableStateOf(
            currentStreamPath.ifBlank {
                LivestreamRepository.defaultStreamPath(deviceId, selectedSlot)
            }
        )
    }
    var hasManualPathEdit by remember(currentSlot, currentStreamPath, deviceId) {
        mutableStateOf(
            currentStreamPath.isNotBlank() &&
                currentStreamPath != LivestreamRepository.defaultStreamPath(deviceId, selectedSlot)
        )
    }
    var validationError by remember { mutableStateOf<String?>(null) }

    val normalizedPath = LivestreamRepository.normalizeStreamPath(streamPathInput)
    val isPathValid = LivestreamRepository.isValidStreamPath(normalizedPath)
    val selectedSlotAssignment = cameraState.slots[selectedSlot]
    val selectedSlotUsedByOther =
        selectedSlotAssignment != null && selectedSlotAssignment.terrariumId != terrariumId
    val otherSlotWithSamePath = cameraState.slots.values.firstOrNull {
        it.slot != selectedSlot &&
            it.terrariumId != terrariumId &&
            it.streamPath.equals(normalizedPath, ignoreCase = true)
    }
    val previewHlsUrl = if (isPathValid && cameraState.baseUrl.isNotBlank()) {
        LivestreamRepository.buildHlsUrl(cameraState.baseUrl, normalizedPath)
    } else {
        ""
    }

    AlertDialog(
        onDismissRequest = {
            if (!isSubmitting) onDismiss()
        },
        title = {
            Text(
                text = if (currentSlot > 0) "Change Camera Feed" else "Assign Camera Feed",
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Each Raspberry Pi controller supports up to ${LivestreamRepository.MAX_CAMERAS_PER_CONTROLLER} camera feeds. Pick a slot and confirm its MediaMTX stream path.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                for (slot in 1..LivestreamRepository.MAX_CAMERAS_PER_CONTROLLER) {
                    val slotAssignment = cameraState.slots[slot]
                    val usedByOther =
                        slotAssignment != null && slotAssignment.terrariumId != terrariumId
                    val otherTerrariumName = if (usedByOther) {
                        allTerrariums.firstOrNull { it.id == slotAssignment.terrariumId }?.name
                            ?: "another terrarium"
                    } else {
                        null
                    }
                    val isSelected = selectedSlot == slot
                    val defaultPathForSlot = LivestreamRepository.defaultStreamPath(deviceId, slot)

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = when {
                            usedByOther -> LocalAppColors.current.disabledSurface
                            isSelected -> LocalAppColors.current.selectedCardBackground
                            else -> MaterialTheme.colorScheme.surfaceContainer
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = when {
                                    usedByOther -> MaterialTheme.colorScheme.outlineVariant
                                    isSelected -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.outlineVariant
                                },
                                shape = RoundedCornerShape(12.dp)
                            )
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(enabled = !isSubmitting && !usedByOther) {
                                selectedSlot = slot
                                validationError = null
                                if (!hasManualPathEdit) {
                                    streamPathInput = defaultPathForSlot
                                }
                            }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = isSelected,
                                enabled = !isSubmitting && !usedByOther,
                                onClick = {
                                    selectedSlot = slot
                                    validationError = null
                                    if (!hasManualPathEdit) {
                                        streamPathInput = defaultPathForSlot
                                    }
                                },
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = MaterialTheme.colorScheme.primary
                                )
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Camera $slot",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (usedByOther) {
                                        LocalAppColors.current.disabledContent
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    }
                                )
                                Text(
                                    text = when {
                                        usedByOther -> "In use by $otherTerrariumName (/${slotAssignment?.streamPath})"
                                        slotAssignment?.terrariumId == terrariumId ->
                                            "Currently assigned (/${slotAssignment.streamPath})"
                                        else -> "Available • default: /$defaultPathForSlot"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (usedByOther) {
                                        LocalAppColors.current.disabledContent
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = streamPathInput,
                    onValueChange = { newValue ->
                        streamPathInput = newValue
                        hasManualPathEdit = true
                        validationError = null
                    },
                    label = { Text("MediaMTX Stream Path") },
                    prefix = { Text("/") },
                    singleLine = true,
                    enabled = !isSubmitting,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val defaultForSelected =
                        LivestreamRepository.defaultStreamPath(deviceId, selectedSlot)
                    TextButton(
                        enabled = !isSubmitting,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        onClick = {
                            streamPathInput = defaultForSelected
                            hasManualPathEdit = false
                            validationError = null
                        }
                    ) {
                        Text("Use controller default", color = MaterialTheme.colorScheme.primary)
                    }
                    TextButton(
                        enabled = !isSubmitting,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        onClick = {
                            streamPathInput = "cam"
                            hasManualPathEdit = true
                            validationError = null
                        }
                    ) {
                        Text("Use /cam", color = MaterialTheme.colorScheme.primary)
                    }
                }

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "Resolved HLS URL",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = when {
                                previewHlsUrl.isNotBlank() -> previewHlsUrl
                                cameraState.baseUrl.isBlank() ->
                                    "Waiting for DigitalOcean tunnel URL in settings/livestream..."
                                else -> "Enter a valid stream path (letters, numbers, -, _)."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                val inlineError = validationError
                    ?: errorMessage
                    ?: when {
                        selectedSlotUsedByOther ->
                            "Camera $selectedSlot is already assigned to another terrarium."
                        otherSlotWithSamePath != null ->
                            "Path '/$normalizedPath' is already used by Camera ${otherSlotWithSamePath.slot} on this controller."
                        else -> null
                    }

                if (!inlineError.isNullOrBlank()) {
                    Text(
                        text = inlineError,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !isSubmitting &&
                    !selectedSlotUsedByOther &&
                    otherSlotWithSamePath == null &&
                    isPathValid,
                onClick = {
                    if (!isPathValid) {
                        validationError =
                            "Use 1–64 characters: letters, numbers, hyphens, or underscores."
                    } else {
                        onConfirm(selectedSlot, normalizedPath)
                    }
                }
            ) {
                if (isSubmitting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    Text(
                        text = if (currentSlot > 0) "Save Camera" else "Assign",
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        dismissButton = {
            TextButton(
                enabled = !isSubmitting,
                onClick = onDismiss
            ) {
                Text("Cancel")
            }
        }
    )
}
