package com.example.frontend.data

import android.util.Log
import com.example.frontend.components.DEFAULT_LIVESTREAM_URL
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration

/**
 * Resolves the active livestream URL from Firestore in real time so that
 * ephemeral Cloudflare Quick Tunnel (`*.trycloudflare.com`) restarts do not
 * require rebuilding the app.
 *
 * Resolution priority:
 * 1. `terrariums/{terrariumId}` field `livestream_url` (or `streamUrl` / `stream_url`)
 * 2. `settings/livestream` field `url` (or `livestream_url` / `streamUrl`)
 * 3. [DEFAULT_LIVESTREAM_URL] fallback
 */
class LivestreamRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance()
) {

    fun listenToStreamUrl(
        terrariumId: String,
        onUpdate: (String) -> Unit,
        onError: (Exception) -> Unit = {}
    ): ListenerRegistration {
        var terrariumUrl: String? = null
        var globalUrl: String? = null
        var lastEmitted: String? = null

        fun emitResolved() {
            val resolved = terrariumUrl?.takeIf { it.isNotBlank() }
                ?: globalUrl?.takeIf { it.isNotBlank() }
                ?: DEFAULT_LIVESTREAM_URL
            if (resolved != lastEmitted) {
                lastEmitted = resolved
                onUpdate(resolved)
            }
        }

        val globalListener = firestore
            .collection(SETTINGS_COLLECTION)
            .document(LIVESTREAM_DOCUMENT)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w(TAG, "Failed listening to $SETTINGS_COLLECTION/$LIVESTREAM_DOCUMENT", error)
                    onError(error)
                    emitResolved()
                    return@addSnapshotListener
                }
                globalUrl = extractUrl(snapshot)
                emitResolved()
            }

        val terrariumListener: ListenerRegistration? =
            if (terrariumId.isNotBlank()) {
                firestore
                    .collection(TERRARIUMS_COLLECTION)
                    .document(terrariumId)
                    .addSnapshotListener { snapshot, error ->
                        if (error != null) {
                            Log.w(TAG, "Failed listening to terrarium livestream URL", error)
                            emitResolved()
                            return@addSnapshotListener
                        }
                        terrariumUrl = extractUrl(snapshot)
                        emitResolved()
                    }
            } else {
                null
            }

        return ListenerRegistration {
            globalListener.remove()
            terrariumListener?.remove()
        }
    }

    private fun extractUrl(snapshot: DocumentSnapshot?): String? {
        if (snapshot == null || !snapshot.exists()) return null
        for (field in URL_FIELDS) {
            val value = snapshot.getString(field)?.trim()
            if (!value.isNullOrBlank()) {
                return value
            }
        }
        return null
    }

    companion object {
        private const val TAG = "LivestreamRepository"
        private const val SETTINGS_COLLECTION = "settings"
        private const val LIVESTREAM_DOCUMENT = "livestream"
        private const val TERRARIUMS_COLLECTION = "terrariums"
        private val URL_FIELDS = listOf("livestream_url", "streamUrl", "stream_url", "url")
    }
}
