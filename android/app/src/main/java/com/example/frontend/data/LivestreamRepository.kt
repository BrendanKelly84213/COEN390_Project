package com.example.frontend.data

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import java.net.URI

data class CameraSlotAssignment(
    val slot: Int,
    val terrariumId: String,
    val streamPath: String
)

data class ControllerCameraState(
    val deviceId: String = "",
    val baseUrl: String = "",
    val slots: Map<Int, CameraSlotAssignment> = emptyMap()
) {
    fun assignmentForTerrarium(terrariumId: String): CameraSlotAssignment? =
        slots.values.firstOrNull { it.terrariumId == terrariumId }

    fun hlsUrlForTerrarium(terrariumId: String): String? {
        val assignment = assignmentForTerrarium(terrariumId) ?: return null
        return LivestreamRepository.buildHlsUrl(baseUrl, assignment.streamPath)
            .takeIf { it.isNotBlank() }
    }
}

private val VALID_STREAM_PATH_REGEX = Regex("^[a-zA-Z0-9_-]{1,64}$")
private val SAFE_DEVICE_ID_REGEX = Regex("[^a-z0-9_-]")

class LivestreamRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val auth: FirebaseAuth = FirebaseAuth.getInstance()
) {
    // Shared DigitalOcean tunnel base URL (1 small doc; overridden per device if devices/{id}.livestream_base_url is set).
    private val livestreamRef =
        firestore.collection("settings").document("livestream")

    private val devicesCollection = firestore.collection("devices")
    private val terrariumsCollection = firestore.collection("terrariums")

    companion object {
        const val MAX_CAMERAS_PER_CONTROLLER = 2

        fun defaultStreamPath(deviceId: String, slot: Int): String {
            val cleanDevice = deviceId.trim().lowercase().replace(SAFE_DEVICE_ID_REGEX, "")
            val safeSlot = slot.coerceIn(1, MAX_CAMERAS_PER_CONTROLLER)
            return if (cleanDevice.isBlank()) "cam$safeSlot" else "cam_${cleanDevice}_$safeSlot"
        }

        fun normalizeStreamPath(raw: String): String {
            var cleaned = raw.trim()
                .removePrefix("/")
                .removeSuffix("/")
            if (cleaned.endsWith("/index.m3u8", ignoreCase = true)) {
                cleaned = cleaned.dropLast("/index.m3u8".length).trimEnd('/')
            }
            return cleaned
        }

        fun isValidStreamPath(raw: String): Boolean {
            val normalized = normalizeStreamPath(raw)
            return VALID_STREAM_PATH_REGEX.matches(normalized)
        }

        fun extractBaseUrl(rawUrl: String?): String {
            val trimmed = rawUrl?.trim().orEmpty()
            if (trimmed.isBlank()) return ""
            return try {
                val uri = URI(trimmed)
                val scheme = uri.scheme?.lowercase() ?: return ""
                val host = uri.host ?: return ""
                if (scheme != "http" && scheme != "https") return ""
                if (uri.port != -1) "$scheme://$host:${uri.port}" else "$scheme://$host"
            } catch (_: Exception) {
                ""
            }
        }

        fun buildHlsUrl(baseUrl: String, streamPath: String): String {
            val cleanBase = extractBaseUrl(baseUrl)
            val cleanPath = normalizeStreamPath(streamPath)
            if (cleanBase.isBlank() || cleanPath.isBlank()) return ""
            return "$cleanBase/$cleanPath/index.m3u8"
        }
    }

    private fun currentUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("You must be signed in to manage livestreams.")
    }

    private fun resolveServerBaseUrl(snapshot: DocumentSnapshot?): String {
        if (snapshot == null || !snapshot.exists()) return ""
        return extractBaseUrl(snapshot.getString("base_url"))
            .ifBlank { extractBaseUrl(snapshot.getString("hls_url")) }
            .ifBlank { extractBaseUrl(snapshot.getString("url")) }
    }

    private fun parseCameraSlots(deviceSnapshot: DocumentSnapshot?): Map<Int, CameraSlotAssignment> {
        if (deviceSnapshot == null || !deviceSnapshot.exists()) return emptyMap()
        val rawMap = deviceSnapshot.get("camera_assignments") as? Map<*, *> ?: return emptyMap()
        val result = linkedMapOf<Int, CameraSlotAssignment>()
        for (slot in 1..MAX_CAMERAS_PER_CONTROLLER) {
            val entry = rawMap[slot.toString()] as? Map<*, *> ?: continue
            val terrariumId = (entry["terrariumId"] as? String).orEmpty().trim()
            val streamPath = normalizeStreamPath((entry["streamPath"] as? String).orEmpty())
            if (terrariumId.isNotBlank() && streamPath.isNotBlank()) {
                result[slot] = CameraSlotAssignment(
                    slot = slot,
                    terrariumId = terrariumId,
                    streamPath = streamPath
                )
            }
        }
        return result
    }

    /**
     * Listens only to the single `settings/livestream` document for the active server base URL.
     * Combined with each user's already-scoped `terrariums` listener, this scales cleanly to
     * thousands of terrariums with zero global assignment reads.
     */
    fun listenToServerBaseUrl(
        onUpdate: (String) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration {
        return livestreamRef.addSnapshotListener { snapshot, exception ->
            if (exception != null) {
                onError(exception)
                return@addSnapshotListener
            }
            onUpdate(resolveServerBaseUrl(snapshot))
        }
    }

    /**
     * Listens only to `settings/livestream` and the paired controller's `devices/{deviceId}` doc
     * to observe its 0–2 camera slots and live resolved stream base URL.
     */
    fun listenToControllerCameras(
        deviceId: String,
        onUpdate: (ControllerCameraState) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration {
        val cleanDeviceId = deviceId.trim().lowercase()
        var serverBaseUrl = ""
        var deviceBaseUrl = ""
        var latestSlots: Map<Int, CameraSlotAssignment> = emptyMap()

        fun emitState() {
            val effectiveBaseUrl = deviceBaseUrl.ifBlank { serverBaseUrl }
            onUpdate(
                ControllerCameraState(
                    deviceId = cleanDeviceId,
                    baseUrl = effectiveBaseUrl,
                    slots = latestSlots
                )
            )
        }

        val serverListener = livestreamRef.addSnapshotListener { snapshot, exception ->
            if (exception != null) {
                onError(exception)
                return@addSnapshotListener
            }
            serverBaseUrl = resolveServerBaseUrl(snapshot)
            emitState()
        }

        val deviceListener = if (cleanDeviceId.isNotBlank()) {
            devicesCollection.document(cleanDeviceId)
                .addSnapshotListener { snapshot, exception ->
                    if (exception != null) {
                        onError(exception)
                        return@addSnapshotListener
                    }
                    deviceBaseUrl = extractBaseUrl(snapshot?.getString("livestream_base_url"))
                    latestSlots = parseCameraSlots(snapshot)
                    emitState()
                }
        } else {
            emitState()
            null
        }

        return ListenerRegistration {
            serverListener.remove()
            deviceListener?.remove()
        }
    }

    /**
     * Atomically assigns camera slot [slot] (1 or 2) on the terrarium's paired Raspberry Pi
     * controller to [terrariumId], enforcing 0–2 cameras per Pi and 0–1 camera per terrarium.
     */
    fun assignCameraToTerrarium(
        terrariumId: String,
        slot: Int,
        customStreamPath: String? = null,
        onSuccess: () -> Unit,
        onError: (Exception) -> Unit
    ) {
        if (terrariumId.isBlank()) {
            onError(IllegalArgumentException("Terrarium ID is missing."))
            return
        }
        if (slot !in 1..MAX_CAMERAS_PER_CONTROLLER) {
            onError(
                IllegalArgumentException(
                    "Camera slot must be between 1 and $MAX_CAMERAS_PER_CONTROLLER."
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

        val terrariumRef = terrariumsCollection.document(terrariumId)

        firestore.runTransaction { transaction ->
            val terrariumSnapshot = transaction.get(terrariumRef)
            val serverSnapshot = transaction.get(livestreamRef)

            if (!terrariumSnapshot.exists()) {
                throw IllegalStateException("The selected terrarium does not exist.")
            }
            if (terrariumSnapshot.getString("userId") != uid) {
                throw IllegalStateException("You do not have permission to update this terrarium.")
            }

            val deviceId = (terrariumSnapshot.getString("device_id")
                ?: terrariumSnapshot.getString("deviceId")
                ?: "").trim().lowercase()
            if (deviceId.isBlank()) {
                throw IllegalStateException(
                    "Link this terrarium to a Raspberry Pi controller in Setup before assigning a camera."
                )
            }

            val deviceRef = devicesCollection.document(deviceId)
            val deviceSnapshot = transaction.get(deviceRef)
            if (!deviceSnapshot.exists()) {
                throw IllegalStateException("The paired Raspberry Pi controller was not found.")
            }

            val deviceOwner = deviceSnapshot.getString("owner_uid").orEmpty()
            if (deviceOwner.isNotBlank() && deviceOwner != uid) {
                throw IllegalStateException("This controller does not belong to your account.")
            }

            val resolvedPath = if (customStreamPath.isNullOrBlank()) {
                defaultStreamPath(deviceId, slot)
            } else {
                normalizeStreamPath(customStreamPath)
            }
            if (!isValidStreamPath(resolvedPath)) {
                throw IllegalArgumentException(
                    "Stream path must be 1–64 characters using only letters, numbers, hyphens, or underscores."
                )
            }

            val currentSlots = parseCameraSlots(deviceSnapshot)
            val existingInTargetSlot = currentSlots[slot]
            val existingOwnerSnapshot =
                if (existingInTargetSlot != null && existingInTargetSlot.terrariumId != terrariumId) {
                    transaction.get(terrariumsCollection.document(existingInTargetSlot.terrariumId))
                } else {
                    null
                }

            val existingOwnerStillLinked = existingOwnerSnapshot != null &&
                existingOwnerSnapshot.exists() &&
                ((existingOwnerSnapshot.getString("device_id")
                    ?: existingOwnerSnapshot.getString("deviceId")
                    ?: "").trim().lowercase() == deviceId)

            if (existingOwnerStillLinked) {
                throw IllegalStateException(
                    "Camera $slot on this controller is already assigned to another terrarium. Disable it there or choose the other camera slot."
                )
            }

            // Ensure the other camera slot on this same controller isn't already using the exact same streamPath.
            currentSlots.forEach { (otherSlot, assignment) ->
                if (otherSlot != slot &&
                    assignment.terrariumId != terrariumId &&
                    assignment.streamPath.equals(resolvedPath, ignoreCase = true)
                ) {
                    throw IllegalStateException(
                        "Stream path '/$resolvedPath' is already used by Camera $otherSlot on this controller."
                    )
                }
            }

            val effectiveBaseUrl = extractBaseUrl(deviceSnapshot.getString("livestream_base_url"))
                .ifBlank { resolveServerBaseUrl(serverSnapshot) }
            val hlsUrl = buildHlsUrl(effectiveBaseUrl, resolvedPath)

            // Build atomic controller updates: remove any prior slot owned by this terrarium (0–1 per terrarium),
            // and assign the requested slot (0–2 per Pi).
            val deviceUpdates = mutableMapOf<String, Any>(
                "camera_assignments.$slot" to mapOf(
                    "terrariumId" to terrariumId,
                    "streamPath" to resolvedPath,
                    "updated_at" to FieldValue.serverTimestamp()
                ),
                "updated_at" to FieldValue.serverTimestamp()
            )
            currentSlots.forEach { (otherSlot, assignment) ->
                if (otherSlot != slot && assignment.terrariumId == terrariumId) {
                    deviceUpdates["camera_assignments.$otherSlot"] = FieldValue.delete()
                }
            }

            val terrariumUpdates = mutableMapOf<String, Any>(
                "livestream_path" to resolvedPath,
                "livestream_camera_slot" to slot,
                "livestream_updated_at" to FieldValue.serverTimestamp()
            )
            if (hlsUrl.isNotBlank()) {
                terrariumUpdates["livestream_url"] = hlsUrl
            }

            transaction.update(deviceRef, deviceUpdates)
            transaction.update(terrariumRef, terrariumUpdates)
            null
        }.addOnSuccessListener {
            onSuccess()
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }

    /**
     * Atomically detaches any camera assigned to [terrariumId] from both the terrarium
     * and its paired Raspberry Pi controller.
     */
    fun removeCameraFromTerrarium(
        terrariumId: String,
        onSuccess: () -> Unit,
        onError: (Exception) -> Unit
    ) {
        if (terrariumId.isBlank()) {
            onError(IllegalArgumentException("Terrarium ID is missing."))
            return
        }

        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return
        }

        val terrariumRef = terrariumsCollection.document(terrariumId)

        firestore.runTransaction { transaction ->
            val terrariumSnapshot = transaction.get(terrariumRef)
            if (!terrariumSnapshot.exists()) {
                throw IllegalStateException("The selected terrarium does not exist.")
            }
            if (terrariumSnapshot.getString("userId") != uid) {
                throw IllegalStateException("You do not have permission to update this terrarium.")
            }

            val deviceId = (terrariumSnapshot.getString("device_id")
                ?: terrariumSnapshot.getString("deviceId")
                ?: "").trim().lowercase()
            val deviceRef = if (deviceId.isNotBlank()) devicesCollection.document(deviceId) else null
            val deviceSnapshot = deviceRef?.let { transaction.get(it) }

            if (deviceRef != null && deviceSnapshot != null && deviceSnapshot.exists()) {
                val slots = parseCameraSlots(deviceSnapshot)
                val deviceUpdates = mutableMapOf<String, Any>()
                slots.forEach { (slot, assignment) ->
                    if (assignment.terrariumId == terrariumId) {
                        deviceUpdates["camera_assignments.$slot"] = FieldValue.delete()
                    }
                }
                if (deviceUpdates.isNotEmpty()) {
                    deviceUpdates["updated_at"] = FieldValue.serverTimestamp()
                    transaction.update(deviceRef, deviceUpdates)
                }
            }

            transaction.update(
                terrariumRef,
                mapOf(
                    "livestream_url" to FieldValue.delete(),
                    "livestream_path" to FieldValue.delete(),
                    "livestream_camera_slot" to FieldValue.delete(),
                    "livestream_updated_at" to FieldValue.delete()
                )
            )
            null
        }.addOnSuccessListener {
            onSuccess()
        }.addOnFailureListener { exception ->
            onError(exception)
        }
    }
}
