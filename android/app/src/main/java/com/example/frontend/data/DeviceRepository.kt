package com.example.frontend.data

import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions

data class TerrariumDevice(
    val id: String = "",
    val name: String = "",
    val terrariumId: String = "",
    val type: String = "",
    val controlModeAuto: Boolean = false,
    val sensorId: String = "",
    val sensorThresholdLow: Double = 0.0,
    val sensorThresholdHigh: Double = 0.0,
    val desiredState: Boolean = false,
    val actualState: Boolean = false
)

class DeviceRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance()
) {

    private val outletsCollection =
        firestore.collection("outlets")

    // ---------------------------------------------------------
    // INITIALIZE OUTLETS
    // Creates missing outlet documents without overwriting
    // existing outlet configurations.
    // ---------------------------------------------------------

    fun initializeOutlets(
        onComplete: () -> Unit = {},
        onError: (Exception) -> Unit = {}
    ) {
        val batch = firestore.batch()

        for (i in 1..6) {

            val outletRef = outletsCollection
                .document("outlet_$i")

            val defaultOutlet = mapOf(
                "actualState" to false,
                "desiredState" to false,
                "controlModeAuto" to false,
                "sensorId" to "",
                "sensorThresholdLow" to 0.0,
                "sensorThresholdHigh" to 0.0,
                "terrariumId" to "",
                "type" to "",
                "name" to "",
                "switchable" to (i <= 4)
            )

            batch.set(
                outletRef,
                defaultOutlet,
                SetOptions.merge()
            )
        }

        batch.commit()
            .addOnSuccessListener {
                onComplete()
            }
            .addOnFailureListener { exception ->
                onError(exception)
            }
    }

    // ---------------------------------------------------------
    // LISTEN TO TERRARIUM DEVICES
    // Retrieves outlets assigned to a specific terrarium.
    // ---------------------------------------------------------

    fun listenToDevices(
        terrariumId: String,
        onUpdate: (List<TerrariumDevice>) -> Unit,
        onError: (Exception) -> Unit = {}
    ): ListenerRegistration {

        return outletsCollection
            .whereEqualTo("terrariumId", terrariumId)
            .addSnapshotListener { snapshot, error ->

                if (error != null) {
                    onError(error)
                    return@addSnapshotListener
                }

                val devices = snapshot?.documents?.map { document ->

                    TerrariumDevice(
                        id = document.id,
                        name = document.getString("name") ?: "",
                        terrariumId =
                            document.getString("terrariumId") ?: "",
                        type = document.getString("type") ?: "",
                        controlModeAuto =
                            document.getBoolean("controlModeAuto") ?: false,
                        sensorId =
                            document.getString("sensorId") ?: "",
                        sensorThresholdLow =
                            (document.get("sensorThresholdLow") as? Number)?.toDouble() ?: 0.0,

                        sensorThresholdHigh =
                            (document.get("sensorThresholdHigh") as? Number)?.toDouble() ?: 0.0,
                        desiredState =
                            document.getBoolean("desiredState") ?: false,
                        actualState =
                            document.getBoolean("actualState") ?: false
                    )
                } ?: emptyList()

                onUpdate(devices)
            }
    }

    // ---------------------------------------------------------
    // UPDATE OUTLET CONFIGURATION
    // Updates type, sensor, thresholds and control mode.
    // ---------------------------------------------------------

    fun saveDeviceConfiguration(
        outletId: String,
        type: String,
        controlModeAuto: Boolean,
        sensorId: String,
        thresholdLow: Double,
        thresholdHigh: Double,
        onError: (Exception) -> Unit = {}
    ) {
        outletsCollection
            .document(outletId)
            .update(
                mapOf(
                    "type" to type,
                    "controlModeAuto" to controlModeAuto,
                    "sensorId" to sensorId,
                    "sensorThresholdLow" to thresholdLow,
                    "sensorThresholdHigh" to thresholdHigh
                )
            )
            .addOnFailureListener { exception ->
                onError(exception)
            }
    }

    // ---------------------------------------------------------
    // UPDATE DESIRED STATE
    // Used by the app for manual outlet control.
    // ---------------------------------------------------------

    fun setDesiredState(
        outletId: String,
        enabled: Boolean,
        onError: (Exception) -> Unit = {}
    ) {
        outletsCollection
            .document(outletId)
            .update("desiredState", enabled)
            .addOnFailureListener { exception ->
                onError(exception)
            }
    }

    // ---------------------------------------------------------
    // UPDATE ACTUAL STATE
    // Normally called by the Raspberry Pi, not the Android app.
    // ---------------------------------------------------------

    fun updateActualState(
        outletId: String,
        enabled: Boolean,
        onError: (Exception) -> Unit = {}
    ) {
        outletsCollection
            .document(outletId)
            .update("actualState", enabled)
            .addOnFailureListener { exception ->
                onError(exception)
            }
    }

    // ---------------------------------------------------------
    // ASSIGN OUTLET TO TERRARIUM
    // ---------------------------------------------------------

    fun assignOutlet(
        outletId: String,
        name: String,
        terrariumId: String,
        onError: (Exception) -> Unit = {}
    ) {
        outletsCollection
            .document(outletId)
            .update(
                mapOf(
                    "name" to name.trim(),
                    "terrariumId" to terrariumId
                )
            )
            .addOnFailureListener { exception ->
                onError(exception)
            }
    }

    // ---------------------------------------------------------
    // REMOVE OUTLET FROM TERRARIUM
    // Keeps the outlet document but clears its assignment.
    // ---------------------------------------------------------

    fun unassignOutlet(
        outletId: String,
        onError: (Exception) -> Unit = {}
    ) {
        outletsCollection
            .document(outletId)
            .update(
                mapOf(
                    "name" to "",
                    "terrariumId" to "",
                    "type" to "",
                    "sensorId" to "",
                    "sensorThresholdLow" to 0.0,
                    "sensorThresholdHigh" to 0.0,
                    "controlModeAuto" to false,
                    "desiredState" to false
                )
            )
            .addOnFailureListener { exception ->
                onError(exception)
            }
    }

    fun listenToAllOutlets(
        onUpdate: (List<TerrariumDevice>) -> Unit,
        onError: (Exception) -> Unit = {}
    ): ListenerRegistration {
        return outletsCollection.addSnapshotListener { snapshot, error ->

            if (error != null) {
                onError(error)
                return@addSnapshotListener
            }

            val devices = snapshot?.documents?.map { document ->
                TerrariumDevice(
                    id = document.id,
                    name = document.getString("name") ?: "",
                    terrariumId = document.getString("terrariumId") ?: "",
                    type = document.getString("type") ?: "",
                    controlModeAuto = document.getBoolean("controlModeAuto") ?: false,
                    sensorId = document.getString("sensorId") ?: "",
                    sensorThresholdLow =
                        (document.get("sensorThresholdLow") as? Number)?.toDouble() ?: 0.0,
                    sensorThresholdHigh =
                        (document.get("sensorThresholdHigh") as? Number)?.toDouble() ?: 0.0,
                    desiredState = document.getBoolean("desiredState") ?: false,
                    actualState = document.getBoolean("actualState") ?: false
                )
            } ?: emptyList()

            onUpdate(devices.sortedBy { it.id })
        }
    }
}
