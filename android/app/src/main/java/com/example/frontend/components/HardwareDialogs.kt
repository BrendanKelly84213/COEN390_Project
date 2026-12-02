package com.example.frontend.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.frontend.data.AvailableOutlet
import com.example.frontend.data.AvailableSensor
import com.example.frontend.data.SupportedSensorModel
import com.example.frontend.data.Terrarium
import com.example.frontend.ui.theme.LocalAppColors
import kotlinx.coroutines.delay

private const val MAX_NAME_LENGTH = 30

private fun firstOpenOutletPosition(
    powerSource: String,
    occupiedPositions: Set<Pair<Int, Int>>,
): Pair<Int, Int> {
    val candidates = if (powerSource == "WALL") {
        listOf(1 to 0, 1 to 1, 2 to 0, 2 to 1)
    } else {
        listOf(1 to 0, 2 to 0, 3 to 0, 4 to 0)
    }
    return candidates.firstOrNull { it !in occupiedPositions } ?: candidates.first()
}

private fun sensorBusColumn(sensor: AvailableSensor): Int? {
    val fromBusId = sensor.busId.trim().toIntOrNull()
    if (fromBusId != null && fromBusId in 0..3) {
        return fromBusId
    }
    val position = sensor.id.removePrefix("sensor_")
    return if (position.length == 2) {
        position[0].digitToIntOrNull()?.takeIf { it in 0..3 }
    } else {
        null
    }
}

// ---------------------------------------------------------
// ADD PHYSICAL DEVICE DIALOG
// Supports registering a new physical device directly onto
// an open port, or optionally assigning an existing
// unassigned device if one is present.
// ---------------------------------------------------------

