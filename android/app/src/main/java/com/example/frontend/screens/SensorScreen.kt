package com.example.frontend.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import kotlinx.coroutines.delay

import com.example.frontend.data.SensorThresholds
import com.example.frontend.components.TopBar
import com.example.frontend.data.SensorReading
import com.example.frontend.data.SensorRepository
import com.example.frontend.ui.theme.FrontendTheme
import com.example.frontend.ui.theme.LocalAppColors
import com.example.frontend.data.Measurement

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete

import java.text.SimpleDateFormat
import java.util.Locale

data class SensorSettings(
    val sensorId: String,
    val minTemperature: Double,
    val maxTemperature: Double,
    val minHumidity: Double,
    val maxHumidity: Double
)

@Composable
fun SensorScreen(
    sensorId: String,
    terrariumId: String,
    onBackClick: () -> Unit = {},
    onTerrariumClick: (String) -> Unit = {},
    onSaveSettings: (SensorSettings) -> Unit = {}
) {

    var sensor by remember(sensorId, terrariumId) {
        mutableStateOf<SensorReading?>(null)
    }

    var errorMessage by remember {
        mutableStateOf<String?>(null)
    }

    // Editable sensor thresholds
    var minTemperature by remember(sensorId) {
        mutableStateOf("18.0")
    }

    var maxTemperature by remember(sensorId) {
        mutableStateOf("30.0")
    }

    var minHumidity by remember(sensorId) {
        mutableStateOf("50.0")
    }

    var maxHumidity by remember(sensorId) {
        mutableStateOf("80.0")
    }

    // 30-character limit warnings
    var minTemperatureLimitWarning by remember { mutableStateOf(false) }
    var maxTemperatureLimitWarning by remember { mutableStateOf(false) }
    var minHumidityLimitWarning by remember { mutableStateOf(false) }
    var maxHumidityLimitWarning by remember { mutableStateOf(false) }

    var validationError by remember {
        mutableStateOf<String?>(null)
    }

    var history by remember(sensorId) {
        mutableStateOf<List<Measurement>>(emptyList())
    }

    var historyError by remember {
        mutableStateOf<String?>(null)
    }

    var showRemoveConfirmation by remember {
        mutableStateOf(false)
    }

    var isRemoving by remember {
        mutableStateOf(false)
    }

    var settingsSaveMessage by remember {
        mutableStateOf<String?>(null)
    }

    val repository = remember {
        SensorRepository.create()
    }

    // Listen for updates to the selected sensor and its history
    DisposableEffect(sensorId, terrariumId, repository) {

        var sensorListener: com.google.firebase.firestore.ListenerRegistration? = null
        var historyListener: com.google.firebase.firestore.ListenerRegistration? = null

        if (repository != null) {

            sensorListener = repository.listenToSensor(
                terrariumId = terrariumId,
                sensorId = sensorId,
                onUpdate = { reading ->
                    sensor = reading
                    errorMessage = null
                },
                onError = { exception ->
                    errorMessage = exception.message
                        ?: "Unable to load sensor readings."
                }
            )

            historyListener = repository.listenToHistory(
                terrariumId = terrariumId,
                sensorId = sensorId,
                onUpdate = { measurements ->
                    history = measurements
                    historyError = null
                },
                onError = { exception ->
                    historyError = exception.message
                        ?: "Unable to load sensor history."
                }
            )

        } else {
            errorMessage = "Unable to connect to Firestore."
            historyError = "Unable to connect to Firestore."
        }

        onDispose {
            sensorListener?.remove()
            historyListener?.remove()
        }
    }

    // Listen for threshold settings
    DisposableEffect(sensorId, terrariumId, repository) {

        if (repository == null) {
            settingsSaveMessage = "Unable to connect to Firestore."
            onDispose { }
        } else {

            val settingsListener =
                repository.listenToSensorSettings(
                    terrariumId = terrariumId,
                    sensorId = sensorId,

                    onUpdate = { settings ->
                        if (settings != null) {
                            minTemperature =
                                settings.minTemperature.toString()

                            maxTemperature =
                                settings.maxTemperature.toString()

                            minHumidity =
                                settings.minHumidity.toString()

                            maxHumidity =
                                settings.maxHumidity.toString()
                        }
                    },

                    onError = { exception ->
                        settingsSaveMessage =
                            exception.message ?: "Failed to load settings."
                    }
                )

            onDispose {
                settingsListener.remove()
            }
        }
    }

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

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {

            // Sensor title and remove button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {

                Text(
                    text = sensor?.displayName
                        ?.takeIf { it.isNotBlank() }
                        ?: sensorId,
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.weight(1f)
                )

                IconButton(
                    onClick = {
                        showRemoveConfirmation = true
                    },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Remove Sensor",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // Live readings
            Text(
                text = "Live Sensor Readings",
                style = MaterialTheme.typography.titleLarge
            )

            if (sensor != null) {

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {

                    ReadingCard(
                        title = "Temperature",
                        value = "%.1f °C".format(sensor!!.temperatureC),
                        modifier = Modifier.weight(1f)
                    )

                    ReadingCard(
                        title = "Humidity",
                        value = "%.1f %%".format(sensor!!.humidityPct),
                        modifier = Modifier.weight(1f)
                    )
                }

                // Sensor hardware information
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {

                        Text(
                            text = "Sensor Information",
                            style = MaterialTheme.typography.titleMedium
                        )

                        HorizontalDivider()

                        if (sensor!!.function.isNotBlank()) {
                            InfoRow("Function", sensor!!.function)
                        }
                        if (sensor!!.model.isNotBlank()) {
                            InfoRow("Model", sensor!!.model)
                        }
                        InfoRow("Sensor ID", sensor!!.id)
                    }
                }

            } else {
                Text(
                    text = errorMessage ?: "Loading sensor readings..."
                )
            }

            // Sensor History
            Text(
                text = "Sensor History",
                style = MaterialTheme.typography.titleLarge
            )

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp)
                ) {

                    if (historyError != null) {

                        Text(
                            text = historyError ?: "Unable to load history.",
                            color = MaterialTheme.colorScheme.error
                        )

                    } else if (history.isEmpty()) {

                        Text(
                            text = "No historical measurements available."
                        )

                    } else {

                        val historyDateFormat = remember {
                            SimpleDateFormat(
                                "MMM dd, yyyy - HH:mm:ss",
                                Locale.getDefault()
                            )
                        }

                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(240.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {

                            items(
                                items = history,
                                key = { it.id },
                                contentType = { "measurement" }
                            ) { measurement ->

                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 6.dp)
                                ) {

                                    Text(
                                        text = measurement.recordedAt?.let {
                                            historyDateFormat.format(it)
                                        } ?: "Unknown date",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {

                                        Text(
                                            text = "Temperature: %.1f °C".format(
                                                measurement.temperatureC
                                            ),
                                            style = MaterialTheme.typography.bodyMedium
                                        )

                                        Text(
                                            text = "Humidity: %.1f %%".format(
                                                measurement.humidityPct
                                            ),
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                    }

                                    HorizontalDivider(
                                        modifier = Modifier.padding(top = 8.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Editable settings
            Text(
                text = "Sensor Settings",
                style = MaterialTheme.typography.titleLarge
            )

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {

                    // Temperature thresholds
                    Text(
                        text = "Temperature Thresholds",
                        style = MaterialTheme.typography.titleMedium
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {

                        ThresholdField(
                            label = "Min (°C)",
                            value = minTemperature,
                            onValueChange = { newText ->
                                if (newText.length <= 30) {
                                    minTemperature = newText
                                } else {
                                    minTemperatureLimitWarning = true
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )

                        ThresholdField(
                            label = "Max (°C)",
                            value = maxTemperature,
                            onValueChange = { newText ->
                                if (newText.length <= 30) {
                                    maxTemperature = newText
                                } else {
                                    maxTemperatureLimitWarning = true
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    if (minTemperatureLimitWarning) {
                        Text(
                            text = "Maximum of 30 characters.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )

                        LaunchedEffect(minTemperatureLimitWarning) {
                            delay(2000)
                            minTemperatureLimitWarning = false
                        }
                    }

                    if (maxTemperatureLimitWarning) {
                        Text(
                            text = "Maximum of 30 characters.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )

                        LaunchedEffect(maxTemperatureLimitWarning) {
                            delay(2000)
                            maxTemperatureLimitWarning = false
                        }
                    }

                    HorizontalDivider()

                    // Humidity thresholds
                    Text(
                        text = "Humidity Thresholds",
                        style = MaterialTheme.typography.titleMedium
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {

                        ThresholdField(
                            label = "Min (%)",
                            value = minHumidity,
                            onValueChange = { newText ->
                                if (newText.length <= 30) {
                                    minHumidity = newText
                                } else {
                                    minHumidityLimitWarning = true
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )

                        ThresholdField(
                            label = "Max (%)",
                            value = maxHumidity,
                            onValueChange = { newText ->
                                if (newText.length <= 30) {
                                    maxHumidity = newText
                                } else {
                                    maxHumidityLimitWarning = true
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    if (minHumidityLimitWarning) {
                        Text(
                            text = "Maximum of 30 characters.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )

                        LaunchedEffect(minHumidityLimitWarning) {
                            delay(2000)
                            minHumidityLimitWarning = false
                        }
                    }

                    if (maxHumidityLimitWarning) {
                        Text(
                            text = "Maximum of 30 characters.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )

                        LaunchedEffect(maxHumidityLimitWarning) {
                            delay(2000)
                            maxHumidityLimitWarning = false
                        }
                    }

                    // Validation error
                    if (validationError != null) {
                        Text(
                            text = validationError ?: "",
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    // Save button
                    Button(
                        onClick = {

                            val minTemp = minTemperature.toDoubleOrNull()
                            val maxTemp = maxTemperature.toDoubleOrNull()
                            val minHum = minHumidity.toDoubleOrNull()
                            val maxHum = maxHumidity.toDoubleOrNull()

                            if (
                                minTemp == null ||
                                maxTemp == null ||
                                minHum == null ||
                                maxHum == null
                            ) {
                                validationError =
                                    "Please enter valid numbers."

                            } else if (
                                minTemp >= maxTemp ||
                                minHum >= maxHum ||
                                minHum < 0 ||
                                maxHum > 100
                            ) {
                                validationError =
                                    "Check minimum and maximum values. " +
                                            "Humidity must be between 0 and 100."

                            } else if (repository == null) {
                                validationError =
                                    "Unable to connect to Firestore."

                            } else {

                                validationError = null
                                settingsSaveMessage = "Saving settings..."

                                val thresholds = SensorThresholds(
                                    minTemperature = minTemp,
                                    maxTemperature = maxTemp,
                                    minHumidity = minHum,
                                    maxHumidity = maxHum
                                )

                                repository.saveSensorSettings(
                                    terrariumId = terrariumId,
                                    sensorId = sensorId,
                                    settings = thresholds,

                                    onSuccess = {
                                        settingsSaveMessage =
                                            "Settings saved successfully."

                                        onSaveSettings(
                                            SensorSettings(
                                                sensorId = sensorId,
                                                minTemperature = minTemp,
                                                maxTemperature = maxTemp,
                                                minHumidity = minHum,
                                                maxHumidity = maxHum
                                            )
                                        )
                                    },

                                    onError = { exception ->
                                        settingsSaveMessage =
                                            "Failed to save: ${exception.message}"
                                    }
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = LocalAppColors.current.actionButton,
                            contentColor = Color.White
                        )
                    ) {
                        Text("Save Changes")
                    }

                    settingsSaveMessage?.let { message ->
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    // Remove sensor confirmation
    if (showRemoveConfirmation) {

        AlertDialog(
            onDismissRequest = {
                if (!isRemoving) {
                    showRemoveConfirmation = false
                }
            },
            title = {
                Text("Remove Sensor")
            },
            text = {
                Text(
                    "Are you sure you want to remove this sensor " +
                            "from its terrarium?"
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !isRemoving,
                    onClick = {

                        if (repository != null) {

                            isRemoving = true

                            repository.deleteSensor(
                                terrariumId = terrariumId,
                                sensorId = sensorId,

                                onSuccess = {
                                    isRemoving = false
                                    showRemoveConfirmation = false
                                    onBackClick()
                                },

                                onError = { exception ->
                                    isRemoving = false
                                    errorMessage = exception.message
                                        ?: "Failed to remove sensor."
                                }
                            )

                        } else {
                            errorMessage = "Unable to connect to Firestore."
                            showRemoveConfirmation = false
                        }
                    }
                ) {
                    if (isRemoving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text(
                            "Remove",
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isRemoving,
                    onClick = {
                        showRemoveConfirmation = false
                    }
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun ReadingCard(
    title: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall
            )

            Text(
                text = value,
                style = MaterialTheme.typography.headlineSmall
            )
        }
    }
}

@Composable
private fun InfoRow(
    label: String,
    value: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label)
        Text(text = value)
    }
}

@Composable
private fun ThresholdField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(text = label) },
        modifier = modifier,
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Decimal
        )
    )
}

@Preview(showBackground = true)
@Composable
fun SensorScreenPreview() {
    FrontendTheme {
        SensorScreen(
            sensorId = "sensor_00",
            terrariumId = "test_terrarium1"
        )
    }
}