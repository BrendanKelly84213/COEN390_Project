package com.example.frontend.data


import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.FieldValue

// ---------------------------------------------------------
// PHYSICAL OUTLET INVENTORY
// ---------------------------------------------------------

data class AvailableOutlet(
    val id: String = "",
    val name: String = "",
    val type: String = "",
    val switchable: Boolean = true,
    val physicalColumn: Int = -1,
    val physicalRow: Int = -1,
    val assignedTerrariumId: String = "",
    val actualState: Boolean = false,
    val desiredState: Boolean = false,
    val gpio: Int = -1,
)

// ---------------------------------------------------------
// OUTLET CONFIGURATION FOR A TERRARIUM
// ---------------------------------------------------------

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
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance()
) {

    private val availableOutletsCollection =
        firestore.collection("available_outlets")

    private val terrariumsCollection =
        firestore.collection("terrariums")

    private fun terrariumOutlets(terrariumId: String) =
        terrariumsCollection
            .document(terrariumId)
            .collection("outlets")

    private val gpioMap = mapOf(
        "10" to 17,
        "11" to 27,
        "20" to 22,
        "21" to 23
    )

    // ---------------------------------------------------------
    // REGISTER A PHYSICAL DEVICE
    //
    // Column 0 = always-on (not selectable)
    // Columns 1 and 2 = four switchable outlets
    // ---------------------------------------------------------

    fun addPhysicalOutlet(
        name: String,
        type: String,
        column: Int,
        row: Int,
        onSuccess: (String) -> Unit = {},
        onError: (Exception) -> Unit = {}
    ) {
        if (name.isBlank()) {
            onError(IllegalArgumentException("Enter a device name."))
            return
        }

        if (type !in listOf("Heat", "Light", "Humidity")) {
            onError(IllegalArgumentException("Select a valid device type."))
            return
        }

        if (column !in 1..2 || row !in 0..1) {
            onError(
                IllegalArgumentException(
                    "Select one of the four switchable outlet positions."
                )
            )
            return
        }

        val outletId = "outlet_${column}_${row}"
        val outletReference = availableOutletsCollection.document(outletId)

        firestore.runTransaction { transaction ->
            val existingOutlet = transaction.get(outletReference)

            if (existingOutlet.exists()) {
                throw IllegalStateException(
                    "This physical outlet position is already registered."
                )
            }

            val outletData = mapOf(
                "outlet_id" to outletId,
                "name" to name.trim(),
                "type" to type,
                "switchable" to true,
                "physical_column" to column,
                "physical_row" to row,
                "assigned_terrarium_id" to "",
                "actualState" to false,
                "desiredState" to false
            )

            transaction.set(outletReference, outletData)
        }.addOnSuccessListener {
            onSuccess(outletId)
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }

    // ---------------------------------------------------------
    // LISTEN TO PHYSICAL OUTLET INVENTORY
    // ---------------------------------------------------------

    fun listenToAvailableOutlets(
        onUpdate: (List<AvailableOutlet>) -> Unit,
        onError: (Exception) -> Unit = {}
    ): ListenerRegistration {
        return availableOutletsCollection.addSnapshotListener { snapshot, error ->
            if (error != null) {
                onError(error)
                return@addSnapshotListener
            }

            val outlets = snapshot?.documents?.map { document ->
                AvailableOutlet(
                    id = document.id,
                    name = document.getString("name") ?: "",
                    type = document.getString("type") ?: "",
                    switchable = document.getBoolean("switchable") ?: true,
                    physicalColumn = (document.get("physical_column") as? Number)
                        ?.toInt() ?: -1,
                    physicalRow = (document.get("physical_row") as? Number)
                        ?.toInt() ?: -1,
                    gpio = (document.get("gpio") as? Number)?.toInt() ?: -1,
                    assignedTerrariumId =
                        document.getString("assigned_terrarium_id") ?: "",
                    actualState = document.getBoolean("actualState") ?: false,)
            } ?: emptyList()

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

                val devices = snapshot?.documents?.map { document ->
                    toTerrariumDevice(document, terrariumId)
                } ?: emptyList()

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
        onError: (Exception) -> Unit = {},
    ) {
        if (outletId.isBlank() || terrariumId.isBlank()) {
            onError(IllegalArgumentException("Invalid device information."))
            return
        }

        val inventoryReference = availableOutletsCollection.document(outletId)
        val terrariumReference = terrariumsCollection.document(terrariumId)
        val deviceReference = terrariumOutlets(terrariumId).document(outletId)

        firestore.runTransaction { transaction ->
            val inventory = transaction.get(inventoryReference)
            val terrarium = transaction.get(terrariumReference)
            val existingDevice = transaction.get(deviceReference)

            if (!inventory.exists()) {
                throw IllegalStateException(
                    "The selected physical outlet does not exist."
                )
            }

            if (!terrarium.exists()) {
                throw IllegalStateException("The selected terrarium does not exist.")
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

            // Always use the registered physical device's name and type.
            val registeredName = inventory.getString("name") ?: name
            val registeredType = inventory.getString("type") ?: type
            val physicalColumn =
                (inventory.get("physical_column") as? Number)?.toInt() ?: -1

            val physicalRow =
                (inventory.get("physical_row") as? Number)?.toInt() ?: -1

            val position = "$physicalColumn$physicalRow"

            val gpio = gpioMap[position]
                ?: throw IllegalStateException(
                    "No GPIO mapping exists for position $position."
                )

            if (registeredName.isBlank() || registeredType.isBlank()) {
                throw IllegalStateException(
                    "The registered device is missing its name or type."
                )
            }
            val deviceData = mapOf(
                "outlet_id" to outletId,
                "name" to registeredName,
                "terrariumId" to terrariumId,
                "type" to registeredType,
                "gpio" to gpio,
                "switchable" to (inventory.getBoolean("switchable") ?: true),
                "actualState" to (inventory.getBoolean("actualState") ?: false),
                "desiredState" to (inventory.getBoolean("desiredState") ?: false),
                "controlModeAuto" to controlModeAuto,
                "sensorId" to "",
                "sensorThresholdLow" to 0.0,
                "sensorThresholdHigh" to 0.0,
                "powerOnTime" to 800,
                "powerOffTime" to 2000,
                "updated_at" to FieldValue.serverTimestamp()
            )
            transaction.set(deviceReference, deviceData)
            transaction.update(
                inventoryReference,
                "assigned_terrarium_id",
                terrariumId
            )
        }.addOnSuccessListener {
            onSuccess()
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }

    // ---------------------------------------------------------
    // UPDATE DEVICE CONFIGURATION
    //
    // sensorThresholdLow / sensorThresholdHigh are the device's
    // operating range, not the future alert thresholds.
    // A value of 0.0 / 0.0 is allowed while the range is being
    // configured. Automatic control should not act on that range.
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

        if (!type.equals("Heat", ignoreCase = true) &&
            !type.equals("Humidity", ignoreCase = true)
        ) {
            onError(IllegalArgumentException("This device type does not support sensor control."))
            return
        }

        if (!thresholdLow.isFinite() || !thresholdHigh.isFinite()) {
            onError(IllegalArgumentException("Operating range values must be valid numbers."))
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

        val deviceReference = terrariumOutlets(terrariumId).document(outletId)

        deviceReference.update(
            mapOf(
                "type" to type,
                "controlModeAuto" to controlModeAuto,
                "sensorId" to sensorId,
                "sensorThresholdLow" to thresholdLow,
                "sensorThresholdHigh" to thresholdHigh
            )
        ).addOnFailureListener { exception ->
            onError(exception)
        }
    }

    // ---------------------------------------------------------
    // SAVE DAILY LIGHTING SCHEDULE
    //
    // controlModeAuto is reused as the schedule-enabled flag
    // for Light devices. Times are integers in HHMM format:
    // 800 = 08:00, 2000 = 20:00.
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
            return value in 0..2359 && hours in 0..23 && minutes in 0..59
        }

        if (!isValidTime(powerOnTime) || !isValidTime(powerOffTime)) {
            onError(
                IllegalArgumentException(
                    "Enter valid 24-hour times. For example, 800 for 08:00 or 2000 for 20:00."
                )
            )
            return
        }

        val deviceReference = terrariumOutlets(terrariumId).document(outletId)

        firestore.runTransaction { transaction ->
            val device = transaction.get(deviceReference)

            if (!device.exists()) {
                throw IllegalStateException("This device is no longer assigned to the terrarium.")
            }

            val type = device.getString("type") ?: ""
            if (!type.equals("Light", ignoreCase = true)) {
                throw IllegalStateException("Daily schedules can only be used with lighting devices.")
            }

            transaction.update(
                deviceReference,
                mapOf(
                    "controlModeAuto" to controlModeAuto,
                    "powerOnTime" to powerOnTime,
                    "powerOffTime" to powerOffTime,
                    "sensorId" to ""
                )
            )
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }

    // ---------------------------------------------------------
    // UPDATE DESIRED STATE
    //
    // Android uses this only for manual control.
    // The Pi reads desiredState and writes actualState after
    // applying the relay command.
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

        val inventoryReference = availableOutletsCollection.document(outletId)
        val deviceReference = terrariumOutlets(terrariumId).document(outletId)

        firestore.runTransaction { transaction ->
            val inventory = transaction.get(inventoryReference)
            val device = transaction.get(deviceReference)

            if (!inventory.exists() || !device.exists()) {
                throw IllegalStateException(
                    "This device is no longer assigned to the terrarium."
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

            transaction.update(inventoryReference, "desiredState", enabled)
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }

    // ---------------------------------------------------------
    // UPDATE ACTUAL STATE
    //
    // Raspberry Pi calls this after physically changing a relay.
    // ---------------------------------------------------------

    fun updateActualState(
        terrariumId: String,
        outletId: String,
        enabled: Boolean,
        onError: (Exception) -> Unit = {}
    ) {
        if (outletId.isBlank()) {
            onError(IllegalArgumentException("Invalid outlet ID."))
            return
        }

        availableOutletsCollection
            .document(outletId)
            .update("actualState", enabled)
            .addOnFailureListener { exception ->
                onError(exception)
            }
    }

    // ---------------------------------------------------------
    // UNASSIGN DEVICE FROM TERRARIUM
    //
    // Deletes only the terrarium configuration document.
    // Keeps the physical outlet in available_outlets.
    // desiredState is reset to OFF; actualState is left for the
    // Pi to report after it has physically changed the relay.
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

        val inventoryReference = availableOutletsCollection.document(outletId)
        val deviceReference = terrariumOutlets(terrariumId).document(outletId)

        firestore.runTransaction { transaction ->
            val inventory = transaction.get(inventoryReference)
            val device = transaction.get(deviceReference)

            if (!device.exists()) {
                throw IllegalStateException(
                    "This device is no longer assigned to this terrarium."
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
                        "desiredState" to false
                    )
                )
            }
        }.addOnSuccessListener {
            onSuccess()
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }

    // ---------------------------------------------------------
    // DELETE A REGISTERED PHYSICAL DEVICE
    //
    // This removes the physical outlet from available_outlets.
    // If it is assigned, its terrarium configuration is also
    // deleted. A device can only be deleted while it is OFF.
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

        val inventoryReference = availableOutletsCollection.document(outletId)

        firestore.runTransaction { transaction ->
            val inventory = transaction.get(inventoryReference)

            if (!inventory.exists()) {
                throw IllegalStateException("This physical device no longer exists.")
            }

            if (inventory.getBoolean("switchable") != true) {
                throw IllegalStateException("Only registered switchable devices can be deleted.")
            }

            val actualState = inventory.getBoolean("actualState") ?: false
            val desiredState = inventory.getBoolean("desiredState") ?: false

            if (actualState || desiredState) {
                throw IllegalStateException(
                    "Turn this device OFF before deleting it."
                )
            }

            val assignedTerrariumId =
                inventory.getString("assigned_terrarium_id") ?: ""

            // Read the assigned terrarium configuration before making writes.
            val assignedDeviceReference = if (assignedTerrariumId.isNotBlank()) {
                terrariumOutlets(assignedTerrariumId).document(outletId)
            } else {
                null
            }

            val assignedDevice = assignedDeviceReference?.let { reference ->
                transaction.get(reference)
            }

            if (assignedDevice?.exists() == true && assignedDeviceReference != null) {
                transaction.delete(assignedDeviceReference)
            }

            transaction.delete(inventoryReference)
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
            controlModeAuto =
                document.getBoolean("controlModeAuto") ?: false,
            sensorId = document.getString("sensorId") ?: "",
            sensorThresholdLow =
                (document.get("sensorThresholdLow") as? Number)?.toDouble() ?: 0.0,
            sensorThresholdHigh =
                (document.get("sensorThresholdHigh") as? Number)?.toDouble() ?: 0.0,
            powerOnTime = (document.get("powerOnTime") as? Number)?.toInt() ?: 800,
            powerOffTime = (document.get("powerOffTime") as? Number)?.toInt() ?: 2000,
            gpio = (document.get("gpio") as? Number)?.toInt() ?: -1,
        )
    }
}
