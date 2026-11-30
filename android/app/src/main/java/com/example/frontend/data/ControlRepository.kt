
package com.example.frontend.data

import android.util.Log
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration

data class OutletControlState(
    val id: String,
    val name: String,
    val type: String,
    val sensorId: String,
    val desiredState: Boolean,
    val actualState: Boolean,
    val controlModeAuto: Boolean
)

class ControlRepository(
    private val firestore: FirebaseFirestore =
        FirebaseFirestore.getInstance()
) {

    companion object {
        private const val TAG = "ControlRepository"
    }

    private fun getOutletCollection(terrariumId: String) =
        firestore.collection("terrariums")
            .document(terrariumId)
            .collection("outlets")

    private fun getOutletDocument(
        terrariumId: String,
        outletId: String
    ) =
        getOutletCollection(terrariumId)
            .document(outletId)

    // Update an individual outlet's desired state or automatic mode.
    fun updateControl(
        terrariumId: String,
        outletId: String,
        controlName: String,
        enabled: Boolean,
        onSuccess: () -> Unit = {},
        onError: (Exception) -> Unit = {}
    ) {

        val allowedControls = setOf(
            "desiredState",
            "controlModeAuto"
        )

        if (controlName !in allowedControls) {
            onError(
                IllegalArgumentException(
                    "Invalid control name: $controlName"
                )
            )
            return
        }

        val updates = mapOf(
            controlName to enabled,
            "updatedAt" to FieldValue.serverTimestamp()
        )

        Log.d(
            TAG,
            "Updating terrariums/$terrariumId/outlets/$outletId"
        )

        Log.d(TAG, "$controlName = $enabled")

        getOutletDocument(terrariumId, outletId)
            .update(updates)
            .addOnSuccessListener {
                Log.d(TAG, "Successfully updated $outletId")
                onSuccess()
            }
            .addOnFailureListener { exception ->
                Log.e(TAG, "Failed to update $outletId", exception)
                onError(exception)
            }
    }

    // Listen to every outlet belonging to a terrarium.
    fun listenToControls(
        terrariumId: String,
        onUpdate: (List<OutletControlState>) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration {

        return getOutletCollection(terrariumId)
            .addSnapshotListener { snapshot, error ->

                if (error != null) {
                    Log.e(TAG, "Error listening to outlets", error)
                    onError(error)
                    return@addSnapshotListener
                }

                if (snapshot == null) {
                    return@addSnapshotListener
                }

                val outlets = snapshot.documents.map { document ->

                    OutletControlState(
                        id = document.id,
                        name = document.getString("name") ?: document.id,
                        type = document.getString("type") ?: "",
                        sensorId = document.getString("sensorId") ?: "",
                        desiredState = document.getBoolean("desiredState") ?: false,
                        actualState = document.getBoolean("actualState") ?: false,
                        controlModeAuto = document.getBoolean("controlModeAuto") ?: false
                    )
                }

                Log.d(TAG, "Received ${outlets.size} outlets")

                onUpdate(outlets)
            }
    }
}
