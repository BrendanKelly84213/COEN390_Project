
package com.example.frontend.data

import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration

data class UserProfile(
    val uid: String = "",
    val email: String = "",
    val displayName: String = "",
    val createdAt: Timestamp? = null,
    val updatedAt: Timestamp? = null
)

class UserRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance()
) {

    private val usersCollection = firestore.collection("users")

    // CREATE USER PROFILE
    fun createUser(
        uid: String,
        email: String,
        displayName: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        val userData = hashMapOf(
            "email" to email.trim(),
            "displayName" to displayName.trim(),
            "created_at" to FieldValue.serverTimestamp(),
            "updated_at" to FieldValue.serverTimestamp()
        )

        usersCollection.document(uid)
            .set(userData)
            .addOnSuccessListener {
                onSuccess()
            }
            .addOnFailureListener { exception ->
                onError(exception.localizedMessage ?: "Unable to create user profile.")
            }
    }

    // GET USER PROFILE ONCE
    fun getUser(
        uid: String,
        onSuccess: (UserProfile?) -> Unit,
        onError: (String) -> Unit
    ) {
        usersCollection.document(uid)
            .get()
            .addOnSuccessListener { document ->
                if (document.exists()) {
                    val profile = UserProfile(
                        uid = document.id,
                        email = document.getString("email") ?: "",
                        displayName = document.getString("displayName") ?: "",
                        createdAt = document.getTimestamp("created_at"),
                        updatedAt = document.getTimestamp("updated_at")
                    )

                    onSuccess(profile)
                } else {
                    onSuccess(null)
                }
            }
            .addOnFailureListener { exception ->
                onError(exception.localizedMessage ?: "Unable to retrieve user profile.")
            }
    }

    // LISTEN TO USER PROFILE CHANGES
    fun listenToUser(
        uid: String,
        onUserChanged: (UserProfile?) -> Unit,
        onError: (String) -> Unit
    ): ListenerRegistration {
        return usersCollection.document(uid)
            .addSnapshotListener { document, exception ->

                if (exception != null) {
                    onError(exception.localizedMessage ?: "Unable to listen to user profile.")
                    return@addSnapshotListener
                }

                if (document == null || !document.exists()) {
                    onUserChanged(null)
                    return@addSnapshotListener
                }

                val profile = UserProfile(
                    uid = document.id,
                    email = document.getString("email") ?: "",
                    displayName = document.getString("displayName") ?: "",
                    createdAt = document.getTimestamp("created_at"),
                    updatedAt = document.getTimestamp("updated_at")
                )

                onUserChanged(profile)
            }
    }

    // UPDATE DISPLAY NAME
    fun updateUser(
        uid: String,
        displayName: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        usersCollection.document(uid)
            .update(
                mapOf(
                    "displayName" to displayName.trim(),
                    "updated_at" to FieldValue.serverTimestamp()
                )
            )
            .addOnSuccessListener {
                onSuccess()
            }
            .addOnFailureListener { exception ->
                onError(exception.localizedMessage ?: "Unable to update user profile.")
            }
    }

    // DELETE USER PROFILE DOCUMENT
    fun deleteUserDocument(
        uid: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        usersCollection.document(uid)
            .delete()
            .addOnSuccessListener {
                onSuccess()
            }
            .addOnFailureListener { exception ->
                onError(exception.localizedMessage ?: "Unable to delete user profile.")
            }
    }
}
