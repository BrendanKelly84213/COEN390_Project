package com.example.frontend.data

import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query

data class Terrarium(
    val id: String,
    val name: String,
    val userId: String = "",
    val deviceId: String = "",
    val livestreamPath: String = "",
    val livestreamCameraSlot: Int = 0
)

class TerrariumRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val auth: FirebaseAuth = FirebaseAuth.getInstance()
) {

    private val collection = firestore.collection("terrariums")

    // ---------------------------------------------------------
    // CREATE TERRARIUM
    // ---------------------------------------------------------

    fun createTerrarium(
        name: String,
        onSuccess: (String) -> Unit,
        onError: (Exception) -> Unit
    ) {
        val uid = auth.currentUser?.uid

        if (uid.isNullOrBlank()) {
            onError(Exception("You must be signed in to create a terrarium."))
            return
        }

        val document = collection.document()

        val data = hashMapOf(
            "name" to name.trim(),
            "userId" to uid,
            "created_at" to FieldValue.serverTimestamp()
        )

        document.set(data)
            .addOnSuccessListener {
                Log.d("TerrariumRepository", "Created terrarium: ${document.id}")
                onSuccess(document.id)
            }
            .addOnFailureListener { error ->
                Log.e("TerrariumRepository", "Failed to create terrarium", error)
                onError(error)
            }
    }

    // ---------------------------------------------------------
    // LISTEN TO USER'S TERRARIUMS
    // ---------------------------------------------------------

    fun listenToTerrariums(
        onUpdate: (List<Terrarium>) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration {

        val uid = auth.currentUser?.uid

        if (uid.isNullOrBlank()) {
            onUpdate(emptyList())

            return firestore.collection("_empty_listener")
                .addSnapshotListener { _, _ -> }
        }

        return collection
            .whereEqualTo("userId", uid)
            .addSnapshotListener { snapshot, error ->

                if (error != null) {
                    Log.e("TerrariumRepository", "Failed to retrieve terrariums", error)
                    onError(error)
                    return@addSnapshotListener
                }

                val terrariums = snapshot?.documents.orEmpty()
                    .mapNotNull { document ->

                        val name = document.getString("name")
                        val ownerId = document.getString("userId")

                        if (name.isNullOrBlank() || ownerId != uid) {
                            return@mapNotNull null
                        }

                        Terrarium(
                            id = document.id,
                            name = name,
                            userId = ownerId,
                            deviceId = (document.getString("device_id")
                                ?: document.getString("deviceId")
                                ?: "").trim().lowercase(),
                            livestreamPath = LivestreamRepository.normalizeStreamPath(
                                document.getString("livestream_path").orEmpty()
                            ),
                            livestreamCameraSlot =
                                (document.get("livestream_camera_slot") as? Number)?.toInt() ?: 0
                        )
                    }

                onUpdate(terrariums)
            }
    }

    // ---------------------------------------------------------
    // GET INDIVIDUAL TERRARIUM
    // ---------------------------------------------------------

    fun getTerrarium(
        terrariumId: String,
        onSuccess: (Terrarium) -> Unit,
        onError: (Exception) -> Unit
    ) {
        val uid = auth.currentUser?.uid

        if (uid.isNullOrBlank()) {
            onError(Exception("You must be signed in to view this terrarium."))
            return
        }

        collection.document(terrariumId)
            .get()
            .addOnSuccessListener { document ->

                val name = document.getString("name")
                val ownerId = document.getString("userId")

                if (!document.exists() || name.isNullOrBlank()) {
                    onError(Exception("Terrarium not found."))
                } else if (ownerId != uid) {
                    onError(Exception("You do not have permission to view this terrarium."))
                } else {
                    onSuccess(
                        Terrarium(
                            id = document.id,
                            name = name,
                            userId = ownerId,
                            deviceId = (document.getString("device_id")
                                ?: document.getString("deviceId")
                                ?: "").trim().lowercase(),
                            livestreamPath = LivestreamRepository.normalizeStreamPath(
                                document.getString("livestream_path").orEmpty()
                            ),
                            livestreamCameraSlot =
                                (document.get("livestream_camera_slot") as? Number)?.toInt() ?: 0
                        )
                    )
                }
            }
            .addOnFailureListener { error ->
                onError(error)
            }
    }

    // ---------------------------------------------------------
    // DELETE TERRARIUM
    // ---------------------------------------------------------

    fun deleteTerrarium(
        terrariumId: String,
        onSuccess: () -> Unit,
        onError: (Exception) -> Unit
    ) {
        val uid = auth.currentUser?.uid

        if (uid.isNullOrBlank()) {
            onError(Exception("You must be signed in to delete a terrarium."))
            return
        }

        val terrariumRef = collection.document(terrariumId)

        terrariumRef.get()
            .addOnSuccessListener { terrarium ->

                if (!terrarium.exists()) {
                    onError(Exception("The selected terrarium does not exist."))
                    return@addOnSuccessListener
                }

                if (terrarium.getString("userId") != uid) {
                    onError(Exception("You do not have permission to delete this terrarium."))
                    return@addOnSuccessListener
                }

                terrariumRef.collection("sensors")
                    .get()
                    .addOnSuccessListener { sensors ->

                        if (!sensors.isEmpty) {
                            onError(
                                Exception(
                                    "This terrarium still has sensors registered to it. " +
                                            "Please deregister and remove all sensors before deleting it."
                                )
                            )
                            return@addOnSuccessListener
                        }

                        val linkedDeviceId = (terrarium.getString("device_id")
                            ?: terrarium.getString("deviceId")
                            ?: "").trim().lowercase()

                        deleteTerrariumData(terrariumId, uid, linkedDeviceId)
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
            .addOnFailureListener { exception ->
                onError(exception)
            }
    }

    // ---------------------------------------------------------
    // DELETE TERRARIUM DATA
    // ---------------------------------------------------------

    private fun deleteTerrariumData(
        terrariumId: String,
        userId: String,
        linkedDeviceId: String = ""
    ): Task<Void> {

        val terrariumRef = collection.document(terrariumId)

        val sensorsRef = terrariumRef.collection("sensors")
        val outletsRef = terrariumRef.collection("outlets")

        val availableSensorsRef = firestore
            .collection("users")
            .document(userId)
            .collection("available_sensors")

        return sensorsRef.get()
            .continueWithTask { task ->

                if (!task.isSuccessful) {
                    throw task.exception
                        ?: Exception("Failed to retrieve sensors.")
                }

                val sensors = task.result.documents

                val sensorTasks = sensors.map { sensor ->

                    deleteCollectionDocuments(
                        sensor.reference.collection("measurements")
                    ).continueWithTask {

                        val batch = firestore.batch()

                        // Delete terrarium sensor.
                        batch.delete(sensor.reference)

                        // Delete corresponding user inventory sensor.
                        batch.delete(
                            availableSensorsRef.document(sensor.id)
                        )

                        batch.commit()
                    }
                }

                Tasks.whenAll(sensorTasks)
            }
            .continueWithTask {

                // Delete terrarium outlet configurations.
                deleteCollectionDocuments(outletsRef)
            }
            .continueWithTask {

                // Release physical outlets.
                releasePhysicalOutlets(userId, terrariumId)
            }
            .continueWithTask {

                // Detach from any paired Raspberry Pi controller.
                unlinkFromController(linkedDeviceId, terrariumId)
            }
            .continueWithTask {

                // Delete terrarium last.
                terrariumRef.delete()
            }
    }

    private fun unlinkFromController(
        deviceId: String,
        terrariumId: String
    ): Task<Void> {
        if (deviceId.isBlank()) {
            return Tasks.forResult(null)
        }

        val deviceRef = firestore.collection("devices").document(deviceId)
        return deviceRef.get()
            .continueWithTask { task ->
                val snapshot = if (task.isSuccessful) task.result else null
                if (snapshot == null || !snapshot.exists()) {
                    return@continueWithTask Tasks.forResult(null)
                }

                val updates = mutableMapOf<String, Any>(
                    "terrarium_ids" to FieldValue.arrayRemove(terrariumId),
                    "updated_at" to FieldValue.serverTimestamp()
                )

                val rawCameras = snapshot.get("camera_assignments") as? Map<*, *>
                rawCameras?.forEach { (slotKey, entry) ->
                    val slotName = slotKey as? String ?: return@forEach
                    val entryMap = entry as? Map<*, *> ?: return@forEach
                    if (entryMap["terrariumId"] == terrariumId) {
                        updates["camera_assignments.$slotName"] = FieldValue.delete()
                    }
                }

                deviceRef.update(updates)
            }
    }

    // ---------------------------------------------------------
    // DELETE DOCUMENTS FROM A SUBCOLLECTION
    // ---------------------------------------------------------

    private fun deleteCollectionDocuments(
        collection: Query
    ): Task<Void> {

        return collection.get()
            .continueWithTask { task ->

                if (!task.isSuccessful) {
                    throw task.exception
                        ?: Exception("Failed to retrieve documents.")
                }

                val documents = task.result.documents

                val batches = documents.chunked(450)

                val batchTasks = batches.map { chunk ->

                    val batch = firestore.batch()

                    chunk.forEach { document ->
                        batch.delete(document.reference)
                    }

                    batch.commit()
                }

                Tasks.whenAll(batchTasks)
            }
    }

    // ---------------------------------------------------------
    // RELEASE PHYSICAL OUTLETS
    // ---------------------------------------------------------

    private fun releasePhysicalOutlets(
        userId: String,
        terrariumId: String
    ): Task<Void> {

        val inventoryRef = firestore
            .collection("users")
            .document(userId)
            .collection("available_outlets")

        return inventoryRef
            .whereEqualTo("assigned_terrarium_id", terrariumId)
            .get()
            .continueWithTask { task ->

                if (!task.isSuccessful) {
                    throw task.exception
                        ?: Exception("Failed to retrieve physical outlets.")
                }

                val outlets = task.result.documents

                val batches = outlets.chunked(450)

                val batchTasks = batches.map { chunk ->

                    val batch = firestore.batch()

                    chunk.forEach { outlet ->
                        batch.update(
                            outlet.reference,
                            mapOf(
                                "assigned_terrarium_id" to "",
                                "desiredState" to false,
                                "updated_at" to FieldValue.serverTimestamp()
                            )
                        )
                    }

                    batch.commit()
                }

                Tasks.whenAll(batchTasks)
            }
    }
}