@Composable
fun AddPhysicalDeviceDialog(
    registeredOutlets: List<AvailableOutlet>,
    unassignedOutlets: List<AvailableOutlet> = emptyList(),
    isSubmitting: Boolean = false,
    errorMessage: String? = null,
    title: String = "Add Device",
    confirmLabel: String = "Add Device",
    onDismiss: () -> Unit,
    onAddNew: (name: String, type: String, powerSource: String, column: Int, row: Int) -> Unit,
    onAssignExisting: ((AvailableOutlet) -> Unit)? = null,
) {
    val canAssignExisting = (onAssignExisting != null) && unassignedOutlets.isNotEmpty()
    val hasOpenWallSlot =
        registeredOutlets.count { it.switchable && it.powerSource == "WALL" } < 4
    val hasOpenLowPowerSlot =
        registeredOutlets.count { it.switchable && it.powerSource == "LOW_POWER" } < 4
    val hasAnyOpenSlot = hasOpenWallSlot || hasOpenLowPowerSlot

    var useExisting by remember(canAssignExisting, hasAnyOpenSlot) {
        mutableStateOf(!hasAnyOpenSlot && canAssignExisting)
    }
    var selectedExistingOutletId by remember { mutableStateOf("") }

    var name by remember { mutableStateOf("") }
    var nameLimitWarning by remember { mutableStateOf(false) }
    var deviceType by remember { mutableStateOf("Heat") }
    var powerSource by remember {
        mutableStateOf(if (hasOpenWallSlot || !hasOpenLowPowerSlot) "WALL" else "LOW_POWER")
    }

    LaunchedEffect(nameLimitWarning) {
        if (nameLimitWarning) {
            delay(2000)
            nameLimitWarning = false
        }
    }

    val occupiedPositions = remember(registeredOutlets, powerSource) {
        registeredOutlets
            .asSequence()
            .filter { it.powerSource == powerSource }
            .map { it.physicalColumn to it.physicalRow }
            .toSet()
    }

    val initialPosition = remember(powerSource, occupiedPositions) {
        firstOpenOutletPosition(powerSource, occupiedPositions)
    }

    var selectedColumn by remember(powerSource) { mutableIntStateOf(initialPosition.first) }
    var selectedRow by remember(powerSource) { mutableIntStateOf(initialPosition.second) }

    val gpio = when (powerSource) {
        "WALL" -> when (selectedColumn to selectedRow) {
            1 to 0 -> 18
            1 to 1 -> 25
            2 to 0 -> 26
            2 to 1 -> 16
            else -> -1
        }

        else -> when (selectedColumn) {
            1 -> 24
            2 -> 19
            3 -> 17
            4 -> 27
            else -> -1
        }
    }

    val selectedPositionOccupied = (selectedColumn to selectedRow) in occupiedPositions
    val selectedExistingOutlet = unassignedOutlets.firstOrNull { it.id == selectedExistingOutletId }

    AlertDialog(
        onDismissRequest = {
            if (!isSubmitting) onDismiss()
        },
        title = {
            Text(title)
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (canAssignExisting) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = !useExisting,
                            onClick = { useExisting = false },
                            enabled = hasAnyOpenSlot && !isSubmitting,
                            label = { Text("New Device") }
                        )
                        FilterChip(
                            selected = useExisting,
                            onClick = { useExisting = true },
                            enabled = !isSubmitting,
                            label = { Text("Unassigned (${unassignedOutlets.size})") }
                        )
                    }
                }

                if (useExisting && canAssignExisting) {
                    Text(
                        "Select a previously registered device to assign to this terrarium.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    unassignedOutlets.forEach { outlet ->
                        val isSelected = selectedExistingOutletId == outlet.id
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .border(
                                    width = if (isSelected) 2.dp else 1.dp,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.outlineVariant,
                                    shape = RoundedCornerShape(10.dp)
                                )
                                .clickable(enabled = !isSubmitting) {
                                    selectedExistingOutletId = outlet.id
                                },
                            colors = CardDefaults.cardColors(
                                containerColor = if (isSelected) {
                                    LocalAppColors.current.selectedCardBackground
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainer
                                }
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = {
                                        if (!isSubmitting) selectedExistingOutletId = outlet.id
                                    }
                                )
                                Column {
                                    Text(
                                        outlet.name.ifBlank { outlet.id },
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        "${outlet.type.ifBlank { "Device" }} • " +
                                                if (outlet.powerSource == "LOW_POWER") "5V / Low Power" else "Wall Power",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                } else {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { newValue ->
                            if (newValue.length <= MAX_NAME_LENGTH) {
                                name = newValue
                                nameLimitWarning = false
                            } else {
                                nameLimitWarning = true
                            }
                        },
                        label = { Text("Device Name") },
                        placeholder = { Text("e.g. Heat Lamp") },
                        singleLine = true,
                        enabled = !isSubmitting,
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (nameLimitWarning) {
                        Text(
                            "Maximum of $MAX_NAME_LENGTH characters.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }

                    Text(
                        "Device Type",
                        fontWeight = FontWeight.Bold
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf("Heat", "Light", "Humidity").forEach { type ->
                            FilterChip(
                                selected = deviceType == type,
                                onClick = { deviceType = type },
                                enabled = !isSubmitting,
                                label = { Text(type) }
                            )
                        }
                    }

                    Text(
                        "Power Connection",
                        fontWeight = FontWeight.Bold
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = powerSource == "WALL",
                            onClick = {
                                powerSource = "WALL"
                                val next = firstOpenOutletPosition(
                                    "WALL",
                                    registeredOutlets
                                        .asSequence()
                                        .filter { it.powerSource == "WALL" }
                                        .map { it.physicalColumn to it.physicalRow }
                                        .toSet()
                                )
                                selectedColumn = next.first
                                selectedRow = next.second
                            },
                            enabled = !isSubmitting,
                            label = { Text("Wall Power") }
                        )

                        FilterChip(
                            selected = powerSource == "LOW_POWER",
                            onClick = {
                                powerSource = "LOW_POWER"
                                val next = firstOpenOutletPosition(
                                    "LOW_POWER",
                                    registeredOutlets
                                        .asSequence()
                                        .filter { it.powerSource == "LOW_POWER" }
                                        .map { it.physicalColumn to it.physicalRow }
                                        .toSet()
                                )
                                selectedColumn = next.first
                                selectedRow = next.second
                            },
                            enabled = !isSubmitting,
                            label = { Text("5V / Low Power") }
                        )
                    }

                    Text(
                        "Select Physical Connection",
                        fontWeight = FontWeight.Bold
                    )

                    if (powerSource == "WALL") {
                        // WALL POWER: 2 rows x 3 columns
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // First column: always-on connections
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                repeat(2) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .aspectRatio(1f)
                                            .background(
                                                MaterialTheme.colorScheme.surfaceVariant,
                                                RoundedCornerShape(10.dp)
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally
                                        ) {
                                            Text(
                                                "0",
                                                fontWeight = FontWeight.Bold
                                            )
                                            Text(
                                                "Always On",
                                                style = MaterialTheme.typography.labelSmall
                                            )
                                        }
                                    }
                                }
                            }

                            VerticalDivider(
                                modifier = Modifier.height(120.dp),
                                color = MaterialTheme.colorScheme.outline
                            )

                            // Selectable columns 1 and 2
                            Row(
                                modifier = Modifier.weight(2f),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                (1..2).forEach { column ->
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        (0..1).forEach { row ->
                                            val position = column to row
                                            val occupied = position in occupiedPositions
                                            val selected =
                                                selectedColumn == column && selectedRow == row

                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .aspectRatio(1f)
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(
                                                        when {
                                                            occupied ->
                                                                MaterialTheme.colorScheme.surfaceVariant

                                                            selected ->
                                                                LocalAppColors.current.actionButton

                                                            else ->
                                                                MaterialTheme.colorScheme.surface
                                                        }
                                                    )
                                                    .border(
                                                        width = 1.dp,
                                                        color = when {
                                                            selected -> MaterialTheme.colorScheme.primary
                                                            occupied -> MaterialTheme.colorScheme.outlineVariant
                                                            else -> MaterialTheme.colorScheme.outline
                                                        },
                                                        shape = RoundedCornerShape(10.dp)
                                                    )
                                                    .clickable(
                                                        enabled = !occupied && !isSubmitting
                                                    ) {
                                                        selectedColumn = column
                                                        selectedRow = row
                                                    },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    "$column,$row",
                                                    color = when {
                                                        selected -> Color.White
                                                        occupied -> MaterialTheme.colorScheme.onSurfaceVariant
                                                        else -> MaterialTheme.colorScheme.onSurface
                                                    },
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        // LOW POWER: four selectable squares in one row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            (1..4).forEach { column ->
                                val position = column to 0
                                val occupied = position in occupiedPositions
                                val selected = selectedColumn == column

                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .aspectRatio(1f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            when {
                                                occupied ->
                                                    MaterialTheme.colorScheme.surfaceVariant

                                                selected ->
                                                    LocalAppColors.current.actionButton

                                                else ->
                                                    MaterialTheme.colorScheme.surface
                                            }
                                        )
                                        .border(
                                            width = 1.dp,
                                            color = when {
                                                selected -> MaterialTheme.colorScheme.primary
                                                occupied -> MaterialTheme.colorScheme.outlineVariant
                                                else -> MaterialTheme.colorScheme.outline
                                            },
                                            shape = RoundedCornerShape(10.dp)
                                        )
                                        .clickable(enabled = !occupied && !isSubmitting) {
                                            selectedColumn = column
                                            selectedRow = 0
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        column.toString(),
                                        fontWeight = FontWeight.Bold,
                                        color = when {
                                            selected -> Color.White
                                            occupied -> MaterialTheme.colorScheme.onSurfaceVariant
                                            else -> MaterialTheme.colorScheme.onSurface
                                        }
                                    )
                                }
                            }
                        }
                    }

                    if (selectedPositionOccupied) {
                        Text(
                            "This connection is already registered.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                errorMessage?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            if (useExisting && canAssignExisting) {
                TextButton(
                    enabled = selectedExistingOutlet != null && !isSubmitting,
                    onClick = {
                        selectedExistingOutlet?.let { onAssignExisting(it) }
                    }
                ) {
                    if (isSubmitting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text("Assign", color = MaterialTheme.colorScheme.primary)
                    }
                }
            } else {
                TextButton(
                    enabled = name.isNotBlank() &&
                            !selectedPositionOccupied &&
                            gpio >= 0 &&
                            !isSubmitting,
                    onClick = {
                        onAddNew(
                            name.trim(),
                            deviceType,
                            powerSource,
                            selectedColumn,
                            selectedRow
                        )
                    }
                ) {
                    if (isSubmitting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text(confirmLabel, color = MaterialTheme.colorScheme.primary)
                    }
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

// ---------------------------------------------------------
// ADD SENSOR DIALOG
// Populates sensor models from Firestore's global
// `supported_sensors` collection. Each matrix column
// represents an I2C bus, and the I2C address comes from
// the selected sensor model. Duplicate models or duplicate
// I2C addresses on the same column (bus) are blocked.
// ---------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddSensorDialog(
    registeredSensors: List<AvailableSensor>,
    supportedSensors: List<SupportedSensorModel>,
    unassignedSensors: List<AvailableSensor> = emptyList(),
    isLoadingModels: Boolean = false,
    isSubmitting: Boolean = false,
    errorMessage: String? = null,
    title: String = "Add Sensor",
    confirmLabel: String = "Add Sensor",
    onDismiss: () -> Unit,
    onAddNew: (
        model: String,
        displayName: String,
        column: Int,
        row: Int,
        i2cAddress: String,
        sensorType: String,
        sensorFunction: String,
    ) -> Unit,
    onAssignExisting: ((AvailableSensor) -> Unit)? = null,
) {
    val canAssignExisting = (onAssignExisting != null) && unassignedSensors.isNotEmpty()
    val hasOpenPort = registeredSensors.size < 16

    var useExisting by remember(canAssignExisting, hasOpenPort) {
        mutableStateOf(!hasOpenPort && canAssignExisting)
    }
    var selectedExistingSensorId by remember { mutableStateOf("") }

    var sensorName by remember { mutableStateOf("") }
    var nameLimitWarning by remember { mutableStateOf(false) }
    var selectedModel by remember { mutableStateOf<SupportedSensorModel?>(null) }
    var modelDropdownExpanded by remember { mutableStateOf(false) }
    var selectedColumn by remember { mutableIntStateOf(-1) }
    var selectedRow by remember { mutableIntStateOf(-1) }
    var validationError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(nameLimitWarning) {
        if (nameLimitWarning) {
            delay(2000)
            nameLimitWarning = false
        }
    }

    // Keep selectedModel synced if supportedSensors updates from Firestore.
    LaunchedEffect(supportedSensors) {
        val current = selectedModel
        if (current != null && supportedSensors.none { it.id == current.id }) {
            selectedModel = supportedSensors.firstOrNull {
                it.model.equals(current.model, ignoreCase = true)
            }
        }
    }

    // Extract occupied matrix positions from registered sensor IDs.
    // Example: sensor_12 means column 1 (bus 1), row 2.
    val occupiedPositions = remember(registeredSensors) {
        registeredSensors.mapNotNull { sensor ->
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
    }

    fun hasBusConflict(column: Int, candidate: SupportedSensorModel?): Boolean {
        if (candidate == null || column !in 0..3) return false
        return registeredSensors.any { existing ->
            sensorBusColumn(existing) == column && (
                existing.model.equals(candidate.model, ignoreCase = true) ||
                    existing.i2cAddress.equals(candidate.i2cAddress, ignoreCase = true)
                )
        }
    }

    val conflictInSelectedColumn = hasBusConflict(selectedColumn, selectedModel)

    val selectedExistingSensor =
        unassignedSensors.firstOrNull { it.id == selectedExistingSensorId }

    AlertDialog(
        onDismissRequest = {
            if (!isSubmitting) onDismiss()
        },
        title = {
            Text(title)
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 600.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (canAssignExisting) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = !useExisting,
                            onClick = { useExisting = false },
                            enabled = hasOpenPort && !isSubmitting,
                            label = { Text("New Sensor") }
                        )
                        FilterChip(
                            selected = useExisting,
                            onClick = { useExisting = true },
                            enabled = !isSubmitting,
                            label = { Text("Unassigned (${unassignedSensors.size})") }
                        )
                    }
                }

                if (useExisting && canAssignExisting) {
                    Text(
                        "Select a previously registered sensor to assign to this terrarium.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    unassignedSensors.forEach { sensor ->
                        val isSelected = selectedExistingSensorId == sensor.id
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .border(
                                    width = if (isSelected) 2.dp else 1.dp,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.outlineVariant,
                                    shape = RoundedCornerShape(10.dp)
                                )
                                .clickable(enabled = !isSubmitting) {
                                    selectedExistingSensorId = sensor.id
                                },
                            colors = CardDefaults.cardColors(
                                containerColor = if (isSelected) {
                                    LocalAppColors.current.selectedCardBackground
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainer
                                }
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = {
                                        if (!isSubmitting) selectedExistingSensorId = sensor.id
                                    }
                                )
                                Column {
                                    Text(
                                        sensor.displayName.ifBlank { sensor.id },
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        buildString {
                                            append(sensor.functionLabel)
                                            if (sensor.model.isNotBlank() &&
                                                !sensor.model.equals(sensor.functionLabel, ignoreCase = true)
                                            ) {
                                                append(" • ")
                                                append(sensor.model)
                                            }
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Text(
                        "Sensor Information",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )

                    OutlinedTextField(
                        value = sensorName,
                        onValueChange = { newValue ->
                            if (newValue.length <= MAX_NAME_LENGTH) {
                                sensorName = newValue
                                nameLimitWarning = false
                                validationError = null
                            } else {
                                nameLimitWarning = true
                            }
                        },
                        label = { Text("Sensor Name") },
                        placeholder = { Text("e.g. Left Side") },
                        singleLine = true,
                        enabled = !isSubmitting,
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (nameLimitWarning) {
                        Text(
                            "Maximum of $MAX_NAME_LENGTH characters.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }

                    ExposedDropdownMenuBox(
                        expanded = modelDropdownExpanded,
                        onExpandedChange = {
                            if (!isSubmitting && supportedSensors.isNotEmpty()) {
                                modelDropdownExpanded = !modelDropdownExpanded
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedTextField(
                            value = selectedModel?.let {
                                if (it.function.isNotBlank() && !it.function.equals(it.model, ignoreCase = true)) {
                                    "${it.function} (${it.model})"
                                } else {
                                    it.model
                                }
                            } ?: "",
                            onValueChange = {},
                            readOnly = true,
                            enabled = !isSubmitting && supportedSensors.isNotEmpty(),
                            label = { Text("Sensor Function") },
                            placeholder = {
                                Text(
                                    when {
                                        isLoadingModels -> "Loading supported sensors..."
                                        supportedSensors.isEmpty() -> "No supported sensors found"
                                        else -> "Select a sensor"
                                    }
                                )
                            },
                            trailingIcon = {
                                ExposedDropdownMenuDefaults.TrailingIcon(
                                    expanded = modelDropdownExpanded
                                )
                            },
                            isError = validationError == "Select a sensor.",
                            modifier = Modifier
                                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                                .fillMaxWidth()
                        )

                        ExposedDropdownMenu(
                            expanded = modelDropdownExpanded,
                            onDismissRequest = { modelDropdownExpanded = false }
                        ) {
                            supportedSensors.forEach { option ->
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(
                                                option.functionLabel,
                                                fontWeight = FontWeight.Medium
                                            )
                                            if (option.model.isNotBlank() &&
                                                !option.model.equals(option.functionLabel, ignoreCase = true)
                                            ) {
                                                Text(
                                                    option.model,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    },
                                    onClick = {
                                        selectedModel = option
                                        modelDropdownExpanded = false
                                        validationError = null
                                        if (hasBusConflict(selectedColumn, option)) {
                                            selectedColumn = -1
                                            selectedRow = -1
                                        }
                                    }
                                )
                            }
                        }
                    }

                    if (!isLoadingModels && supportedSensors.isEmpty()) {
                        Text(
                            "No supported sensors were found.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }

                    if (conflictInSelectedColumn && selectedModel != null) {
                        Text(
                            "Another ${selectedModel!!.functionLabel} (${selectedModel!!.model}) sensor is already connected in Column $selectedColumn. Choose a different column.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }

                    HorizontalDivider()

                    Text(
                        "Select Physical Port",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )

                    Text(
                        "Two sensors of the same model cannot share a column. Choose any open port in a different column.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        repeat(4) { column ->
                            Text(
                                text = "Col $column",
                                modifier = Modifier.weight(1f),
                                textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    repeat(4) { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            repeat(4) { column ->
                                val selected =
                                    selectedColumn == column && selectedRow == row
                                val isOccupied =
                                    (column to row) in occupiedPositions
                                val columnConflict =
                                    hasBusConflict(column, selectedModel) && !isOccupied
                                val buttonEnabled =
                                    !isOccupied && !columnConflict && !isSubmitting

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
                                            selected -> LocalAppColors.current.actionButton
                                            isOccupied || columnConflict -> LocalAppColors.current.disabledSurface
                                            else -> MaterialTheme.colorScheme.surfaceVariant
                                        },
                                        contentColor = when {
                                            selected -> Color.White
                                            isOccupied || columnConflict -> LocalAppColors.current.disabledContent
                                            else -> MaterialTheme.colorScheme.primary
                                        },
                                        disabledContainerColor = LocalAppColors.current.disabledSurface,
                                        disabledContentColor = LocalAppColors.current.disabledContent
                                    )
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center
                                    ) {
                                        Text(
                                            "($column,$row)",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold
                                        )

                                        Text(
                                            when {
                                                isOccupied -> "In Use"
                                                columnConflict -> "Same Col"
                                                selected -> "Selected"
                                                else -> "Open"
                                            },
                                            textAlign = TextAlign.Center,
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider()

                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Function: ${selectedModel?.functionLabel ?: "Not selected"}",
                                fontWeight = FontWeight.Medium
                            )

                            Text(
                                text = "Model: ${selectedModel?.model ?: "Not selected"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Text(
                                text = "Port Position: ${
                                    if (selectedColumn >= 0 && selectedRow >= 0) {
                                        "($selectedColumn, $selectedRow)"
                                    } else {
                                        "Not selected"
                                    }
                                }",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                (validationError ?: errorMessage)?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            if (useExisting && canAssignExisting) {
                TextButton(
                    enabled = selectedExistingSensor != null && !isSubmitting,
                    onClick = {
                        selectedExistingSensor?.let { onAssignExisting(it) }
                    }
                ) {
                    if (isSubmitting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text("Assign", color = MaterialTheme.colorScheme.primary)
                    }
                }
            } else {
                TextButton(
                    enabled = !isSubmitting,
                    onClick = {
                        val chosenModel = selectedModel
                        when {
                            sensorName.isBlank() -> {
                                validationError = "Enter a sensor name."
                            }

                            chosenModel == null -> {
                                validationError = "Select a sensor."
                            }

                            selectedColumn !in 0..3 || selectedRow !in 0..3 -> {
                                validationError = "Select a physical port."
                            }

                            (selectedColumn to selectedRow) in occupiedPositions -> {
                                validationError =
                                    "That physical port is already registered."
                            }

                            hasBusConflict(selectedColumn, chosenModel) -> {
                                validationError =
                                    "Another ${chosenModel.functionLabel} (${chosenModel.model}) sensor is already connected in Column $selectedColumn. Choose a different column."
                            }

                            else -> {
                                onAddNew(
                                    chosenModel.model,
                                    sensorName.trim(),
                                    selectedColumn,
                                    selectedRow,
                                    chosenModel.i2cAddress,
                                    chosenModel.type,
                                    chosenModel.function
                                )
                            }
                        }
                    }
                ) {
                    if (isSubmitting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text(confirmLabel, color = MaterialTheme.colorScheme.primary)
                    }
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

// ---------------------------------------------------------
// ASSIGN / MOVE / UNASSIGN TERRARIUM DIALOG
// Lets the user associate hardware with a terrarium, move it
// between terrariums, or disassociate it while keeping its
// physical wiring registered on the controller box.
// ---------------------------------------------------------
@Composable
fun TerrariumAssignmentDialog(
    itemName: String,
    itemSubtitle: String,
    currentTerrariumId: String,
    terrariums: List<Terrarium>,
    isSubmitting: Boolean = false,
    errorMessage: String? = null,
    onDismiss: () -> Unit,
    onAssignOrMove: (targetTerrariumId: String) -> Unit,
    onUnassign: () -> Unit,
) {
    var selectedTerrariumId by remember(currentTerrariumId) {
        mutableStateOf(currentTerrariumId)
    }

    val dialogTitle = if (currentTerrariumId.isBlank()) {
        "Assign to Terrarium"
    } else {
        "Move or Unassign"
    }

    val confirmLabel = when {
        selectedTerrariumId.isBlank() -> "Unassign"
        currentTerrariumId.isBlank() -> "Assign"
        else -> "Move"
    }

    AlertDialog(
        onDismissRequest = {
            if (!isSubmitting) onDismiss()
        },
        title = {
            Text(
                text = dialogTitle,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = itemName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (itemSubtitle.isNotBlank()) {
                            Text(
                                text = itemSubtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Text(
                    text = "Choose a terrarium to associate this hardware with, or unassign it to keep it wired to the controller box.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                val unassignedSelected = selectedTerrariumId.isBlank()
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (unassignedSelected) {
                        LocalAppColors.current.selectedCardBackground
                    } else {
                        MaterialTheme.colorScheme.surfaceContainer
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(
                            width = if (unassignedSelected) 1.5.dp else 1.dp,
                            color = if (unassignedSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            },
                            shape = RoundedCornerShape(12.dp)
                        )
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = !isSubmitting) {
                            selectedTerrariumId = ""
                        }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = unassignedSelected,
                            onClick = { if (!isSubmitting) selectedTerrariumId = "" },
                            colors = RadioButtonDefaults.colors(
                                selectedColor = MaterialTheme.colorScheme.primary
                            )
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (currentTerrariumId.isBlank()) {
                                    "Unassigned (Current)"
                                } else {
                                    "Unassigned (Controller Box)"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Keep wired to controller without a terrarium",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                if (terrariums.isEmpty()) {
                    Text(
                        text = "No terrariums found yet. Create a terrarium first to assign hardware.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    terrariums.forEach { terrarium ->
                        val isSelected = selectedTerrariumId == terrarium.id
                        val isCurrent = currentTerrariumId == terrarium.id
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) {
                                LocalAppColors.current.selectedCardBackground
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(
                                    width = if (isSelected) 1.5.dp else 1.dp,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outlineVariant
                                    },
                                    shape = RoundedCornerShape(12.dp)
                                )
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(enabled = !isSubmitting) {
                                    selectedTerrariumId = terrarium.id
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
                                    onClick = {
                                        if (!isSubmitting) selectedTerrariumId = terrarium.id
                                    },
                                    colors = RadioButtonDefaults.colors(
                                        selectedColor = MaterialTheme.colorScheme.primary
                                    )
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = terrarium.name.ifBlank { terrarium.id },
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    if (isCurrent) {
                                        Text(
                                            text = "Currently assigned",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (!errorMessage.isNullOrBlank()) {
                    Text(
                        text = errorMessage,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !isSubmitting && selectedTerrariumId != currentTerrariumId,
                onClick = {
                    if (selectedTerrariumId.isBlank()) {
                        onUnassign()
                    } else {
                        onAssignOrMove(selectedTerrariumId)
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
                        text = confirmLabel,
                        color = if (selectedTerrariumId != currentTerrariumId) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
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
