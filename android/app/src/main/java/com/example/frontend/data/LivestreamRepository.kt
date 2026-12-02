package com.example.frontend.data

import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration

data class LivestreamConfig(
    val url: String,
    val terrariumId: String
)

class LivestreamRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance()
) {
    private val livestreamRef =
        firestore.collection("settings").document("livestream")

    // Android-owned assignment document; the Raspberry Pi document is read-only.
    private val assignmentRef =
        firestore.collection("settings").document("livestream_assignment")

    fun listenToStream(
        onUpdate: (LivestreamConfig?) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration {
        return assignmentRef.addSnapshotListener { snapshot, exception ->
            if (exception != null) {
                onError(exception)
                return@addSnapshotListener
            }

            if (snapshot == null || !snapshot.exists()) {
                onUpdate(null)
                return@addSnapshotListener
            }

            val terrariumId = snapshot.getString("terrariumId").orEmpty()
            val url = snapshot.getString("url").orEmpty()

            if (terrariumId.isBlank() || url.isBlank()) {
                onUpdate(null)
            } else {
                onUpdate(LivestreamConfig(url = url, terrariumId = terrariumId))
            }
        }
    }

    fun enableLivestream(
        terrariumId: String,
        onSuccess: () -> Unit,
        onError: (Exception) -> Unit
    ) {
        if (terrariumId.isBlank()) {
            onError(IllegalArgumentException("Terrarium ID is missing."))
            return
        }

        firestore.runTransaction { transaction ->
            val piSnapshot = transaction.get(livestreamRef)
            val assignmentSnapshot = transaction.get(assignmentRef)

            val terrariumRef =
                firestore.collection("terrariums").document(terrariumId)
            val terrariumSnapshot = transaction.get(terrariumRef)

            if (!terrariumSnapshot.exists()) {
                throw IllegalStateException("The selected terrarium does not exist.")
            }

            val hlsUrl = piSnapshot.getString("hls_url")
                ?.trim()
                ?.takeIf {
                    it.startsWith("https://", ignoreCase = true) ||
                            it.startsWith("http://", ignoreCase = true)
                }
                ?: throw IllegalStateException(
                    "The Raspberry Pi livestream URL is not available. Make sure the Raspberry Pi is running."
                )

            val assignedTerrariumId =
                assignmentSnapshot.getString("terrariumId").orEmpty()

            if (assignedTerrariumId.isNotBlank() &&
                assignedTerrariumId != terrariumId
            ) {
                throw IllegalStateException(
                    "The camera is already assigned to another terrarium. Disable it there first."
                )
            }

            transaction.update(terrariumRef, "livestream_url", hlsUrl)
            transaction.set(
                assignmentRef,
                mapOf(
                    "terrariumId" to terrariumId,
                    "url" to hlsUrl,
                    "updated_at" to FieldValue.serverTimestamp()
                )
            )
            null
        }.addOnSuccessListener {
            onSuccess()
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }

    fun removeStream(
        terrariumId: String,
        onSuccess: () -> Unit,
        onError: (Exception) -> Unit
    ) {
        firestore.runTransaction { transaction ->
            val assignmentSnapshot = transaction.get(assignmentRef)

            val terrariumRef =
                firestore.collection("terrariums").document(terrariumId)
            val terrariumSnapshot = transaction.get(terrariumRef)

            if (!terrariumSnapshot.exists()) {
                throw IllegalStateException("The selected terrarium does not exist.")
            }

            val assignedTerrariumId =
                assignmentSnapshot.getString("terrariumId").orEmpty()

            if (assignedTerrariumId != terrariumId) {
                throw IllegalStateException(
                    "This terrarium does not currently own the camera."
                )
            }

            transaction.update(
                terrariumRef,
                "livestream_url",
                FieldValue.delete()
            )
            transaction.delete(assignmentRef)
            null
        }.addOnSuccessListener {
            onSuccess()
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }
}
