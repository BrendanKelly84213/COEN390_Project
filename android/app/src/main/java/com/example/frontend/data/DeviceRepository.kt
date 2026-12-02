
package com.example.frontend.data

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration

// ---------------------------------------------------------
// PHYSICAL OUTLET INVENTORY
// ---------------------------------------------------------

data class AvailableOutlet(
    val id: String = "",
    val name: String = "",
    val type: String = "",
    val switchable: Boolean = true,
    val physicalColumn: Int = 0,
    val physicalRow: Int = 0,
    val assignedTerrariumId: String = "",
    val actualState: Boolean = false,
    val desiredState: Boolean = false,
    val gpio: Int = 0,
    val powerSource: String = "WALL"
)

// ---------------------------------------------------------
// OUTLET CONFIGURATION FOR A TERRARIUM
// ---------------------------------------------------------

enum class OutletControlMode {
    OFF,
    ON,
    AUTO
}

data class TerrariumDevice(
    val id: String = "",
    val name: String = "",
    val terrariumId: String = "",
    val type: String = "",
    val gpio: Int = -1,
    val controlModeAuto: Boolean = false,
    val sensorId: String = "",
    val sensorThresholdLow: Double = 0.0,
    val sensorThresholdHigh: Double = 0.0,
    val desiredState: Boolean = false,
    val actualState: Boolean = false,
    val powerOnTime: Int = 800,
    val powerOffTime: Int = 2000
)

class DeviceRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val auth: FirebaseAuth = FirebaseAuth.getInstance()
) {

    private val terrariumsCollection =
        firestore.collection("terrariums")

    private fun currentUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("You must be signed in to access devices.")
    }

    private fun availableOutletsCollection() =
        firestore.collection("users")
            .document(currentUserId())
            .collection("available_outlets")

    private fun terrariumOutlets(terrariumId: String) =
        terrariumsCollection
            .document(terrariumId)
            .collection("outlets")

    // GPIO pins are fixed by the physical outlet position.
    private fun gpioForOutlet(
        column: Int,
        row: Int,
        powerSource: String
    ): Int {
        return when (powerSource) {
            "WALL" -> {
                when (column to row) {
                    1 to 0 -> 18
                    1 to 1 -> 25
                    2 to 0 -> 26
                    2 to 1 -> 16
                    else -> throw IllegalArgumentException("Invalid wall outlet position.")
                }
            }

            "LOW_POWER" -> {
                when (column to row) {
                    1 to 0 -> 24
                    2 to 0 -> 19
                    3 to 0 -> 17
                    4 to 0 -> 27
                    else -> throw IllegalArgumentException("Invalid low-power outlet position.")
                }
            }

            else -> throw IllegalArgumentException("Invalid power source.")
        }
    }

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

    // ---------------------------------------------------------
    // REGISTER A PHYSICAL DEVICE
    // Column 0 = always-on / not selectable
    // Columns 1 and 2 = four switchable outlets
    // ---------------------------------------------------------

    fun addPhysicalOutlet(
        name: String,
        type: String,
        column: Int,
        row: Int,
        powerSource: String = "WALL",
        onSuccess: () -> Unit,
        onError: (Exception) -> Unit
    ) {
        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return
        }

        if (name.isBlank()) {
            onError(IllegalArgumentException("Enter a device name."))
            return
        }

        if (type !in listOf("Heat", "Light", "Humidity")) {
            onError(IllegalArgumentException("Select a valid device type."))
            return
        }

        val validPosition = when (powerSource) {
            "WALL" -> column in 1..2 && row in 0..1
            "LOW_POWER" -> column in 1..4 && row == 0
            else -> false
        }

        if (!validPosition) {
            onError(
                IllegalArgumentException("Invalid physical outlet position.")
            )
            return
        }

        val outletId = try {
            outletIdForPosition(column, row, powerSource)
        } catch (e: Exception) {
            onError(e)
            return
        }
        val legacyOutletId = "outlet_${column}_${row}"
        val gpio = try {
            gpioForOutlet(column, row, powerSource)
        } catch (e: Exception) {
            onError(e)
            return
        }

        val outletReference =
            availableOutletsCollection().document(outletId)
        val legacyOutletReference =
            if (legacyOutletId != outletId) {
                availableOutletsCollection().document(legacyOutletId)
            } else {
                null
            }

        val outletData = hashMapOf(
            "outlet_id" to outletId,
            "name" to name.trim(),
            "type" to type,
            "switchable" to true,
            "physical_column" to column,
            "physical_row" to row,
            "gpio" to gpio,
            "powerSource" to powerSource,
            "assigned_terrarium_id" to "",
            "actualState" to false,
            "desiredState" to false,
            "userId" to uid,
            "created_at" to FieldValue.serverTimestamp()
        )

        firestore.runTransaction { transaction ->
            val existingOutlet = transaction.get(outletReference)
            val legacyOutlet = legacyOutletReference?.let { transaction.get(it) }

            if (existingOutlet.exists() ||
                (legacyOutlet?.exists() == true &&
                    (legacyOutlet?.getString("powerSource") ?: "WALL") == powerSource)
            ) {
                throw IllegalStateException(
                    "This physical outlet position is already registered."
                )
            }

            transaction.set(outletReference, outletData)
            outletId
        }.addOnSuccessListener {
            onSuccess()
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }

    // ---------------------------------------------------------
    // REGISTER AND ASSIGN A PHYSICAL DEVICE TO A TERRARIUM
    // Atomically creates both the physical outlet inventory
    // entry and the terrarium outlet configuration.
    // ---------------------------------------------------------

    fun addAndAssignOutlet(
        terrariumId: String,
        name: String,
        type: String,
        column: Int,
        row: Int,
        powerSource: String = "WALL",
        onSuccess: () -> Unit = {},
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

        val trimmedName = name.trim()
        if (trimmedName.isBlank()) {
            onError(IllegalArgumentException("Enter a device name."))
            return
        }

        if (type !in listOf("Heat", "Light", "Humidity")) {
            onError(IllegalArgumentException("Select a valid device type."))
            return
        }

        val validPosition = when (powerSource) {
            "WALL" -> column in 1..2 && row in 0..1
            "LOW_POWER" -> column in 1..4 && row == 0
            else -> false
        }

        if (!validPosition) {
            onError(IllegalArgumentException("Invalid physical outlet position."))
            return
        }

        val outletId = try {
            outletIdForPosition(column, row, powerSource)
        } catch (e: Exception) {
            onError(e)
            return
        }
        val legacyOutletId = "outlet_${column}_${row}"
        val gpio = try {
            gpioForOutlet(column, row, powerSource)
        } catch (e: Exception) {
            onError(e)
            return
        }

        val terrariumReference = terrariumsCollection.document(terrariumId)
        val inventoryReference = availableOutletsCollection().document(outletId)
        val legacyInventoryReference =
            if (legacyOutletId != outletId) {
                availableOutletsCollection().document(legacyOutletId)
            } else {
                null
            }
        val deviceReference = terrariumOutlets(terrariumId).document(outletId)

        val inventoryData = hashMapOf(
            "outlet_id" to outletId,
            "name" to trimmedName,
            "type" to type,
            "switchable" to true,
            "physical_column" to column,
            "physical_row" to row,
            "gpio" to gpio,
            "powerSource" to powerSource,
            "assigned_terrarium_id" to terrariumId,
            "actualState" to false,
            "desiredState" to false,
            "userId" to uid,
            "created_at" to FieldValue.serverTimestamp(),
            "updated_at" to FieldValue.serverTimestamp()
        )

        val deviceData = mutableMapOf<String, Any>(
            "outlet_id" to outletId,
            "name" to trimmedName,
            "terrariumId" to terrariumId,
            "type" to type,
            "gpio" to gpio,
            "switchable" to true,
            "controlModeAuto" to false,
            "sensorId" to "",
            "desiredState" to false,
            "actualState" to false,
            "userId" to uid,
            "updated_at" to FieldValue.serverTimestamp()
        )

        if (type.equals("Light", ignoreCase = true)) {
            deviceData["powerOnTime"] = 800
            deviceData["powerOffTime"] = 2000
        } else {
            deviceData["sensorThresholdLow"] = 0.0
            deviceData["sensorThresholdHigh"] = 0.0
        }

        firestore.runTransaction { transaction ->
            val terrarium = transaction.get(terrariumReference)
            val existingInventory = transaction.get(inventoryReference)
            val legacyInventory = legacyInventoryReference?.let { transaction.get(it) }
            val existingDevice = transaction.get(deviceReference)

            verifyTerrariumOwner(terrarium, uid)

            if (existingInventory.exists() ||
                (legacyInventory?.exists() == true &&
                    (legacyInventory?.getString("powerSource") ?: "WALL") == powerSource)
            ) {
                throw IllegalStateException(
                    "This physical outlet position is already registered."
                )
            }

            if (existingDevice.exists()) {
                throw IllegalStateException(
                    "This device is already configured for this terrarium."
                )
            }

            transaction.set(inventoryReference, inventoryData)
            transaction.set(deviceReference, deviceData)
            outletId
        }.addOnSuccessListener {
            onSuccess()
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }

    // ---------------------------------------------------------
    // LISTEN TO THIS USER'S PHYSICAL OUTLET INVENTORY
    // ---------------------------------------------------------

    fun listenToAvailableOutlets(
        onUpdate: (List<AvailableOutlet>) -> Unit,
        onError: (Exception) -> Unit = {}
    ): ListenerRegistration {
        return availableOutletsCollection()
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    onError(error)
                    return@addSnapshotListener
                }

                val outlets = snapshot?.documents
                    ?.map { document ->
                        AvailableOutlet(
                            id = document.id,
                            name = document.getString("name") ?: "",
                            type = document.getString("type") ?: "",
                            switchable = document.getBoolean("switchable") ?: true,
                            powerSource = document.getString("powerSource") ?: "WALL",
                            physicalColumn =
                                (document.get("physical_column") as? Number)?.toInt()
                                    ?: -1,
                            physicalRow =
                                (document.get("physical_row") as? Number)?.toInt()
                                    ?: -1,
                            gpio =
                                (document.get("gpio") as? Number)?.toInt() ?: -1,
                            assignedTerrariumId =
                                document.getString("assigned_terrarium_id") ?: "",
                            actualState =
                                document.getBoolean("actualState") ?: false,
                            desiredState =
                                document.getBoolean("desiredState") ?: false
                        )
                    }
                    ?: emptyList()

                onUpdate(
                    outlets.sortedWith(
                        compareBy<AvailableOutlet> { it.physicalRow }
                            .thenBy { it.physicalColumn }
                    )
                )
            }
    }

    // ---------------------------------------------------------
    // LISTEN TO DEVICES CONFIGURED FOR A TERRARIUM
    // ---------------------------------------------------------

    fun listenToDevices(
        terrariumId: String,
        onUpdate: (List<TerrariumDevice>) -> Unit,
        onError: (Exception) -> Unit = {}
    ): ListenerRegistration {
        return terrariumOutlets(terrariumId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    onError(error)
                    return@addSnapshotListener
                }

                val devices = snapshot?.documents
                    ?.map { document ->
                        toTerrariumDevice(document, terrariumId)
                    }
                    ?: emptyList()

                onUpdate(devices.sortedBy { it.id })
            }
    }

    // ---------------------------------------------------------
    // ASSIGN A REGISTERED PHYSICAL OUTLET TO A TERRARIUM
    // ---------------------------------------------------------


    fun assignOutlet(
        outletId: String,
        name: String,
        terrariumId: String,
        type: String = "",
        controlModeAuto: Boolean = false,
        onSuccess: () -> Unit = {},
        onError: (Exception) -> Unit = {}
    ) {
        if (outletId.isBlank() || terrariumId.isBlank()) {
            onError(IllegalArgumentException("Invalid device information."))
            return
        }

        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return
        }

        val inventoryReference =
            availableOutletsCollection().document(outletId)

        val terrariumReference =
            terrariumsCollection.document(terrariumId)

        val deviceReference =
            terrariumOutlets(terrariumId).document(outletId)

        firestore.runTransaction { transaction ->
            val inventory = transaction.get(inventoryReference)
            val terrarium = transaction.get(terrariumReference)
            val existingDevice = transaction.get(deviceReference)

            verifyTerrariumOwner(terrarium, uid)

            if (!inventory.exists()) {
                throw IllegalStateException(
                    "The selected physical outlet does not exist."
                )
            }

            if (inventory.getString("userId") != uid) {
                throw IllegalStateException(
                    "This physical outlet does not belong to your account."
                )
            }

            if (inventory.getBoolean("switchable") != true) {
                throw IllegalStateException("This outlet cannot be controlled.")
            }

            val currentAssignment =
                inventory.getString("assigned_terrarium_id") ?: ""

            if (currentAssignment.isNotBlank()) {
                throw IllegalStateException(
                    "This outlet is already assigned to a terrarium."
                )
            }

            if (existingDevice.exists()) {
                throw IllegalStateException(
                    "This device is already configured for this terrarium."
                )
            }

            val registeredName = inventory.getString("name") ?: name
            val registeredType = inventory.getString("type") ?: type

            if (registeredName.isBlank() || registeredType.isBlank()) {
                throw IllegalStateException(
                    "The registered device is missing its name or type."
                )
            }

            val physicalColumn =
                (inventory.get("physical_column") as? Number)?.toInt() ?: -1

            val physicalRow =
                (inventory.get("physical_row") as? Number)?.toInt() ?: -1

            val powerSource =
                inventory.getString("powerSource") ?: "WALL"

            val gpio = gpioForOutlet(
                physicalColumn,
                physicalRow,
                powerSource
            )

            val deviceData = mutableMapOf<String, Any>(
                "outlet_id" to outletId,
                "name" to registeredName,
                "terrariumId" to terrariumId,
                "type" to registeredType,
                "gpio" to gpio,
                "switchable" to true,
                "controlModeAuto" to controlModeAuto,
                "sensorId" to "",
                "desiredState" to false,
                "actualState" to false,
                "userId" to uid,
                "updated_at" to FieldValue.serverTimestamp()
            )

            if (registeredType.equals("Light", ignoreCase = true)) {
                deviceData["powerOnTime"] = 800
                deviceData["powerOffTime"] = 2000
            } else if (
                registeredType.equals("Heat", ignoreCase = true) ||
                registeredType.equals("Humidity", ignoreCase = true)
            ) {
                deviceData["sensorThresholdLow"] = 0.0
                deviceData["sensorThresholdHigh"] = 0.0
            } else {
                throw IllegalStateException("This device type is not supported.")
            }

            transaction.set(deviceReference, deviceData)

            transaction.update(
                inventoryReference,
                mapOf(
                    "assigned_terrarium_id" to terrariumId,
                    "desiredState" to false,
                    "updated_at" to FieldValue.serverTimestamp()
                )
            )

            true
        }.addOnSuccessListener {
            onSuccess()
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }


    // ---------------------------------------------------------
    // UPDATE DEVICE CONFIGURATION
    // Used by Heat and Humidity devices.
    // ---------------------------------------------------------

    fun saveDeviceConfiguration(
        terrariumId: String,
        outletId: String,
        type: String,
        controlModeAuto: Boolean,
        sensorId: String,
        thresholdLow: Double,
        thresholdHigh: Double,
        onError: (Exception) -> Unit = {}
    ) {
        if (terrariumId.isBlank() || outletId.isBlank()) {
            onError(IllegalArgumentException("Invalid device information."))
            return
        }

        if (type.equals("Light", ignoreCase = true)) {
            onError(
                IllegalArgumentException(
                    "Lighting devices use a daily schedule and cannot be assigned a sensor."
                )
            )
            return
        }

        if (
            !type.equals("Heat", ignoreCase = true) &&
            !type.equals("Humidity", ignoreCase = true)
        ) {
            onError(
                IllegalArgumentException(
                    "This device type does not support sensor control."
                )
            )
            return
        }

        if (!thresholdLow.isFinite() || !thresholdHigh.isFinite()) {
            onError(
                IllegalArgumentException("Operating range values must be valid numbers.")
            )
            return
        }

        if (thresholdLow > thresholdHigh) {
            onError(
                IllegalArgumentException(
                    "The minimum operating value cannot exceed the maximum."
                )
            )
            return
        }

        if (controlModeAuto && sensorId.isBlank()) {
            onError(
                IllegalArgumentException(
                    "Assign a sensor before enabling automatic control."
                )
            )
            return
        }

        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return
        }

        val terrariumReference = terrariumsCollection.document(terrariumId)
        val deviceReference = terrariumOutlets(terrariumId).document(outletId)

        firestore.runTransaction { transaction ->
            val terrarium = transaction.get(terrariumReference)
            val device = transaction.get(deviceReference)

            verifyTerrariumOwner(terrarium, uid)

            if (!device.exists() || device.getString("userId") != uid) {
                throw IllegalStateException("This device is not assigned to your account.")
            }

            transaction.update(
                deviceReference,
                mapOf(
                    "type" to type,
                    "controlModeAuto" to controlModeAuto,
                    "sensorId" to sensorId,
                    "sensorThresholdLow" to thresholdLow,
                    "sensorThresholdHigh" to thresholdHigh
                )
            )
            true
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }

    // ---------------------------------------------------------
    // SAVE DAILY LIGHTING SCHEDULE
    // controlModeAuto is the schedule-enabled flag for Light.
    // Times use HHMM: 800 = 08:00, 2000 = 20:00.
    // ---------------------------------------------------------

    fun saveLightingSchedule(
        terrariumId: String,
        outletId: String,
        controlModeAuto: Boolean,
        powerOnTime: Int,
        powerOffTime: Int,
        onError: (Exception) -> Unit = {}
    ) {
        if (terrariumId.isBlank() || outletId.isBlank()) {
            onError(IllegalArgumentException("Invalid device information."))
            return
        }

        fun isValidTime(value: Int): Boolean {
            val hours = value / 100
            val minutes = value % 100

            return value in 0..2359 &&
                    hours in 0..23 &&
                    minutes in 0..59
        }

        if (!isValidTime(powerOnTime) || !isValidTime(powerOffTime)) {
            onError(
                IllegalArgumentException(
                    "Enter valid 24-hour times. For example, 800 for 08:00 or 2000 for 20:00."
                )
            )
            return
        }

        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return
        }

        val terrariumReference = terrariumsCollection.document(terrariumId)
        val deviceReference = terrariumOutlets(terrariumId).document(outletId)

        firestore.runTransaction { transaction ->
            val terrarium = transaction.get(terrariumReference)
            val device = transaction.get(deviceReference)

            verifyTerrariumOwner(terrarium, uid)

            if (!device.exists() || device.getString("userId") != uid) {
                throw IllegalStateException(
                    "This device is no longer assigned to the terrarium."
                )
            }

            val type = device.getString("type") ?: ""

            if (!type.equals("Light", ignoreCase = true)) {
                throw IllegalStateException(
                    "Daily schedules can only be used with lighting devices."
                )
            }

            transaction.update(
                deviceReference,
                mapOf(
                    "controlModeAuto" to controlModeAuto,
                    "powerOnTime" to powerOnTime,
                    "powerOffTime" to powerOffTime,
                    "sensorId" to "",
                    "updated_at" to FieldValue.serverTimestamp()
                )
            )
            true
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }

    // ---------------------------------------------------------
    // SET 3-POSITION OUTLET CONTROL MODE (OFF / ON / AUTO)
    // Atomically updates controlModeAuto and desiredState across
    // both the terrarium outlet and physical outlet documents.
    // ---------------------------------------------------------

    fun setOutletControlMode(
        terrariumId: String,
        outletId: String,
        mode: OutletControlMode,
        onError: (Exception) -> Unit = {}
    ) {
        if (terrariumId.isBlank() || outletId.isBlank()) {
            onError(IllegalArgumentException("Invalid device information."))
            return
        }

        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return
        }

        val inventoryReference =
            availableOutletsCollection().document(outletId)

        val terrariumReference = terrariumsCollection.document(terrariumId)
        val deviceReference = terrariumOutlets(terrariumId).document(outletId)

        firestore.runTransaction { transaction ->
            val inventory = transaction.get(inventoryReference)
            val terrarium = transaction.get(terrariumReference)
            val device = transaction.get(deviceReference)

            verifyTerrariumOwner(terrarium, uid)

            if (!inventory.exists() || !device.exists()) {
                throw IllegalStateException(
                    "This device is no longer assigned to the terrarium."
                )
            }

            if (inventory.getString("userId") != uid ||
                device.getString("userId") != uid
            ) {
                throw IllegalStateException(
                    "This device does not belong to your account."
                )
            }

            val assignedTerrariumId =
                inventory.getString("assigned_terrarium_id") ?: ""

            if (assignedTerrariumId != terrariumId) {
                throw IllegalStateException(
                    "This physical outlet is not assigned to this terrarium."
                )
            }

            if (inventory.getBoolean("switchable") != true) {
                throw IllegalStateException("This outlet cannot be controlled.")
            }

            when (mode) {
                OutletControlMode.AUTO -> {
                    val type = device.getString("type") ?: ""
                    val sensorId = device.getString("sensorId") ?: ""
                    val isLight = type.equals("Light", ignoreCase = true)
                    val supportsSensorRange =
                        type.equals("Heat", ignoreCase = true) ||
                            type.equals("Humidity", ignoreCase = true)

                    if (!isLight && !supportsSensorRange) {
                        throw IllegalStateException(
                            "Automatic mode is not supported for this device type."
                        )
                    }

                    if (supportsSensorRange && sensorId.isBlank()) {
                        throw IllegalStateException(
                            "Assign a sensor before enabling automatic control."
                        )
                    }

                    transaction.update(
                        deviceReference,
                        mapOf(
                            "controlModeAuto" to true,
                            "updated_at" to FieldValue.serverTimestamp()
                        )
                    )
                }

                OutletControlMode.OFF, OutletControlMode.ON -> {
                    val desiredState = mode == OutletControlMode.ON
                    transaction.update(
                        inventoryReference,
                        mapOf(
                            "desiredState" to desiredState,
                            "updated_at" to FieldValue.serverTimestamp()
                        )
                    )
                    transaction.update(
                        deviceReference,
                        mapOf(
                            "controlModeAuto" to false,
                            "desiredState" to desiredState,
                            "updated_at" to FieldValue.serverTimestamp()
                        )
                    )
                }
            }

            true
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }

    // ---------------------------------------------------------
    // UPDATE DESIRED STATE
    // Android uses this for manual control.
    // ---------------------------------------------------------

    fun setDesiredState(
        terrariumId: String,
        outletId: String,
        enabled: Boolean,
        onError: (Exception) -> Unit = {}
    ) {
        if (terrariumId.isBlank() || outletId.isBlank()) {
            onError(IllegalArgumentException("Invalid device information."))
            return
        }

        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return
        }

        val inventoryReference =
            availableOutletsCollection().document(outletId)

        val terrariumReference = terrariumsCollection.document(terrariumId)
        val deviceReference = terrariumOutlets(terrariumId).document(outletId)

        firestore.runTransaction { transaction ->
            val inventory = transaction.get(inventoryReference)
            val terrarium = transaction.get(terrariumReference)
            val device = transaction.get(deviceReference)

            verifyTerrariumOwner(terrarium, uid)

            if (!inventory.exists() || !device.exists()) {
                throw IllegalStateException(
                    "This device is no longer assigned to the terrarium."
                )
            }

            if (inventory.getString("userId") != uid ||
                device.getString("userId") != uid
            ) {
                throw IllegalStateException(
                    "This device does not belong to your account."
                )
            }

            val assignedTerrariumId =
                inventory.getString("assigned_terrarium_id") ?: ""

            if (assignedTerrariumId != terrariumId) {
                throw IllegalStateException(
                    "This physical outlet is not assigned to this terrarium."
                )
            }

            if (inventory.getBoolean("switchable") != true) {
                throw IllegalStateException("This outlet cannot be controlled.")
            }

            if (device.getBoolean("controlModeAuto") == true) {
                throw IllegalStateException(
                    "Manual commands are disabled while automatic control is active."
                )
            }

            transaction.update(
                inventoryReference,
                mapOf(
                    "desiredState" to enabled,
                    "updated_at" to FieldValue.serverTimestamp()
                )
            )

            transaction.update(
                deviceReference,
                mapOf(
                    "desiredState" to enabled,
                    "updated_at" to FieldValue.serverTimestamp()
                )
            )

            true
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }

    // ---------------------------------------------------------
    // UPDATE ACTUAL STATE
    // Raspberry Pi calls this after changing a relay.
    // ---------------------------------------------------------

    fun updateActualState(
        terrariumId: String,
        outletId: String,
        enabled: Boolean,
        onError: (Exception) -> Unit = {}
    ) {
        if (terrariumId.isBlank() || outletId.isBlank()) {
            onError(IllegalArgumentException("Invalid device information."))
            return
        }

        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return
        }

        val inventoryReference =
            availableOutletsCollection().document(outletId)

        val terrariumReference =
            terrariumsCollection.document(terrariumId)

        val deviceReference =
            terrariumOutlets(terrariumId).document(outletId)

        firestore.runTransaction { transaction ->
            val inventory = transaction.get(inventoryReference)
            val terrarium = transaction.get(terrariumReference)
            val device = transaction.get(deviceReference)

            verifyTerrariumOwner(terrarium, uid)

            if (!inventory.exists() || !device.exists()) {
                throw IllegalStateException(
                    "This device is no longer assigned to the terrarium."
                )
            }

            if (inventory.getString("userId") != uid ||
                device.getString("userId") != uid
            ) {
                throw IllegalStateException(
                    "This device does not belong to your account."
                )
            }

            transaction.update(
                inventoryReference,
                mapOf(
                    "actualState" to enabled,
                    "updated_at" to FieldValue.serverTimestamp()
                )
            )

            transaction.update(
                deviceReference,
                mapOf(
                    "actualState" to enabled,
                    "updated_at" to FieldValue.serverTimestamp()
                )
            )

            true
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }

    // ---------------------------------------------------------
    // UNASSIGN DEVICE FROM TERRARIUM
    // Keeps the physical outlet registered.
    // ---------------------------------------------------------

    fun unassignOutlet(
        terrariumId: String,
        outletId: String,
        onSuccess: () -> Unit = {},
        onError: (Exception) -> Unit = {}
    ) {
        if (terrariumId.isBlank() || outletId.isBlank()) {
            onError(IllegalArgumentException("Invalid device information."))
            return
        }

        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return
        }

        val inventoryReference =
            availableOutletsCollection().document(outletId)

        val terrariumReference = terrariumsCollection.document(terrariumId)
        val deviceReference = terrariumOutlets(terrariumId).document(outletId)

        firestore.runTransaction { transaction ->
            val inventory = transaction.get(inventoryReference)
            val terrarium = transaction.get(terrariumReference)
            val device = transaction.get(deviceReference)

            verifyTerrariumOwner(terrarium, uid)

            if (!device.exists() || device.getString("userId") != uid) {
                throw IllegalStateException(
                    "This device is no longer assigned to this terrarium."
                )
            }

            if (inventory.exists() &&
                inventory.getString("userId") != uid
            ) {
                throw IllegalStateException(
                    "This physical outlet does not belong to your account."
                )
            }

            val currentAssignment =
                if (inventory.exists()) {
                    inventory.getString("assigned_terrarium_id") ?: ""
                } else {
                    ""
                }

            if (currentAssignment.isNotBlank() &&
                currentAssignment != terrariumId
            ) {
                throw IllegalStateException(
                    "This outlet is assigned to a different terrarium."
                )
            }

            transaction.delete(deviceReference)

            if (inventory.exists() && currentAssignment == terrariumId) {
                transaction.update(
                    inventoryReference,
                    mapOf(
                        "assigned_terrarium_id" to "",
                        "desiredState" to false,
                        "updated_at" to FieldValue.serverTimestamp()
                    )
                )
            }

            true
        }.addOnSuccessListener {
            onSuccess()
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }

    // ---------------------------------------------------------
    // MOVE OR ASSIGN A REGISTERED PHYSICAL OUTLET TO A TERRARIUM
    // Atomically detaches from any previous terrarium and
    // attaches to targetTerrariumId (resetting sensor link &
    // auto mode for safety).
    // ---------------------------------------------------------

    fun moveOutletToTerrarium(
        outletId: String,
        targetTerrariumId: String,
        onSuccess: () -> Unit = {},
        onError: (Exception) -> Unit = {}
    ) {
        if (outletId.isBlank() || targetTerrariumId.isBlank()) {
            onError(IllegalArgumentException("Invalid device or terrarium ID."))
            return
        }

        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return
        }

        val inventoryReference = availableOutletsCollection().document(outletId)
        val targetTerrariumReference = terrariumsCollection.document(targetTerrariumId)
        val targetDeviceReference = terrariumOutlets(targetTerrariumId).document(outletId)

        firestore.runTransaction { transaction ->
            val inventory = transaction.get(inventoryReference)
            val targetTerrarium = transaction.get(targetTerrariumReference)
            val existingTargetDevice = transaction.get(targetDeviceReference)

            verifyTerrariumOwner(targetTerrarium, uid)

            if (!inventory.exists()) {
                throw IllegalStateException("The selected physical device does not exist.")
            }

            if (inventory.getString("userId") != uid) {
                throw IllegalStateException("This physical device does not belong to your account.")
            }

            if (inventory.getBoolean("switchable") != true) {
                throw IllegalStateException("This outlet cannot be controlled.")
            }

            val sourceTerrariumId = inventory.getString("assigned_terrarium_id") ?: ""
            if (sourceTerrariumId == targetTerrariumId) {
                throw IllegalStateException("This device is already assigned to that terrarium.")
            }

            val sourceTerrariumReference =
                if (sourceTerrariumId.isNotBlank()) {
                    terrariumsCollection.document(sourceTerrariumId)
                } else {
                    null
                }
            val sourceDeviceReference =
                if (sourceTerrariumId.isNotBlank()) {
                    terrariumOutlets(sourceTerrariumId).document(outletId)
                } else {
                    null
                }

            val sourceTerrarium = sourceTerrariumReference?.let { transaction.get(it) }
            val sourceDevice = sourceDeviceReference?.let { transaction.get(it) }

            if (sourceTerrarium != null && sourceTerrarium.exists()) {
                verifyTerrariumOwner(sourceTerrarium, uid)
            }

            if (existingTargetDevice.exists()) {
                throw IllegalStateException("This device is already configured for that terrarium.")
            }

            val registeredName = inventory.getString("name") ?: outletId
            val registeredType = inventory.getString("type") ?: ""
            if (registeredType.isBlank()) {
                throw IllegalStateException("The registered device is missing its type.")
            }

            val physicalColumn = (inventory.get("physical_column") as? Number)?.toInt() ?: -1
            val physicalRow = (inventory.get("physical_row") as? Number)?.toInt() ?: -1
            val powerSource = inventory.getString("powerSource") ?: "WALL"
            val gpio = gpioForOutlet(physicalColumn, physicalRow, powerSource)

            val deviceData = mutableMapOf<String, Any>(
                "outlet_id" to outletId,
                "name" to registeredName,
                "terrariumId" to targetTerrariumId,
                "type" to registeredType,
                "gpio" to gpio,
                "switchable" to true,
                "controlModeAuto" to false,
                "sensorId" to "",
                "desiredState" to false,
                "actualState" to false,
                "userId" to uid,
                "updated_at" to FieldValue.serverTimestamp()
            )

            if (registeredType.equals("Light", ignoreCase = true)) {
                val prevOn = (sourceDevice?.get("powerOnTime") as? Number)?.toInt() ?: 800
                val prevOff = (sourceDevice?.get("powerOffTime") as? Number)?.toInt() ?: 2000
                deviceData["powerOnTime"] = prevOn
                deviceData["powerOffTime"] = prevOff
            } else if (
                registeredType.equals("Heat", ignoreCase = true) ||
                registeredType.equals("Humidity", ignoreCase = true)
            ) {
                deviceData["sensorThresholdLow"] = 0.0
                deviceData["sensorThresholdHigh"] = 0.0
            } else {
                throw IllegalStateException("This device type is not supported.")
            }

            if (sourceDeviceReference != null && sourceDevice?.exists() == true) {
                transaction.delete(sourceDeviceReference)
            }

            transaction.set(targetDeviceReference, deviceData)
            transaction.update(
                inventoryReference,
                mapOf(
                    "assigned_terrarium_id" to targetTerrariumId,
                    "desiredState" to false,
                    "updated_at" to FieldValue.serverTimestamp()
                )
            )

            true
        }.addOnSuccessListener {
            onSuccess()
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }

    // ---------------------------------------------------------
    // DELETE A REGISTERED PHYSICAL DEVICE
    // Only allowed while actualState and desiredState are OFF.
    // ---------------------------------------------------------

    fun deletePhysicalOutlet(
        outletId: String,
        onSuccess: () -> Unit = {},
        onError: (Exception) -> Unit = {}
    ) {
        if (outletId.isBlank()) {
            onError(IllegalArgumentException("Invalid outlet ID."))
            return
        }

        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return
        }

        val inventoryReference =
            availableOutletsCollection().document(outletId)

        firestore.runTransaction { transaction ->
            val inventory = transaction.get(inventoryReference)

            if (!inventory.exists()) {
                throw IllegalStateException(
                    "This physical device no longer exists."
                )
            }

            if (inventory.getString("userId") != uid) {
                throw IllegalStateException(
                    "This device does not belong to your account."
                )
            }

            if (inventory.getBoolean("switchable") != true) {
                throw IllegalStateException(
                    "Only registered switchable devices can be deleted."
                )
            }

            val actualState =
                inventory.getBoolean("actualState") ?: false

            val desiredState =
                inventory.getBoolean("desiredState") ?: false

            if (actualState || desiredState) {
                throw IllegalStateException(
                    "Turn this device OFF before deleting it."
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

            val assignedDeviceReference =
                if (assignedTerrariumId.isNotBlank()) {
                    terrariumOutlets(assignedTerrariumId).document(outletId)
                } else {
                    null
                }

            val terrarium = terrariumReference?.let {
                transaction.get(it)
            }

            val assignedDevice = assignedDeviceReference?.let {
                transaction.get(it)
            }

            if (terrarium != null) {
                verifyTerrariumOwner(terrarium, uid)
            }

            if (assignedDevice?.exists() == true &&
                assignedDeviceReference != null
            ) {
                if (assignedDevice.getString("userId") != uid) {
                    throw IllegalStateException(
                        "You do not own this device assignment."
                    )
                }

                transaction.delete(assignedDeviceReference)
            }

            transaction.delete(inventoryReference)
            true
        }.addOnSuccessListener {
            onSuccess()
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }

    // ---------------------------------------------------------
    // CONVERT FIRESTORE DOCUMENT INTO TERRARIUM DEVICE
    // ---------------------------------------------------------

    private fun toTerrariumDevice(
        document: DocumentSnapshot,
        terrariumId: String
    ): TerrariumDevice {
        return TerrariumDevice(
            id = document.id,
            name = document.getString("name") ?: "",
            terrariumId = terrariumId,
            type = document.getString("type") ?: "",
            gpio = (document.get("gpio") as? Number)?.toInt() ?: -1,
            controlModeAuto =
                document.getBoolean("controlModeAuto") ?: false,
            sensorId = document.getString("sensorId") ?: "",
            sensorThresholdLow =
                (document.get("sensorThresholdLow") as? Number)?.toDouble()
                    ?: 0.0,
            sensorThresholdHigh =
                (document.get("sensorThresholdHigh") as? Number)?.toDouble()
                    ?: 0.0,
            desiredState =
                document.getBoolean("desiredState") ?: false,
            actualState =
                document.getBoolean("actualState") ?: false,
            powerOnTime =
                (document.get("powerOnTime") as? Number)?.toInt() ?: 800,
            powerOffTime =
                (document.get("powerOffTime") as? Number)?.toInt() ?: 2000
        )
    }

    companion object {
        fun outletIdForPosition(
            column: Int,
            row: Int,
            powerSource: String
        ): String {
            return when (powerSource) {
                "WALL" -> "outlet_wall_${column}_${row}"
                "LOW_POWER" -> "outlet_low_power_${column}_${row}"
                else -> throw IllegalArgumentException("Invalid power source.")
            }
        }
    }
}
