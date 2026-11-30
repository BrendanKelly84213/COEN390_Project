
package com.example.frontend.data

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.ListenerRegistration

data class Terrarium(
    val id: String,
    val name: String,
    val userId: String = ""
)

class TerrariumRepository(
    private val firestore: FirebaseFirestore =
        FirebaseFirestore.getInstance(),
    private val auth: FirebaseAuth =
        FirebaseAuth.getInstance()
) {

    private val collection = firestore.collection("terrariums")

    // Create a terrarium belonging to the currently signed-in user.
    fun createTerrarium(
        name: String,
        onSuccess: (String) -> Unit,
        onError: (Exception) -> Unit
    ) {
        val currentUserId = auth.currentUser?.uid

        if (currentUserId.isNullOrBlank()) {
            onError(Exception("You must be signed in to create a terrarium."))
            return
        }

        val document = collection.document()

        val data = hashMapOf(
            "name" to name.trim(),
            "userId" to currentUserId,
            "created_at" to FieldValue.serverTimestamp()
        )

        document.set(data)
            .addOnSuccessListener {
                android.util.Log.d(
                    "TerrariumRepository",
                    "Created terrarium: ${document.id} for user: $currentUserId"
                )
                onSuccess(document.id)
            }
            .addOnFailureListener { error ->
                android.util.Log.e(
                    "TerrariumRepository",
                    "Failed to create terrarium",
                    error
                )
                onError(error)
            }
    }

    // Listen only to terrariums belonging to the signed-in user.
    fun listenToTerrariums(
        onUpdate: (List<Terrarium>) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration {

        val currentUserId = auth.currentUser?.uid

        if (currentUserId.isNullOrBlank()) {
            onUpdate(emptyList())

            // Return a harmless listener registration.
            return firestore.collection("_empty_listener")
                .addSnapshotListener { _, _ -> }
        }

        return collection
            .whereEqualTo("userId", currentUserId)
            .addSnapshotListener { snapshot, error ->

                if (error != null) {
                    android.util.Log.e(
                        "TerrariumRepository",
                        "Failed to retrieve terrariums",
                        error
                    )
                    onError(error)
                    return@addSnapshotListener
                }

                val terrariums = snapshot?.documents.orEmpty()
                    .mapNotNull { document ->
                        val name = document.getString("name")
                        val ownerId = document.getString("userId")

                        if (name.isNullOrBlank() || ownerId != currentUserId) {
                            return@mapNotNull null
                        }

                        Terrarium(
                            id = document.id,
                            name = name,
                            userId = ownerId
                        )
                    }

                android.util.Log.d(
                    "TerrariumRepository",
                    "Retrieved ${terrariums.size} terrariums for user $currentUserId"
                )

                onUpdate(terrariums)
            }
    }

    // Retrieve an individual terrarium only if the current user owns it.
    fun getTerrarium(
        terrariumId: String,
        onSuccess: (Terrarium) -> Unit,
        onError: (Exception) -> Unit
    ) {
        val currentUserId = auth.currentUser?.uid

        if (currentUserId.isNullOrBlank()) {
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
                } else if (ownerId != currentUserId) {
                    onError(Exception("You do not have permission to view this terrarium."))
                } else {
                    onSuccess(
                        Terrarium(
                            id = document.id,
                            name = name,
                            userId = ownerId
                        )
                    )
                }
            }
            .addOnFailureListener { error ->
                onError(error)
            }
    }

    // Delete a terrarium only if the current user owns it.
    fun deleteTerrarium(
        terrariumId: String,
        onSuccess: () -> Unit,
        onError: (Exception) -> Unit
    ) {
        val currentUserId = auth.currentUser?.uid

        if (currentUserId.isNullOrBlank()) {
            onError(Exception("You must be signed in to delete a terrarium."))
            return
        }

        val document = collection.document(terrariumId)

        document.get()
            .addOnSuccessListener { snapshot ->

                val ownerId = snapshot.getString("userId")

                if (!snapshot.exists()) {
                    onError(Exception("Terrarium not found."))
                    return@addOnSuccessListener
                }

                if (ownerId != currentUserId) {
                    onError(Exception("You do not have permission to delete this terrarium."))
                    return@addOnSuccessListener
                }

                document.delete()
                    .addOnSuccessListener {
                        onSuccess()
                    }
                    .addOnFailureListener { error ->
                        onError(error)
                    }
            }
            .addOnFailureListener { error ->
                onError(error)
            }
    }
}
