package com.example.frontend.data

import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration

data class QrPairingPayload(
    val deviceId: String,
    val claimCode: String
)

data class PairedController(
    val deviceId: String,
    val claimCode: String,
    val hostname: String = "",
    val status: String = "unclaimed",
    val ownerUid: String = "",
    val maxTerrariums: Int = DEFAULT_MAX_TERRARIUMS,
    val terrariumIds: List<String> = emptyList(),
    val lastSeenMillis: Long? = null
) {
    val displayName: String
        get() = hostname.ifBlank { "Terrarium Controller" }

    val isClaimed: Boolean
        get() = status.equals("claimed", ignoreCase = true)

    fun isOnline(nowMillis: Long = System.currentTimeMillis()): Boolean {
        val lastSeen = lastSeenMillis ?: return false
        return (nowMillis - lastSeen) in 0L..ONLINE_WINDOW_MS
    }

    companion object {
        const val DEFAULT_MAX_TERRARIUMS = 2
        const val ONLINE_WINDOW_MS = 3L * 60L * 1000L
    }
}

class ControllerRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val auth: FirebaseAuth = FirebaseAuth.getInstance()
) {

    private val devicesCollection = firestore.collection(DEVICES_COLLECTION)
    private val terrariumsCollection = firestore.collection(TERRARIUMS_COLLECTION)

    private fun currentUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("You must be signed in to manage controllers.")
    }

    // ---------------------------------------------------------
    // LISTEN TO USER'S PAIRED CONTROLLERS
    // ---------------------------------------------------------

    fun listenToPairedControllers(
        onUpdate: (List<PairedController>) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration {
        val uid = auth.currentUser?.uid

        if (uid.isNullOrBlank()) {
            onUpdate(emptyList())
            return firestore.collection("_empty_listener")
                .addSnapshotListener { _, _ -> }
        }

        return devicesCollection
            .whereEqualTo("owner_uid", uid)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.e(TAG, "Failed to listen to paired controllers", error)
                    onError(error)
                    return@addSnapshotListener
                }

                val controllers = snapshot?.documents.orEmpty()
                    .map { toPairedController(it) }
                    .sortedBy { it.displayName.lowercase() }

                onUpdate(controllers)
            }
    }

    // ---------------------------------------------------------
    // LOOK UP CONTROLLER BY QR PAYLOAD
    // ---------------------------------------------------------

    fun lookupControllerByQr(
        rawQrPayload: String,
        onSuccess: (PairedController) -> Unit,
        onError: (Exception) -> Unit
    ) {
        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return
        }

        val parsed = parseQrPayload(rawQrPayload).getOrElse { parseError ->
            onError(IllegalArgumentException(parseError.message ?: "Invalid QR code."))
            return
        }

        devicesCollection.document(parsed.deviceId)
            .get()
            .addOnSuccessListener { snapshot ->
                if (!snapshot.exists()) {
                    onError(
                        IllegalStateException(
                            "Controller not found. Make sure your controller is powered on and connected to the internet."
                        )
                    )
                    return@addOnSuccessListener
                }

                val controller = toPairedController(snapshot)
                val storedCode = normalizeClaimCode(controller.claimCode)

                if (storedCode.isBlank() || storedCode != parsed.claimCode) {
                    onError(
                        IllegalArgumentException(
                            "QR code does not match this controller's claim code."
                        )
                    )
                    return@addOnSuccessListener
                }

                if (controller.isClaimed && controller.ownerUid.isNotBlank() && controller.ownerUid != uid) {
                    onError(
                        IllegalStateException(
                            "This controller is already paired to another account."
                        )
                    )
                    return@addOnSuccessListener
                }

                onSuccess(controller)
            }
            .addOnFailureListener { error ->
                Log.e(TAG, "Failed to look up controller ${parsed.deviceId}", error)
                onError(error)
            }
    }

    // ---------------------------------------------------------
    // LOOK UP CONTROLLER BY MANUAL CLAIM CODE
    // ---------------------------------------------------------

    fun lookupControllerByClaimCode(
        rawClaimCode: String,
        onSuccess: (PairedController) -> Unit,
        onError: (Exception) -> Unit
    ) {
        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return
        }

        val normalizedCode = normalizeClaimCode(rawClaimCode)
        if (normalizedCode.isBlank()) {
            onError(IllegalArgumentException("Please enter a valid claim code (e.g. A7K9-2P3Q)."))
            return
        }

        devicesCollection
            .whereEqualTo("claim_code", normalizedCode)
            .limit(1)
            .get()
            .addOnSuccessListener { querySnapshot ->
                val snapshot = querySnapshot.documents.firstOrNull()
                if (snapshot == null || !snapshot.exists()) {
                    onError(
                        IllegalStateException(
                            "No controller found with claim code \"$normalizedCode\". " +
                                    "Make sure your controller is powered on and connected to the internet."
                        )
                    )
                    return@addOnSuccessListener
                }

                val controller = toPairedController(snapshot)
                if (controller.isClaimed && controller.ownerUid.isNotBlank() && controller.ownerUid != uid) {
                    onError(
                        IllegalStateException(
                            "This controller is already paired to another account."
                        )
                    )
                    return@addOnSuccessListener
                }

                onSuccess(controller)
            }
            .addOnFailureListener { error ->
                Log.e(TAG, "Failed to look up controller by claim code", error)
                onError(error)
            }
    }

    // ---------------------------------------------------------
    // CLAIM CONTROLLER AND LINK TERRARIUMS
    // ---------------------------------------------------------

    fun claimAndLinkController(
        deviceId: String,
        expectedClaimCode: String,
        selectedTerrariumIds: List<String>,
        onSuccess: () -> Unit,
        onError: (Exception) -> Unit
    ) {
        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return
        }

        val cleanDeviceId = deviceId.trim().lowercase()
        val normalizedExpectedCode = normalizeClaimCode(expectedClaimCode)
        val cleanSelectedIds = selectedTerrariumIds
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        val deviceRef = devicesCollection.document(cleanDeviceId)

        val deviceTask = deviceRef.get()
        val userTerrariumsTask = terrariumsCollection
            .whereEqualTo("userId", uid)
            .get()

        Tasks.whenAllSuccess<Any>(deviceTask, userTerrariumsTask)
            .addOnSuccessListener {
                val deviceSnap = deviceTask.result
                val userTerrariumsSnap = userTerrariumsTask.result

                if (deviceSnap == null || !deviceSnap.exists()) {
                    onError(IllegalStateException("Controller no longer exists in Firestore."))
                    return@addOnSuccessListener
                }

                val controller = toPairedController(deviceSnap)
                val storedCode = normalizeClaimCode(controller.claimCode)

                if (normalizedExpectedCode.isNotBlank() && storedCode != normalizedExpectedCode) {
                    onError(IllegalArgumentException("Claim code mismatch for this controller."))
                    return@addOnSuccessListener
                }

                if (controller.isClaimed && controller.ownerUid.isNotBlank() && controller.ownerUid != uid) {
                    onError(IllegalStateException("This controller is already paired to another account."))
                    return@addOnSuccessListener
                }

                val maxAllowed = controller.maxTerrariums.coerceAtLeast(1)
                if (cleanSelectedIds.size > maxAllowed) {
                    onError(
                        IllegalArgumentException(
                            "This controller supports at most $maxAllowed terrariums."
                        )
                    )
                    return@addOnSuccessListener
                }

                val userTerrariumsById = userTerrariumsSnap?.documents.orEmpty()
                    .associateBy { it.id }

                val invalidSelection = cleanSelectedIds.firstOrNull { it !in userTerrariumsById }
                if (invalidSelection != null) {
                    onError(
                        IllegalStateException(
                            "One or more selected terrariums could not be found or are not owned by your account."
                        )
                    )
                    return@addOnSuccessListener
                }

                val selectedSet = cleanSelectedIds.toSet()
                val previouslyLinkedToThisDevice = userTerrariumsById.values
                    .filter { doc ->
                        val docDeviceId = (doc.getString("device_id") ?: doc.getString("deviceId") ?: "")
                            .trim()
                            .lowercase()
                        docDeviceId == cleanDeviceId || doc.id in controller.terrariumIds
                    }
                    .map { it.id }
                    .toSet()

                val toUnlink = previouslyLinkedToThisDevice - selectedSet

                val batch = firestore.batch()

                // 1. Update devices/{device_id}
                val deviceUpdate = hashMapOf<String, Any>(
                    "status" to "claimed",
                    "owner_uid" to uid,
                    "terrarium_ids" to cleanSelectedIds,
                    "updated_at" to FieldValue.serverTimestamp()
                )
                if (!controller.isClaimed) {
                    deviceUpdate["paired_at"] = FieldValue.serverTimestamp()
                }
                batch.update(deviceRef, deviceUpdate)

                // 2. Link selected terrariums and detach them from any previous controller
                val removalsByOldDevice = mutableMapOf<String, MutableList<String>>()
                cleanSelectedIds.forEach { tid ->
                    val terrariumDoc = userTerrariumsById[tid] ?: return@forEach
                    val oldDeviceId = (terrariumDoc.getString("device_id")
                        ?: terrariumDoc.getString("deviceId")
                        ?: "")
                        .trim()
                        .lowercase()

                    if (oldDeviceId.isNotBlank() && oldDeviceId != cleanDeviceId) {
                        removalsByOldDevice.getOrPut(oldDeviceId) { mutableListOf() }.add(tid)
                    }

                    batch.update(
                        terrariumDoc.reference,
                        mapOf("device_id" to cleanDeviceId)
                    )
                }

                removalsByOldDevice.forEach { (oldDeviceId, removedTids) ->
                    batch.update(
                        devicesCollection.document(oldDeviceId),
                        mapOf(
                            "terrarium_ids" to FieldValue.arrayRemove(*removedTids.toTypedArray()),
                            "updated_at" to FieldValue.serverTimestamp()
                        )
                    )
                }

                // 3. Unlink deselected terrariums
                toUnlink.forEach { tid ->
                    val terrariumDoc = userTerrariumsById[tid] ?: return@forEach
                    batch.update(
                        terrariumDoc.reference,
                        mapOf("device_id" to FieldValue.delete())
                    )
                }

                batch.commit()
                    .addOnSuccessListener {
                        Log.d(
                            TAG,
                            "Paired controller $cleanDeviceId with terrariums $cleanSelectedIds"
                        )
                        onSuccess()
                    }
                    .addOnFailureListener { error ->
                        Log.e(TAG, "Failed to pair controller $cleanDeviceId", error)
                        onError(error)
                    }
            }
            .addOnFailureListener { error ->
                Log.e(TAG, "Failed to prepare pairing for $cleanDeviceId", error)
                onError(error)
            }
    }

    // ---------------------------------------------------------
    // UNPAIR CONTROLLER
    // ---------------------------------------------------------

    fun unpairController(
        deviceId: String,
        onSuccess: () -> Unit,
        onError: (Exception) -> Unit
    ) {
        val uid = try {
            currentUserId()
        } catch (e: Exception) {
            onError(e)
            return
        }

        val cleanDeviceId = deviceId.trim().lowercase()
        val deviceRef = devicesCollection.document(cleanDeviceId)

        val deviceTask = deviceRef.get()
        val userTerrariumsTask = terrariumsCollection
            .whereEqualTo("userId", uid)
            .get()

        Tasks.whenAllSuccess<Any>(deviceTask, userTerrariumsTask)
            .addOnSuccessListener {
                val deviceSnap = deviceTask.result
                val userTerrariumsSnap = userTerrariumsTask.result

                if (deviceSnap == null || !deviceSnap.exists()) {
                    onError(IllegalStateException("Controller not found."))
                    return@addOnSuccessListener
                }

                val controller = toPairedController(deviceSnap)
                if (controller.ownerUid.isNotBlank() && controller.ownerUid != uid) {
                    onError(IllegalStateException("You do not have permission to unpair this controller."))
                    return@addOnSuccessListener
                }

                val batch = firestore.batch()

                batch.update(
                    deviceRef,
                    mapOf(
                        "status" to "unclaimed",
                        "owner_uid" to FieldValue.delete(),
                        "terrarium_ids" to emptyList<String>(),
                        "updated_at" to FieldValue.serverTimestamp()
                    )
                )

                userTerrariumsSnap?.documents.orEmpty().forEach { doc ->
                    val docDeviceId = (doc.getString("device_id") ?: doc.getString("deviceId") ?: "")
                        .trim()
                        .lowercase()
                    if (docDeviceId == cleanDeviceId || doc.id in controller.terrariumIds) {
                        batch.update(
                            doc.reference,
                            mapOf("device_id" to FieldValue.delete())
                        )
                    }
                }

                batch.commit()
                    .addOnSuccessListener {
                        Log.d(TAG, "Unpaired controller $cleanDeviceId")
                        onSuccess()
                    }
                    .addOnFailureListener { error ->
                        Log.e(TAG, "Failed to unpair controller $cleanDeviceId", error)
                        onError(error)
                    }
            }
            .addOnFailureListener { error ->
                Log.e(TAG, "Failed to prepare unpair for $cleanDeviceId", error)
                onError(error)
            }
    }

    // ---------------------------------------------------------
    // DOCUMENT MAPPING
    // ---------------------------------------------------------

    private fun toPairedController(doc: DocumentSnapshot): PairedController {
        val rawIds = (doc.get("terrarium_ids") ?: doc.get("terrariumIds")) as? List<*>
        val terrariumIds = rawIds.orEmpty()
            .mapNotNull { it?.toString()?.trim() }
            .filter { it.isNotEmpty() }

        val maxTerrariums = (doc.getLong("max_terrariums")?.toInt()
            ?: PairedController.DEFAULT_MAX_TERRARIUMS)
            .coerceAtLeast(1)

        return PairedController(
            deviceId = (doc.getString("device_id") ?: doc.id).trim().lowercase(),
            claimCode = (doc.getString("claim_code") ?: "").trim().uppercase(),
            hostname = (doc.getString("hostname") ?: "").trim(),
            status = (doc.getString("status") ?: "unclaimed").trim().lowercase(),
            ownerUid = (doc.getString("owner_uid") ?: "").trim(),
            maxTerrariums = maxTerrariums,
            terrariumIds = terrariumIds,
            lastSeenMillis = doc.getTimestamp("last_seen")?.toDate()?.time
        )
    }

    companion object {
        private const val TAG = "ControllerRepository"
        private const val DEVICES_COLLECTION = "devices"
        private const val TERRARIUMS_COLLECTION = "terrariums"

        /**
         * Normalizes a human-entered claim code.
         * Standard 8-character codes are formatted as XXXX-XXXX (e.g. "a7k92p3q" -> "A7K9-2P3Q").
         */
        fun normalizeClaimCode(raw: String): String {
            val trimmed = raw.trim().uppercase()
            if (trimmed.isEmpty()) return ""

            val compact = trimmed.replace("-", "").replace(" ", "")
            return if (compact.length == 8 && compact.all { it.isLetterOrDigit() }) {
                "${compact.substring(0, 4)}-${compact.substring(4)}"
            } else {
                trimmed
            }
        }

        /**
         * Parses the compact JSON QR payload generated by `backend/app/device.py`:
         * `{"claim_code":"XXXX-XXXX","device_id":"100000008a3f2c11"}`
         */
        fun parseQrPayload(raw: String): Result<QrPairingPayload> {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
                return Result.failure(
                    IllegalArgumentException(
                        "Unrecognized QR code. Please scan the pairing QR code provided with your controller."
                    )
                )
            }

            val fields = parseFlatJsonStringObject(trimmed)
                ?: return Result.failure(
                    IllegalArgumentException(
                        "Unrecognized QR code format. Please scan the pairing QR code provided with your controller."
                    )
                )

            val deviceId = (fields["device_id"] ?: fields["deviceId"] ?: "")
                .trim()
                .lowercase()
            val claimCode = normalizeClaimCode(
                fields["claim_code"] ?: fields["claimCode"] ?: ""
            )

            if (deviceId.isBlank() || claimCode.isBlank()) {
                return Result.failure(
                    IllegalArgumentException(
                        "QR code is missing device_id or claim_code."
                    )
                )
            }

            return Result.success(
                QrPairingPayload(
                    deviceId = deviceId,
                    claimCode = claimCode
                )
            )
        }

        private fun parseFlatJsonStringObject(json: String): Map<String, String>? {
            val result = mutableMapOf<String, String>()
            var index = 0
            val length = json.length

            fun skipWhitespace() {
                while (index < length && json[index].isWhitespace()) {
                    index++
                }
            }

            fun readQuotedString(): String? {
                if (index >= length || json[index] != '"') return null
                index++ // skip opening quote
                val sb = StringBuilder()
                while (index < length) {
                    val ch = json[index++]
                    when (ch) {
                        '"' -> return sb.toString()
                        '\\' -> {
                            if (index >= length) return null
                            when (val escaped = json[index++]) {
                                '"', '\\', '/' -> sb.append(escaped)
                                'b' -> sb.append('\b')
                                'f' -> sb.append('\u000C')
                                'n' -> sb.append('\n')
                                'r' -> sb.append('\r')
                                't' -> sb.append('\t')
                                'u' -> {
                                    if (index + 4 > length) return null
                                    val hex = json.substring(index, index + 4)
                                    val codePoint = hex.toIntOrNull(16) ?: return null
                                    sb.append(codePoint.toChar())
                                    index += 4
                                }
                                else -> return null
                            }
                        }
                        else -> sb.append(ch)
                    }
                }
                return null
            }

            skipWhitespace()
            if (index >= length || json[index] != '{') return null
            index++
            skipWhitespace()

            if (index < length && json[index] == '}') {
                index++
                skipWhitespace()
                return if (index == length) result else null
            }

            while (index < length) {
                skipWhitespace()
                val key = readQuotedString() ?: return null
                skipWhitespace()
                if (index >= length || json[index] != ':') return null
                index++
                skipWhitespace()
                val value = readQuotedString() ?: return null
                result[key] = value
                skipWhitespace()
                if (index >= length) return null
                when (json[index]) {
                    ',' -> index++
                    '}' -> {
                        index++
                        skipWhitespace()
                        return if (index == length) result else null
                    }
                    else -> return null
                }
            }
            return null
        }
    }
}
