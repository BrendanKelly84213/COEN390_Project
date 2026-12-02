
package com.example.frontend.data

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.QuerySnapshot
import com.google.android.gms.tasks.Tasks

data class SensorThresholds(
    val minTemperature: Double,
    val maxTemperature: Double,
    val minHumidity: Double,
    val maxHumidity: Double
)

data class AvailableSensor(
    val id: String,
    val model: String,
    val displayName: String,
    val busId: String,
    val i2cAddress: String,
    val assignedTerrariumId: String,
    val function: String = ""
) {
    val functionLabel: String
        get() = function.ifBlank { model.ifBlank { "Sensor" } }
}

data class SupportedSensorModel(
    val id: String,
    val model: String,
    val i2cAddress: String,
    val function: String = "",
    val type: String = "humidity|temperature"
) {
    val functionLabel: String
        get() = function.ifBlank { model }
}

class SensorRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val auth: FirebaseAuth = FirebaseAuth.getInstance()
) {

    private val terrariumsCollection = firestore.collection("terrariums")

    private fun currentUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("You must be signed in to access sensors.")
    }

    private fun availableSensorsCollection() =
        firestore.collection("users")
            .document(currentUserId())
            .collection("available_sensors")

    private fun terrariumSensors(terrariumId: String) =
        terrariumsCollection.document(terrariumId)
            .collection(SENSORS_COLLECTION)

    private fun verifyTerrariumOwner(
        terrarium: DocumentSnapshot,
        uid: String
    ) {
        if (!terrarium.exists()) {
            throw IllegalStateException("The selected terrarium does not exist.")
        }

        if (terrarium.getString("userId") != uid) {
            throw IllegalStateException(
                "You do not have permission to access this terrarium."
            )
        }
    }

    // --------------------------------------------------
    // LISTEN TO SUPPORTED SENSOR MODELS IN FIRESTORE
    // Reads the global `supported_sensors` collection.
    // --------------------------------------------------

    fun listenToSupportedSensors(
        onUpdate: (List<SupportedSensorModel>) -> Unit,
        onError: (Exception) -> Unit = {}
    ): ListenerRegistration {
        return firestore.collection(SUPPORTED_SENSORS_COLLECTION)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    onError(error)
                    return@addSnapshotListener
                }

                val models = snapshot?.documents.orEmpty()
                    .mapNotNull { toSupportedSensorModel(it) }
                    .sortedWith(
                        compareBy<SupportedSensorModel> { it.functionLabel.lowercase() }
                            .thenBy { it.model.lowercase() }
                    )

                onUpdate(models)
            }
    }

    private fun toSupportedSensorModel(
        document: DocumentSnapshot
    ): SupportedSensorModel? {
        val rawModel = document.getString("model")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: document.id.trim().takeIf { it.isNotBlank() }
            ?: return null

        val normalizedModel = rawModel.uppercase()

        val rawAddress = parseI2cAddressField(document, "i2c_address")
            ?: parseI2cAddressField(document, "i2cAddress")
            ?: parseI2cAddressField(document, "address")
            ?: defaultI2cAddressForModel(normalizedModel)

        val sensorFunction = document.getString("function")
            ?.trim()
            .orEmpty()

        val sensorType = document.getString("type")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: "humidity|temperature"

        return SupportedSensorModel(
            id = document.id,
            model = normalizedModel,
            i2cAddress = rawAddress,
            function = sensorFunction,
            type = sensorType
        )
    }

    private fun parseI2cAddressField(
        document: DocumentSnapshot,
        field: String
    ): String? {
        val value = document.get(field) ?: return null
        return when (value) {
            is String -> value.trim().takeIf { it.isNotBlank() }
            is Number -> "0x${value.toInt().toString(16)}"
            else -> null
        }
    }

    // --------------------------------------------------
    // REGISTER A PHYSICAL SENSOR
    // Column = I2C bus; I2C address is determined by the
    // sensor model rather than matrix coordinates.
    // --------------------------------------------------

    fun addSensor(
        model: String,
        displayName: String,
        column: Int,
        row: Int,
        i2cAddress: String = defaultI2cAddressForModel(model),
        sensorType: String = "humidity|temperature",
        sensorFunction: String = "",
        onSuccess: (String) -> Unit,
        onError: (Exception) -> Unit
    ) {
        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return
        }

        if (column !in 0..3 || row !in 0..3) {
            onError(IllegalArgumentException("Invalid sensor location."))
            return
        }

        val trimmedModel = model.trim()
        val trimmedName = displayName.trim()
        if (trimmedModel.isBlank() || trimmedName.isBlank()) {
            onError(
                IllegalArgumentException("Please fill in all sensor information.")
            )
            return
        }

        val sensorId = "sensor_${column}${row}"
        val busId = column.toString()
        val normalizedAddress = i2cAddress.trim()
            .ifBlank { defaultI2cAddressForModel(trimmedModel) }
        val normalizedType = sensorType.trim().ifBlank { "humidity|temperature" }
        val normalizedFunction = sensorFunction.trim()

        val columnReferences = (0..3).map { r ->
            r to availableSensorsCollection().document("sensor_${column}${r}")
        }
        val sensorReference = availableSensorsCollection().document(sensorId)

        val sensorData = hashMapOf(
            "display_name" to trimmedName,
            "model" to trimmedModel,
            "function" to normalizedFunction,
            "bus_id" to busId,
            "i2c_address" to normalizedAddress,
            "type" to normalizedType,
            "column" to column,
            "row" to row,
            "assigned_terrarium_id" to "",
            "userId" to uid,
            "created_at" to FieldValue.serverTimestamp()
        )

        firestore.runTransaction { transaction ->
            val columnSnapshots = columnReferences.map { (r, ref) ->
                r to transaction.get(ref)
            }

            val existingSensor = columnSnapshots.first { it.first == row }.second
            if (existingSensor.exists()) {
                throw IllegalStateException(
                    "A sensor already exists at this matrix location."
                )
            }

            for ((r, snapshot) in columnSnapshots) {
                if (r == row || !snapshot.exists()) continue

                val existingModel = snapshot.getString("model") ?: ""
                val existingAddress = snapshot.getString("i2c_address") ?: ""

                if (existingModel.equals(trimmedModel, ignoreCase = true)) {
                    val label = if (normalizedFunction.isNotBlank()) {
                        "$normalizedFunction ($trimmedModel)"
                    } else {
                        trimmedModel
                    }
                    throw IllegalStateException(
                        "A $label sensor is already registered in column $column."
                    )
                }

                if (existingAddress.equals(normalizedAddress, ignoreCase = true)) {
                    throw IllegalStateException(
                        "Another sensor using the same channel is already registered in column $column. Please choose a different column."
                    )
                }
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
    // REGISTER AND ASSIGN A PHYSICAL SENSOR TO A TERRARIUM
    // Atomically creates both the physical sensor inventory
    // entry and the terrarium sensor document, verifying
    // that no conflicting model or I2C address exists on
    // the same column (I2C bus).
    // --------------------------------------------------

    fun addAndAssignSensor(
        terrariumId: String,
        model: String,
        displayName: String,
        column: Int,
        row: Int,
        i2cAddress: String = defaultI2cAddressForModel(model),
        sensorType: String = "humidity|temperature",
        sensorFunction: String = "",
        onSuccess: (String) -> Unit = {},
        onError: (Exception) -> Unit = {}
    ) {
        if (terrariumId.isBlank()) {
            onError(IllegalArgumentException("Invalid terrarium ID."))
            return
        }

        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return
        }

        if (column !in 0..3 || row !in 0..3) {
            onError(IllegalArgumentException("Invalid sensor location."))
            return
        }

        val trimmedModel = model.trim()
        val trimmedName = displayName.trim()

        if (trimmedModel.isBlank() || trimmedName.isBlank()) {
            onError(
                IllegalArgumentException("Please fill in all sensor information.")
            )
            return
        }

        val sensorId = "sensor_${column}${row}"
        val busId = column.toString()
        val normalizedAddress = i2cAddress.trim()
            .ifBlank { defaultI2cAddressForModel(trimmedModel) }
        val normalizedType = sensorType.trim().ifBlank { "humidity|temperature" }
        val normalizedFunction = sensorFunction.trim()

        val terrariumReference = terrariumsCollection.document(terrariumId)
        val columnReferences = (0..3).map { r ->
            r to availableSensorsCollection().document("sensor_${column}${r}")
        }
        val inventoryReference = availableSensorsCollection().document(sensorId)
        val assignmentReference = terrariumSensors(terrariumId).document(sensorId)

        val inventoryData = hashMapOf(
            "display_name" to trimmedName,
            "model" to trimmedModel,
            "function" to normalizedFunction,
            "bus_id" to busId,
            "i2c_address" to normalizedAddress,
            "type" to normalizedType,
            "column" to column,
            "row" to row,
            "assigned_terrarium_id" to terrariumId,
            "userId" to uid,
            "created_at" to FieldValue.serverTimestamp()
        )

        val assignmentData = hashMapOf(
            "display_name" to trimmedName,
            "model" to trimmedModel,
            "function" to normalizedFunction,
            "bus_id" to busId,
            "i2c_address" to normalizedAddress,
            "type" to normalizedType,
            "userId" to uid,
            "alert_thresholds" to mapOf(
                "min_temperature" to 0.0,
                "max_temperature" to 50.0,
                "min_humidity" to 0.0,
                "max_humidity" to 100.0
            ),
            "temperature_c" to 0.0,
            "humidity_pct" to 0.0
        )

        firestore.runTransaction { transaction ->
            val terrarium = transaction.get(terrariumReference)
            val existingAssignment = transaction.get(assignmentReference)
            val columnSnapshots = columnReferences.map { (r, ref) ->
                r to transaction.get(ref)
            }

            verifyTerrariumOwner(terrarium, uid)

            val existingInventory = columnSnapshots.first { it.first == row }.second
            if (existingInventory.exists()) {
                throw IllegalStateException(
                    "A sensor already exists at this matrix location."
                )
            }

            if (existingAssignment.exists()) {
                throw IllegalStateException(
                    "This sensor is already assigned to this terrarium."
                )
            }

            for ((r, snapshot) in columnSnapshots) {
                if (r == row || !snapshot.exists()) continue

                val existingModel = snapshot.getString("model") ?: ""
                val existingAddress = snapshot.getString("i2c_address") ?: ""

                if (existingModel.equals(trimmedModel, ignoreCase = true)) {
                    val label = if (normalizedFunction.isNotBlank()) {
                        "$normalizedFunction ($trimmedModel)"
                    } else {
                        trimmedModel
                    }
                    throw IllegalStateException(
                        "A $label sensor is already registered in column $column."
                    )
                }

                if (existingAddress.equals(normalizedAddress, ignoreCase = true)) {
                    throw IllegalStateException(
                        "Another sensor using the same channel is already registered in column $column. Please choose a different column."
                    )
                }
            }

            transaction.set(inventoryReference, inventoryData)
            transaction.set(assignmentReference, assignmentData)
            sensorId
        }.addOnSuccessListener { createdSensorId ->
            onSuccess(createdSensorId)
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }

    // --------------------------------------------------
    // LISTEN TO ALL PHYSICAL SENSORS OWNED BY THIS USER
    // --------------------------------------------------

    fun listenToAvailableSensors(
        onUpdate: (List<AvailableSensor>) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration {
        val collection = availableSensorsCollection()

        return collection.addSnapshotListener { snapshot, error ->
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
    // LISTEN TO UNASSIGNED SENSORS OWNED BY THIS USER
    // --------------------------------------------------

    fun listenToUnassignedSensors(
        onUpdate: (List<AvailableSensor>) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration {
        return availableSensorsCollection()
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
    // --------------------------------------------------

    fun assignSensorToTerrarium(
        terrariumId: String,
        sensorId: String,
        onSuccess: () -> Unit = {},
        onError: (Exception) -> Unit = {}
    ) {
        if (terrariumId.isBlank() || sensorId.isBlank()) {
            onError(IllegalArgumentException("Invalid terrarium or sensor ID."))
            return
        }

        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return
        }

        val inventoryReference =
            availableSensorsCollection().document(sensorId)

        val terrariumReference =
            terrariumsCollection.document(terrariumId)

        val assignmentReference =
            terrariumSensors(terrariumId).document(sensorId)

        firestore.runTransaction { transaction ->
            val inventory = transaction.get(inventoryReference)
            val terrarium = transaction.get(terrariumReference)
            val existingAssignment = transaction.get(assignmentReference)

            verifyTerrariumOwner(terrarium, uid)

            if (!inventory.exists()) {
                throw IllegalStateException("This physical sensor is not registered.")
            }

            if (inventory.getString("userId") != uid) {
                throw IllegalStateException(
                    "This sensor does not belong to your account."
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
                "display_name" to (inventory.getString("display_name") ?: sensorId),
                "model" to (inventory.getString("model") ?: ""),
                "function" to (inventory.getString("function") ?: ""),
                "bus_id" to (inventory.getString("bus_id") ?: "0"),
                "i2c_address" to (inventory.getString("i2c_address") ?: "Unknown"),
                "type" to (inventory.getString("type")?.takeIf { it.isNotBlank() }
                    ?: "humidity|temperature"),
                "userId" to uid,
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
    // MOVE OR ASSIGN A PHYSICAL SENSOR TO A TERRARIUM
    // Atomically detaches from any previous terrarium
    // and attaches to targetTerrariumId.
    // --------------------------------------------------

    fun moveSensorToTerrarium(
        sensorId: String,
        targetTerrariumId: String,
        onSuccess: () -> Unit = {},
        onError: (Exception) -> Unit = {}
    ) {
        if (sensorId.isBlank() || targetTerrariumId.isBlank()) {
            onError(IllegalArgumentException("Invalid sensor or terrarium ID."))
            return
        }

        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return
        }

        val inventoryReference = availableSensorsCollection().document(sensorId)
        val targetTerrariumReference = terrariumsCollection.document(targetTerrariumId)
        val targetAssignmentReference = terrariumSensors(targetTerrariumId).document(sensorId)

        firestore.runTransaction { transaction ->
            val inventory = transaction.get(inventoryReference)
            val targetTerrarium = transaction.get(targetTerrariumReference)
            val existingTargetAssignment = transaction.get(targetAssignmentReference)

            verifyTerrariumOwner(targetTerrarium, uid)

            if (!inventory.exists()) {
                throw IllegalStateException("This physical sensor is not registered.")
            }

            if (inventory.getString("userId") != uid) {
                throw IllegalStateException("This sensor does not belong to your account.")
            }

            val sourceTerrariumId = inventory.getString("assigned_terrarium_id") ?: ""
            if (sourceTerrariumId == targetTerrariumId) {
                throw IllegalStateException("This sensor is already assigned to that terrarium.")
            }

            val sourceTerrariumReference =
                if (sourceTerrariumId.isNotBlank()) {
                    terrariumsCollection.document(sourceTerrariumId)
                } else {
                    null
                }
            val sourceAssignmentReference =
                if (sourceTerrariumId.isNotBlank()) {
                    terrariumSensors(sourceTerrariumId).document(sensorId)
                } else {
                    null
                }

            val sourceTerrarium = sourceTerrariumReference?.let { transaction.get(it) }
            val sourceAssignment = sourceAssignmentReference?.let { transaction.get(it) }

            if (sourceTerrarium != null && sourceTerrarium.exists()) {
                verifyTerrariumOwner(sourceTerrarium, uid)
            }

            if (existingTargetAssignment.exists()) {
                throw IllegalStateException("This sensor is already assigned to that terrarium.")
            }

            val preservedThresholds =
                (sourceAssignment?.get("alert_thresholds") as? Map<*, *>)
                    ?.mapNotNull { (k, v) ->
                        val key = k as? String ?: return@mapNotNull null
                        val num = (v as? Number)?.toDouble() ?: return@mapNotNull null
                        key to num
                    }
                    ?.toMap()
                    ?.takeIf { it.isNotEmpty() }
                    ?: mapOf(
                        "min_temperature" to 0.0,
                        "max_temperature" to 50.0,
                        "min_humidity" to 0.0,
                        "max_humidity" to 100.0
                    )

            val sensorData = hashMapOf<String, Any>(
                "display_name" to (inventory.getString("display_name") ?: sensorId),
                "model" to (inventory.getString("model") ?: ""),
                "function" to (inventory.getString("function") ?: ""),
                "bus_id" to (inventory.getString("bus_id") ?: "0"),
                "i2c_address" to (inventory.getString("i2c_address") ?: "Unknown"),
                "type" to (inventory.getString("type")?.takeIf { it.isNotBlank() }
                    ?: "humidity|temperature"),
                "userId" to uid,
                "alert_thresholds" to preservedThresholds,
                "temperature_c" to 0.0,
                "humidity_pct" to 0.0
            )

            if (sourceAssignmentReference != null && sourceAssignment?.exists() == true) {
                transaction.delete(sourceAssignmentReference)
            }

            transaction.set(targetAssignmentReference, sensorData)
            transaction.update(inventoryReference, "assigned_terrarium_id", targetTerrariumId)

            true
        }.addOnSuccessListener {
            onSuccess()
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }

    // --------------------------------------------------
    // REMOVE SENSOR FROM TERRARIUM
    // Keeps the physical sensor registered.
    // --------------------------------------------------

    fun removeSensorFromTerrarium(
        terrariumId: String,
        sensorId: String,
        onSuccess: () -> Unit = {},
        onError: (Exception) -> Unit = {}
    ) {
        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return
        }

        val terrariumReference = terrariumsCollection.document(terrariumId)
        val inventoryReference =
            availableSensorsCollection().document(sensorId)

        val assignmentReference =
            terrariumSensors(terrariumId).document(sensorId)

        firestore.runTransaction { transaction ->
            val terrarium = transaction.get(terrariumReference)
            val inventory = transaction.get(inventoryReference)
            val assignment = transaction.get(assignmentReference)

            verifyTerrariumOwner(terrarium, uid)

            if (inventory.exists() && inventory.getString("userId") != uid) {
                throw IllegalStateException(
                    "This sensor does not belong to your account."
                )
            }

            if (assignment.exists()) {
                if (assignment.getString("userId") != uid) {
                    throw IllegalStateException(
                        "You do not own this sensor assignment."
                    )
                }

                transaction.delete(assignmentReference)
            }

            if (inventory.exists()) {
                val currentAssignment =
                    inventory.getString("assigned_terrarium_id") ?: ""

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

        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return
        }

        val inventoryReference =
            availableSensorsCollection().document(sensorId)

        firestore.runTransaction { transaction ->
            val inventory = transaction.get(inventoryReference)

            if (!inventory.exists()) {
                throw IllegalStateException("This physical sensor is not registered.")
            }

            if (inventory.getString("userId") != uid) {
                throw IllegalStateException(
                    "This sensor does not belong to your account."
                )
            }

            val assignedTerrariumId =
                inventory.getString("assigned_terrarium_id") ?: ""

            val terrariumReference =
                if (assignedTerrariumId.isNotBlank()) {
                    terrariumsCollection.document(assignedTerrariumId)
                } else {
                    null
                }

            val assignmentReference =
                if (assignedTerrariumId.isNotBlank()) {
                    terrariumSensors(assignedTerrariumId).document(sensorId)
                } else {
                    null
                }

            val terrarium = terrariumReference?.let {
                transaction.get(it)
            }

            val assignment = assignmentReference?.let {
                transaction.get(it)
            }

            if (terrarium != null) {
                verifyTerrariumOwner(terrarium, uid)
            }

            if (assignment?.exists() == true && assignmentReference != null) {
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
    // LISTEN TO SENSORS ACROSS THIS USER'S TERRARIUMS
    // --------------------------------------------------

    fun listenToLatest(
        onUpdate: (List<SensorReading>) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration {
        val uid = currentUserId()

        return firestore.collectionGroup(SENSORS_COLLECTION)
            .whereEqualTo("userId", uid)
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
    // LISTEN TO SENSORS FOR A SINGLE TERRARIUM
    // Avoids collectionGroup scans when viewing one terrarium.
    // --------------------------------------------------

    fun listenToTerrariumSensors(
        terrariumId: String,
        onUpdate: (List<SensorReading>) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration {
        if (terrariumId.isBlank()) {
            onUpdate(emptyList())
            return ListenerRegistration {}
        }

        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return ListenerRegistration {}
        }

        return terrariumSensors(terrariumId)
            .whereEqualTo("userId", uid)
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
    // LISTEN TO A SINGLE SENSOR DOCUMENT
    // --------------------------------------------------

    fun listenToSensor(
        terrariumId: String,
        sensorId: String,
        onUpdate: (SensorReading?) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration {
        if (terrariumId.isBlank() || sensorId.isBlank()) {
            onUpdate(null)
            return ListenerRegistration {}
        }

        return terrariumSensors(terrariumId)
            .document(sensorId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    onError(error)
                    return@addSnapshotListener
                }

                val reading = snapshot
                    ?.takeIf { it.exists() }
                    ?.let { toSensorReading(it) }

                onUpdate(reading)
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
    // LISTEN TO THIS USER'S ALERTS
    // Alert documents must include userId.
    // --------------------------------------------------

    fun listenToAlerts(
        onUpdate: (List<SensorAlert>) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration {
        //val uid = currentUserId()

        val uid = currentUserId()

        val lock = Any()

        val childListeners = mutableMapOf<String, ListenerRegistration>()
        val alertsByTerrarium = mutableMapOf<String, List<SensorAlert>>()
        val terrariumNames = mutableMapOf<String, String>()

        fun publishAlerts() {
            val combinedAlerts = synchronized(lock) {
                alertsByTerrarium.values
                    .flatten()
                    .sortedByDescending {
                        it.recordedAt?.time ?: 0L
                    }
                    .take(DEFAULT_ALERT_LIMIT.toInt())
            }

            onUpdate(combinedAlerts)
        }

        val terrariumListener = terrariumsCollection
            .whereEqualTo("userId", uid)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    onError(error)
                    return@addSnapshotListener
                }

                val terrariumDocuments = snapshot?.documents ?: emptyList()

                val activeTerrariumIds =
                    terrariumDocuments.map { it.id }.toSet()

                synchronized(lock) {

                    // Remove listeners for deleted or inaccessible terrariums.
                    val removedIds = childListeners.keys
                        .filter { it !in activeTerrariumIds }

                    removedIds.forEach { terrariumId ->
                        childListeners.remove(terrariumId)?.remove()
                        alertsByTerrarium.remove(terrariumId)
                        terrariumNames.remove(terrariumId)
                    }

                    // Listen to the alerts subcollection of each terrarium.
                    terrariumDocuments.forEach { terrariumDocument ->

                        val terrariumId = terrariumDocument.id

                        val terrariumName =
                            terrariumDocument.getString("name")
                                ?: terrariumId

                        terrariumNames[terrariumId] = terrariumName

                        if (!childListeners.containsKey(terrariumId)) {

                            val listener = terrariumDocument.reference
                                .collection(ALERTS_COLLECTION)
                                .orderBy(
                                    "timestamp",
                                    Query.Direction.DESCENDING
                                )
                                .limit(DEFAULT_ALERT_LIMIT)
                                .addSnapshotListener { alertSnapshot, alertError ->

                                    if (alertError != null) {
                                        onError(alertError)
                                        return@addSnapshotListener
                                    }

                                    val alerts = alertSnapshot?.documents
                                        ?.mapNotNull { document ->
                                            toSensorAlert(
                                                document = document,
                                                terrariumId = terrariumId,
                                                terrariumName = terrariumName
                                            )
                                        }
                                        ?: emptyList()

                                    synchronized(lock) {
                                        alertsByTerrarium[terrariumId] = alerts
                                    }

                                    publishAlerts()
                                }

                            childListeners[terrariumId] = listener
                        }
                    }
                }

                publishAlerts()
            }

        // Removing this registration also removes all child listeners.
        return object : ListenerRegistration {

            override fun remove() {

                terrariumListener.remove()

                synchronized(lock) {
                    childListeners.values.forEach { it.remove() }

                    childListeners.clear()
                    alertsByTerrarium.clear()
                    terrariumNames.clear()
                }
            }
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
                document.getString("assigned_terrarium_id") ?: "",
            function = document.getString("function") ?: ""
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
            displayName = document.getString("display_name") ?: "",
            model = document.getString("model") ?: "",
            function = document.getString("function") ?: ""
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
        document: DocumentSnapshot,
        terrariumId: String,
        terrariumName: String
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
                    )?.toDate(),
            terrariumId = terrariumId,
            terrariumName = terrariumName,
            sensorName = document.getString("sensor_name") ?: "Unknown Sensor"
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

        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return
        }

        val terrariumReference = terrariumsCollection.document(terrariumId)
        val assignmentReference = terrariumSensors(terrariumId).document(sensorId)
        val inventoryReference = availableSensorsCollection().document(sensorId)

        firestore.runTransaction { transaction ->
            val terrarium = transaction.get(terrariumReference)
            val assignment = transaction.get(assignmentReference)
            val inventory = transaction.get(inventoryReference)

            verifyTerrariumOwner(terrarium, uid)

            if (!assignment.exists() || !inventory.exists()) {
                throw IllegalStateException("This sensor is no longer available.")
            }

            if (inventory.getString("userId") != uid) {
                throw IllegalStateException("You do not own this sensor.")
            }

            transaction.update(assignmentReference, "display_name", trimmedName)
            transaction.update(inventoryReference, "display_name", trimmedName)
            true
        }.addOnSuccessListener {
            onSuccess()
        }.addOnFailureListener { exception ->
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
        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return
        }

        val terrariumReference = terrariumsCollection.document(terrariumId)
        val sensorReference = terrariumSensors(terrariumId).document(sensorId)

        firestore.runTransaction { transaction ->
            val terrarium = transaction.get(terrariumReference)
            val sensor = transaction.get(sensorReference)

            verifyTerrariumOwner(terrarium, uid)

            if (!sensor.exists() || sensor.getString("userId") != uid) {
                throw IllegalStateException("This sensor is not assigned to your account.")
            }

            transaction.update(
                sensorReference,
                mapOf(
                    "alert_thresholds.min_temperature" to settings.minTemperature,
                    "alert_thresholds.max_temperature" to settings.maxTemperature,
                    "alert_thresholds.min_humidity" to settings.minHumidity,
                    "alert_thresholds.max_humidity" to settings.maxHumidity
                )
            )
            true
        }.addOnSuccessListener {
            onSuccess()
        }.addOnFailureListener { exception ->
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
        return terrariumSensors(terrariumId)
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

                fun getNumber(key: String): Double? =
                    (thresholds[key] as? Number)?.toDouble()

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
// LISTEN TO THE USER'S ALERT PREFERENCE
// Defaults to enabled for existing users.
// --------------------------------------------------

    fun listenToAlertPreference(
        onUpdate: (Boolean) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration {
        val uid = currentUserId()

        return firestore.collection("users")
            .document(uid)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    onError(error)
                    return@addSnapshotListener
                }

                // If the field has not been saved yet, alerts are enabled.
                val enabled = snapshot?.getBoolean("alertsEnabled") ?: true
                onUpdate(enabled)
            }
    }

// --------------------------------------------------
// ENABLE OR DISABLE ALERTS
// Disabling alerts also deletes all existing alerts.
// --------------------------------------------------

    fun setAlertsEnabled(
        enabled: Boolean,
        onSuccess: () -> Unit = {},
        onError: (Exception) -> Unit = {}
    ) {
        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return
        }

        firestore.collection("users")
            .document(uid)
            .set(
                mapOf("alertsEnabled" to enabled),
                SetOptions.merge()
            )
            .addOnSuccessListener {
                if (enabled) {
                    onSuccess()
                } else {
                    deleteAllUserAlerts(
                        uid = uid,
                        onSuccess = onSuccess,
                        onError = onError
                    )
                }
            }
            .addOnFailureListener { onError(it) }
    }

// --------------------------------------------------
// DELETE ALL ALERTS FROM ALL OWNED TERRARIUMS
// --------------------------------------------------

    private fun deleteAllUserAlerts(
        uid: String,
        onSuccess: () -> Unit,
        onError: (Exception) -> Unit
    ) {
        terrariumsCollection
            .whereEqualTo("userId", uid)
            .get()
            .addOnSuccessListener { terrariums ->

                val alertQueries = terrariums.documents.map { terrarium ->
                    terrarium.reference
                        .collection(ALERTS_COLLECTION)
                        .get()
                }

                Tasks.whenAllSuccess<QuerySnapshot>(alertQueries)
                    .addOnSuccessListener { snapshots ->

                        val alertReferences = snapshots.flatMap { snapshot ->
                            snapshot.documents.map { it.reference }
                        }

                        if (alertReferences.isEmpty()) {
                            onSuccess()
                            return@addOnSuccessListener
                        }

                        // Firestore batches support at most 500 operations.
                        val batches = alertReferences.chunked(450).map { chunk ->
                            firestore.batch().also { batch ->
                                chunk.forEach { reference ->
                                    batch.delete(reference)
                                }
                            }
                        }

                        val commitTasks = batches.map { it.commit() }

                        Tasks.whenAll(commitTasks)
                            .addOnSuccessListener {
                                onSuccess()
                            }
                            .addOnFailureListener { onError(it) }
                    }
                    .addOnFailureListener { onError(it) }
            }
            .addOnFailureListener { onError(it) }
    }

// --------------------------------------------------
// DELETE ONE ALERT
// --------------------------------------------------

    fun deleteAlert(
        terrariumId: String,
        alertId: String,
        onSuccess: () -> Unit = {},
        onError: (Exception) -> Unit = {}
    ) {
        if (terrariumId.isBlank() || alertId.isBlank()) {
            onError(IllegalArgumentException("Invalid alert or terrarium ID."))
            return
        }

        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return
        }

        val terrariumReference = terrariumsCollection.document(terrariumId)
        val alertReference = terrariumReference
            .collection(ALERTS_COLLECTION)
            .document(alertId)

        terrariumReference.get()
            .addOnSuccessListener { terrarium ->
                if (!terrarium.exists() || terrarium.getString("userId") != uid) {
                    onError(IllegalStateException("You do not own this terrarium."))
                    return@addOnSuccessListener
                }

                alertReference.delete()
                    .addOnSuccessListener { onSuccess() }
                    .addOnFailureListener { onError(it) }
            }
            .addOnFailureListener { onError(it) }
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
        private const val SUPPORTED_SENSORS_COLLECTION = "supported_sensors"
        private const val MEASUREMENTS_SUBCOLLECTION = "measurements"
        private const val ALERTS_COLLECTION = "alerts"

        private const val DEFAULT_HISTORY_LIMIT = 20L
        private const val DEFAULT_ALERT_LIMIT = 20L

        fun defaultI2cAddressForModel(model: String): String {
            return when (model.trim().uppercase()) {
                "SHT30", "SHT31", "SHT35", "SHT40", "SHT41", "SHT45" -> "0x44"
                "SHT31_ALT", "SHT35_ALT" -> "0x45"
                "BME280", "BMP280", "BME680" -> "0x76"
                "AHT10", "AHT20", "AM2315" -> "0x38"
                else -> "0x44"
            }
        }

        fun create(): SensorRepository? {
            return runCatching {
                SensorRepository()
            }.getOrNull()
        }
    }
}
