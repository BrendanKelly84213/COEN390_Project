
package com.example.frontend.data

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.UserProfileChangeRequest

class AuthRepository(
    private val auth: FirebaseAuth = FirebaseAuth.getInstance(),
    private val userRepository: UserRepository = UserRepository()
) {

    // CREATE AUTHENTICATION ACCOUNT AND FIRESTORE PROFILE
    fun signUp(
        email: String,
        password: String,
        displayName: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        val cleanEmail = email.trim()
        val cleanDisplayName = displayName.trim()

        auth.createUserWithEmailAndPassword(cleanEmail, password)
            .addOnSuccessListener { result ->

                val firebaseUser = result.user

                if (firebaseUser == null) {
                    onError("Account was created, but the user information could not be retrieved.")
                    return@addOnSuccessListener
                }

                // Save the display name to Firebase Authentication too.
                val profileUpdates = UserProfileChangeRequest.Builder()
                    .setDisplayName(cleanDisplayName)
                    .build()

                firebaseUser.updateProfile(profileUpdates)
                    .addOnCompleteListener {

                        // Create the Firestore user document.
                        userRepository.createUser(
                            uid = firebaseUser.uid,
                            email = cleanEmail,
                            displayName = cleanDisplayName,
                            onSuccess = {
                                onSuccess()
                            },
                            onError = { error ->
                                onError(
                                    "Your account was created, but your Firestore profile " +
                                            "could not be saved. Please try signing in again. $error"
                                )
                            }
                        )
                    }
            }
            .addOnFailureListener { exception ->
                onError(exception.localizedMessage ?: "Unable to create account.")
            }
    }

    // SIGN IN AND CHECK THAT A FIRESTORE PROFILE EXISTS
    fun signIn(
        email: String,
        password: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        auth.signInWithEmailAndPassword(email.trim(), password)
            .addOnSuccessListener { result ->

                val firebaseUser = result.user

                if (firebaseUser == null) {
                    onError("Unable to retrieve your account information.")
                    return@addOnSuccessListener
                }

                // Check whether this user already has a Firestore document.
                userRepository.getUser(
                    uid = firebaseUser.uid,
                    onSuccess = { profile ->

                        if (profile != null) {
                            onSuccess()
                        } else {
                            // Recover a missing profile using the Auth display name.
                            val displayName = firebaseUser.displayName
                                ?: firebaseUser.email?.substringBefore("@")
                                ?: "User"

                            userRepository.createUser(
                                uid = firebaseUser.uid,
                                email = firebaseUser.email ?: email.trim(),
                                displayName = displayName,
                                onSuccess = {
                                    onSuccess()
                                },
                                onError = { error ->
                                    onError(
                                        "Signed in, but unable to create your user profile. $error"
                                    )
                                }
                            )
                        }
                    },
                    onError = { error ->
                        onError(error)
                    }
                )
            }
            .addOnFailureListener { exception ->
                onError(exception.localizedMessage ?: "Unable to sign in.")
            }
    }

    // SIGN OUT
    fun signOut() {
        auth.signOut()
    }

    // GET CURRENT AUTHENTICATED USER
    fun getCurrentUser(): FirebaseUser? {
        return auth.currentUser
    }

    // CHECK WHETHER A USER IS SIGNED IN
    fun isLoggedIn(): Boolean {
        return auth.currentUser != null
    }
}
