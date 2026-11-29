
package com.example.frontend.data

import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query

data class SensorThresholds(
    val minTemperature: Double,
    val maxTemperature: Double,
    val minHumidity: Double,
    val maxHumidity: Double
)

// Represents a physical sensor registered with the Raspberry Pi.
data class AvailableSensor(
    val id: String,
    val model: String,
    val displayName: String,
    val busId: String,
    val i2cAddress: String,
    val assignedTerrariumId: String
)

class SensorRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance()
) {

    private val terrariumsCollection = firestore.collection("terrariums")
    private val availableSensorsCollection = firestore.collection("available_sensors")

    // --------------------------------------------------
    // REGISTER A PHYSICAL SENSOR
    // Saves the sensor in the global available_sensors collection.
    // It does not assign the sensor to a terrarium.
    // --------------------------------------------------

    fun addSensor(
        model: String,
        displayName: String,
        column: Int,
        row: Int,
        onSuccess: (String) -> Unit,
        onError: (Exception) -> Unit
    ) {
        if (column !in 0..3 || row !in 0..3) {
            onError(IllegalArgumentException("Invalid sensor location."))
            return
        }

        if (model.isBlank() || displayName.isBlank()) {
            onError(
                IllegalArgumentException("Please fill in all sensor information.")
            )
            return
        }

        val sensorId = "sensor_${column}${row}"

        // Bus and I2C address are determined by the column.
        val busId = column.toString()
        val i2cAddress = "0x${(0x44 + column).toString(16)}"

        val sensorReference =
            availableSensorsCollection.document(sensorId)

        val sensorData = hashMapOf(
            "display_name" to displayName.trim(),
            "model" to model.trim(),
            "bus_id" to busId,
            "i2c_address" to i2cAddress,
            "column" to column,
            "row" to row,
            "assigned_terrarium_id" to "",
            "created_at" to FieldValue.serverTimestamp()
        )

        firestore.runTransaction { transaction ->

            val existingSensor = transaction.get(sensorReference)

            if (existingSensor.exists()) {
                throw IllegalStateException(
                    "A sensor already exists at this matrix location."
                )
            }

            transaction.set(sensorReference, sensorData)

            sensorId

        }.addOnSuccessListener { createdSensorId ->
            onSuccess(createdSensorId)
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }

    // --------------------------------------------------
    // LISTEN TO ALL REGISTERED PHYSICAL SENSORS
    // Used by the Setup screen.
    // --------------------------------------------------

    fun listenToAvailableSensors(
        onUpdate: (List<AvailableSensor>) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration {

        return availableSensorsCollection
            .addSnapshotListener { snapshot, error ->

                if (error != null) {
                    onError(error)
                    return@addSnapshotListener
                }

                val sensors = snapshot?.documents
                    ?.mapNotNull { toAvailableSensor(it) }
                    ?: emptyList()

                onUpdate(sensors)
            }
    }

    // --------------------------------------------------
    // LISTEN TO UNASSIGNED SENSORS
    // Used by the Terrarium screen's Add Sensors interface.
    // --------------------------------------------------

    fun listenToUnassignedSensors(
        onUpdate: (List<AvailableSensor>) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration {

        return availableSensorsCollection
            .whereEqualTo("assigned_terrarium_id", "")
            .addSnapshotListener { snapshot, error ->

                if (error != null) {
                    onError(error)
                    return@addSnapshotListener
                }

                val sensors = snapshot?.documents
                    ?.mapNotNull { toAvailableSensor(it) }
                    ?: emptyList()

                onUpdate(sensors)
            }
    }

    // --------------------------------------------------
    // ASSIGN A PHYSICAL SENSOR TO A TERRARIUM
    // Creates a sensor assignment document in the terrarium.
    // --------------------------------------------------

    fun assignSensorToTerrarium(
        terrariumId: String,
        sensorId: String,
        onSuccess: () -> Unit = {},
        onError: (Exception) -> Unit = {}
    ) {
        if (terrariumId.isBlank() || sensorId.isBlank()) {
            onError(
                IllegalArgumentException("Invalid terrarium or sensor ID.")
            )
            return
        }

        val inventoryReference =
            availableSensorsCollection.document(sensorId)

        val terrariumReference =
            terrariumsCollection.document(terrariumId)

        val assignmentReference = terrariumReference
            .collection(SENSORS_COLLECTION)
            .document(sensorId)

        firestore.runTransaction { transaction ->

            // Read all documents before writing.
            val inventory = transaction.get(inventoryReference)
            val terrarium = transaction.get(terrariumReference)
            val existingAssignment = transaction.get(assignmentReference)

            if (!inventory.exists()) {
                throw IllegalStateException(
                    "This physical sensor is not registered."
                )
            }

            if (!terrarium.exists()) {
                throw IllegalStateException(
                    "The selected terrarium does not exist."
                )
            }

            if (existingAssignment.exists()) {
                throw IllegalStateException(
                    "This sensor is already assigned to this terrarium."
                )
            }

            val currentAssignment =
                inventory.getString("assigned_terrarium_id") ?: ""

            if (currentAssignment.isNotBlank()) {
                throw IllegalStateException(
                    "This sensor is already assigned to another terrarium."
                )
            }

            val sensorData = hashMapOf(
                "display_name" to
                        (inventory.getString("display_name") ?: sensorId),

                "model" to
                        (inventory.getString("model") ?: ""),

                "bus_id" to
                        (inventory.getString("bus_id") ?: "0"),

                "i2c_address" to
                        (inventory.getString("i2c_address") ?: "Unknown"),

                "type" to "humidity|temperature",

                "alert_thresholds" to mapOf(
                    "min_temperature" to 0.0,
                    "max_temperature" to 50.0,
                    "min_humidity" to 0.0,
                    "max_humidity" to 100.0
                ),

                "temperature_c" to 0.0,
                "humidity_pct" to 0.0
            )

            transaction.set(assignmentReference, sensorData)

            transaction.update(
                inventoryReference,
                "assigned_terrarium_id",
                terrariumId
            )

            true

        }.addOnSuccessListener {
            onSuccess()
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }

    // --------------------------------------------------
    // REMOVE SENSOR FROM TERRARIUM
    // Keeps the physical sensor in available_sensors.
    // --------------------------------------------------

    fun removeSensorFromTerrarium(
        terrariumId: String,
        sensorId: String,
        onSuccess: () -> Unit = {},
        onError: (Exception) -> Unit = {}
    ) {
        val inventoryReference =
            availableSensorsCollection.document(sensorId)

        val assignmentReference = terrariumsCollection
            .document(terrariumId)
            .collection(SENSORS_COLLECTION)
            .document(sensorId)

        firestore.runTransaction { transaction ->

            val inventory = transaction.get(inventoryReference)
            val assignment = transaction.get(assignmentReference)

            if (assignment.exists()) {
                transaction.delete(assignmentReference)
            }

            if (inventory.exists()) {
                val currentAssignment =
                    inventory.getString("assigned_terrarium_id") ?: ""

                // Only clear the assignment if it belongs to this terrarium.
                if (currentAssignment == terrariumId) {
                    transaction.update(
                        inventoryReference,
                        "assigned_terrarium_id",
                        ""
                    )
                }
            }

            true

        }.addOnSuccessListener {
            onSuccess()
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }


    // --------------------------------------------------
    // DELETE A PHYSICAL SENSOR
    // Removes the sensor from available_sensors and
    // removes its terrarium assignment if one exists.
    // --------------------------------------------------

    fun deletePhysicalSensor(
        sensorId: String,
        onSuccess: () -> Unit = {},
        onError: (Exception) -> Unit = {}
    ) {
        if (sensorId.isBlank()) {
            onError(IllegalArgumentException("Invalid sensor ID."))
            return
        }

        val inventoryReference =
            availableSensorsCollection.document(sensorId)

        firestore.runTransaction { transaction ->

            val inventory = transaction.get(inventoryReference)

            if (!inventory.exists()) {
                throw IllegalStateException(
                    "This physical sensor is not registered."
                )
            }

            val assignedTerrariumId =
                inventory.getString("assigned_terrarium_id") ?: ""

            val assignmentReference =
                if (assignedTerrariumId.isNotBlank()) {
                    terrariumsCollection
                        .document(assignedTerrariumId)
                        .collection(SENSORS_COLLECTION)
                        .document(sensorId)
                } else {
                    null
                }

            // Read the assignment before performing any writes.
            val assignment = assignmentReference?.let {
                transaction.get(it)
            }

            if (assignmentReference != null && assignment?.exists() == true) {
                transaction.delete(assignmentReference)
            }

            transaction.delete(inventoryReference)

            true
        }.addOnSuccessListener {
            onSuccess()
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }


    // --------------------------------------------------
    // LISTEN TO SENSORS ACROSS ALL TERRARIUMS
    // --------------------------------------------------

    fun listenToLatest(
        onUpdate: (List<SensorReading>) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration {

        return firestore.collectionGroup(SENSORS_COLLECTION)
            .addSnapshotListener { snapshot, error ->

                if (error != null) {
                    onError(error)
                    return@addSnapshotListener
                }

                val readings = snapshot?.documents
                    ?.mapNotNull { toSensorReading(it) }
                    ?: emptyList()

                onUpdate(readings)
            }
    }

    // --------------------------------------------------
    // LISTEN TO SENSOR HISTORY
    // --------------------------------------------------

    fun listenToHistory(
        terrariumId: String,
        sensorId: String,
        onUpdate: (List<Measurement>) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration {

        return terrariumsCollection
            .document(terrariumId)
            .collection(SENSORS_COLLECTION)
            .document(sensorId)
            .collection(MEASUREMENTS_SUBCOLLECTION)
            .orderBy("timestamp", Query.Direction.DESCENDING)
            .limit(DEFAULT_HISTORY_LIMIT)
            .addSnapshotListener { snapshot, error ->

                if (error != null) {
                    onError(error)
                    return@addSnapshotListener
                }

                val measurements = snapshot?.documents
                    ?.map { toMeasurement(it) }
                    ?: emptyList()

                onUpdate(measurements)
            }
    }

    // --------------------------------------------------
    // LISTEN TO ALERTS
    // --------------------------------------------------

    fun listenToAlerts(
        onUpdate: (List<SensorAlert>) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration {

        return firestore.collection(ALERTS_COLLECTION)
            .orderBy("timestamp", Query.Direction.DESCENDING)
            .limit(DEFAULT_ALERT_LIMIT)
            .addSnapshotListener { snapshot, error ->

                if (error != null) {
                    onError(error)
                    return@addSnapshotListener
                }

                val alerts = snapshot?.documents
                    ?.mapNotNull { toSensorAlert(it) }
                    ?: emptyList()

                onUpdate(alerts)
            }
    }

    // --------------------------------------------------
    // CONVERT AVAILABLE SENSOR DOCUMENT
    // --------------------------------------------------

    private fun toAvailableSensor(
        document: DocumentSnapshot
    ): AvailableSensor? {

        return AvailableSensor(
            id = document.id,
            model = document.getString("model") ?: "",
            displayName = document.getString("display_name") ?: "",
            busId = document.getString("bus_id") ?: "0",
            i2cAddress = document.getString("i2c_address") ?: "Unknown",
            assignedTerrariumId =
                document.getString("assigned_terrarium_id") ?: ""
        )
    }

    // --------------------------------------------------
    // CONVERT FIRESTORE SENSOR DOCUMENT
    // --------------------------------------------------

    private fun toSensorReading(
        document: DocumentSnapshot
    ): SensorReading? {

        val terrariumId =
            document.reference.parent.parent?.id ?: return null

        return SensorReading(
            id = document.id,
            terrariumId = terrariumId,
            busNum = document.getString("bus_id")?.toIntOrNull()
                ?: (document.get("bus_id") as? Number)?.toInt()
                ?: 0,
            address = document.getString("i2c_address") ?: "Unknown",
            temperatureC = doubleField(document, "temperature_c"),
            humidityPct = doubleField(document, "humidity_pct"),
            recordedAt = document.getTimestamp("timestamp")?.toDate(),
            displayName = document.getString("display_name") ?: ""
        )
    }

    // --------------------------------------------------
    // CONVERT FIRESTORE MEASUREMENT
    // --------------------------------------------------

    private fun toMeasurement(
        document: DocumentSnapshot
    ): Measurement {

        return Measurement(
            id = document.id,
            temperatureC = doubleField(document, "temperature_c"),
            humidityPct = doubleField(document, "humidity_pct"),
            recordedAt = document.getTimestamp("timestamp")?.toDate()
        )
    }

    // --------------------------------------------------
    // CONVERT FIRESTORE ALERT
    // --------------------------------------------------

    private fun toSensorAlert(
        document: DocumentSnapshot
    ): SensorAlert? {

        val type = document.getString("type") ?: return null
        val condition = document.getString("condition") ?: return null

        val value = doubleFieldOrNull(document, "value") ?: return null
        val threshold = doubleFieldOrNull(document, "threshold") ?: return null

        return SensorAlert(
            id = document.id,
            sensorId = document.getString("sensor_id") ?: "unknown",
            type = type,
            condition = condition,
            value = value,
            threshold = threshold,
            unit = document.getString("unit") ?: "",
            message = document.getString("message") ?: "",
            recordedAt = (
                    document.getTimestamp("timestamp")
                        ?: document.getTimestamp("created_at")
                    )?.toDate()
        )
    }

    // --------------------------------------------------
    // RENAME SENSOR
    // --------------------------------------------------

    fun renameSensor(
        terrariumId: String,
        sensorId: String,
        newName: String,
        onSuccess: () -> Unit = {},
        onError: (Exception) -> Unit = {}
    ) {
        val trimmedName = newName.trim()

        if (trimmedName.isBlank()) {
            onError(IllegalArgumentException("Sensor name cannot be empty."))
            return
        }

        val assignmentReference = terrariumsCollection
            .document(terrariumId)
            .collection(SENSORS_COLLECTION)
            .document(sensorId)

        assignmentReference.update("display_name", trimmedName)
            .addOnSuccessListener {
                // Also update the physical sensor's inventory name.
                availableSensorsCollection.document(sensorId)
                    .update("display_name", trimmedName)
                    .addOnSuccessListener {
                        onSuccess()
                    }
                    .addOnFailureListener { exception ->
                        onError(exception)
                    }
            }
            .addOnFailureListener { exception ->
                onError(exception)
            }
    }

    // --------------------------------------------------
    // SAVE SENSOR ALERT THRESHOLDS
    // --------------------------------------------------

    fun saveSensorSettings(
        terrariumId: String,
        sensorId: String,
        settings: SensorThresholds,
        onSuccess: () -> Unit = {},
        onError: (Exception) -> Unit = {}
    ) {
        val updates = mapOf(
            "alert_thresholds.min_temperature" to settings.minTemperature,
            "alert_thresholds.max_temperature" to settings.maxTemperature,
            "alert_thresholds.min_humidity" to settings.minHumidity,
            "alert_thresholds.max_humidity" to settings.maxHumidity
        )

        terrariumsCollection
            .document(terrariumId)
            .collection(SENSORS_COLLECTION)
            .document(sensorId)
            .update(updates)
            .addOnSuccessListener {
                onSuccess()
            }
            .addOnFailureListener { exception ->
                onError(exception)
            }
    }

    // --------------------------------------------------
    // LISTEN TO SENSOR ALERT THRESHOLDS
    // --------------------------------------------------

    fun listenToSensorSettings(
        terrariumId: String,
        sensorId: String,
        onUpdate: (SensorThresholds?) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration {

        return terrariumsCollection
            .document(terrariumId)
            .collection(SENSORS_COLLECTION)
            .document(sensorId)
            .addSnapshotListener { snapshot, error ->

                if (error != null) {
                    onError(error)
                    return@addSnapshotListener
                }

                val thresholds =
                    snapshot?.get("alert_thresholds") as? Map<*, *>

                if (thresholds == null) {
                    onUpdate(null)
                    return@addSnapshotListener
                }

                fun getNumber(key: String): Double? {
                    return (thresholds[key] as? Number)?.toDouble()
                }

                val minTemp = getNumber("min_temperature")
                val maxTemp = getNumber("max_temperature")
                val minHum = getNumber("min_humidity")
                val maxHum = getNumber("max_humidity")

                if (
                    minTemp != null &&
                    maxTemp != null &&
                    minHum != null &&
                    maxHum != null
                ) {
                    onUpdate(
                        SensorThresholds(
                            minTemperature = minTemp,
                            maxTemperature = maxTemp,
                            minHumidity = minHum,
                            maxHumidity = maxHum
                        )
                    )
                } else {
                    onUpdate(null)
                }
            }
    }

    // --------------------------------------------------
    // DELETE / UNASSIGN SENSOR
    // Keeps the physical sensor registered.
    // --------------------------------------------------

    fun deleteSensor(
        terrariumId: String,
        sensorId: String,
        onSuccess: () -> Unit,
        onError: (Exception) -> Unit
    ) {
        removeSensorFromTerrarium(
            terrariumId = terrariumId,
            sensorId = sensorId,
            onSuccess = onSuccess,
            onError = onError
        )
    }

    // --------------------------------------------------
    // HELPER FUNCTIONS
    // --------------------------------------------------

    private fun doubleField(
        document: DocumentSnapshot,
        field: String
    ): Double {
        return doubleFieldOrNull(document, field) ?: 0.0
    }

    private fun doubleFieldOrNull(
        document: DocumentSnapshot,
        field: String
    ): Double? {
        return (document.get(field) as? Number)?.toDouble()
    }

    companion object {

        private const val SENSORS_COLLECTION = "sensors"
        private const val MEASUREMENTS_SUBCOLLECTION = "measurements"
        private const val ALERTS_COLLECTION = "alerts"

        private const val DEFAULT_HISTORY_LIMIT = 20L
        private const val DEFAULT_ALERT_LIMIT = 20L

        fun create(): SensorRepository? {
            return runCatching {
                SensorRepository()
            }.getOrNull()
        }
    }
}
