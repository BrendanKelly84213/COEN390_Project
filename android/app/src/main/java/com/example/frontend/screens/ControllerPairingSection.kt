package com.example.frontend.screens

import android.util.Log
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.frontend.data.ControllerRepository
import com.example.frontend.data.PairedController
import com.example.frontend.data.Terrarium
import com.example.frontend.ui.theme.LocalAppColors
import com.google.android.gms.common.moduleinstall.InstallStatusListener
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.android.gms.common.moduleinstall.ModuleInstallStatusUpdate
import com.google.android.gms.common.moduleinstall.ModuleInstallStatusUpdate.InstallState.STATE_CANCELED
import com.google.android.gms.common.moduleinstall.ModuleInstallStatusUpdate.InstallState.STATE_COMPLETED
import com.google.android.gms.common.moduleinstall.ModuleInstallStatusUpdate.InstallState.STATE_DOWNLOADING
import com.google.android.gms.common.moduleinstall.ModuleInstallStatusUpdate.InstallState.STATE_FAILED
import com.google.android.gms.common.moduleinstall.ModuleInstallStatusUpdate.InstallState.STATE_INSTALLING
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

@Composable
fun ControllerPairingSection(
    controllers: List<PairedController>,
    terrariums: List<Terrarium>,
    isLoading: Boolean,
    controllerRepository: ControllerRepository,
    onTerrariumClick: (String) -> Unit = {}
) {
    val context = LocalContext.current

    val scanner = remember(context) {
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .enableAutoZoom()
            .build()
        GmsBarcodeScanning.getClient(context, options)
    }
    val moduleInstallClient = remember(context) { ModuleInstall.getClient(context) }

    var expanded by remember { mutableStateOf(true) }
    var isScanningOrLookingUp by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    var showManualCodeDialog by remember { mutableStateOf(false) }
    var pendingController by remember { mutableStateOf<PairedController?>(null) }
    var pendingIsNewPair by remember { mutableStateOf(false) }
    var controllerToUnpair by remember { mutableStateOf<PairedController?>(null) }
    var isUnpairing by remember { mutableStateOf(false) }
    var activeInstallListener by remember { mutableStateOf<InstallStatusListener?>(null) }

    // Pre-request the Play Services Barcode UI module in the background when entering Setup.
    LaunchedEffect(moduleInstallClient, scanner) {
        moduleInstallClient.areModulesAvailable(scanner)
            .addOnSuccessListener { response ->
                if (!response.areModulesAvailable()) {
                    moduleInstallClient.deferredInstall(scanner)
                }
            }
    }

    DisposableEffect(moduleInstallClient) {
        onDispose {
            activeInstallListener?.let { listener ->
                moduleInstallClient.unregisterListener(listener)
                activeInstallListener = null
            }
        }
    }

    fun launchBarcodeScanner() {
        statusMessage = null
        scanner.startScan()
            .addOnSuccessListener { barcode ->
                val rawValue = barcode.rawValue
                if (rawValue.isNullOrBlank()) {
                    isScanningOrLookingUp = false
                    errorMessage = "Scanned QR code was empty. Please try again."
                    return@addOnSuccessListener
                }

                controllerRepository.lookupControllerByQr(
                    rawQrPayload = rawValue,
                    onSuccess = { controller ->
                        isScanningOrLookingUp = false
                        pendingIsNewPair = !controller.isClaimed
                        pendingController = controller
                    },
                    onError = { error ->
                        isScanningOrLookingUp = false
                        errorMessage = error.message ?: "Unable to verify QR code."
                    }
                )
            }
            .addOnCanceledListener {
                isScanningOrLookingUp = false
            }
            .addOnFailureListener { error ->
                Log.e("ControllerPairing", "QR scanner failed", error)
                isScanningOrLookingUp = false
                errorMessage = (error.localizedMessage
                    ?: "QR scanner unavailable on this device.") +
                        " You can enter the claim code manually instead."
            }
    }

    fun installModuleAndScan() {
        statusMessage = "Downloading Google QR scanner module..."
        val listener = object : InstallStatusListener {
            override fun onInstallStatusUpdated(update: ModuleInstallStatusUpdate) {
                when (update.installState) {
                    STATE_DOWNLOADING -> {
                        val progress = update.progressInfo
                        if (progress != null && progress.totalBytesToDownload > 0L) {
                            val pct = ((progress.bytesDownloaded * 100L) / progress.totalBytesToDownload)
                                .coerceIn(0L, 100L)
                            statusMessage = "Downloading QR scanner module ($pct%)..."
                        } else {
                            statusMessage = "Downloading QR scanner module..."
                        }
                    }

                    STATE_INSTALLING -> {
                        statusMessage = "Installing QR scanner module..."
                    }

                    STATE_COMPLETED -> {
                        moduleInstallClient.unregisterListener(this)
                        activeInstallListener = null
                        launchBarcodeScanner()
                    }

                    STATE_FAILED, STATE_CANCELED -> {
                        moduleInstallClient.unregisterListener(this)
                        activeInstallListener = null
                        isScanningOrLookingUp = false
                        statusMessage = null
                        errorMessage = "Could not download the QR scanner module. " +
                                "Check your internet connection and Google Play Services, or tap Enter Code."
                    }
                }
            }
        }

        activeInstallListener?.let { moduleInstallClient.unregisterListener(it) }
        activeInstallListener = listener

        val request = ModuleInstallRequest.newBuilder()
            .addApi(scanner)
            .setListener(listener)
            .build()

        moduleInstallClient.installModules(request)
            .addOnSuccessListener { response ->
                if (response.areModulesAlreadyInstalled()) {
                    moduleInstallClient.unregisterListener(listener)
                    activeInstallListener = null
                    launchBarcodeScanner()
                }
            }
            .addOnFailureListener { error ->
                Log.e("ControllerPairing", "Module install request failed", error)
                moduleInstallClient.unregisterListener(listener)
                activeInstallListener = null
                isScanningOrLookingUp = false
                statusMessage = null
                errorMessage = (error.localizedMessage
                    ?: "Could not download the QR scanner module.") +
                        " You can enter the claim code manually instead."
            }
    }

    fun startQrScan() {
        if (isScanningOrLookingUp) return
        errorMessage = null
        statusMessage = null
        isScanningOrLookingUp = true

        moduleInstallClient.areModulesAvailable(scanner)
            .addOnSuccessListener { response ->
                if (response.areModulesAvailable()) {
                    launchBarcodeScanner()
                } else {
                    installModuleAndScan()
                }
            }
            .addOnFailureListener {
                // Fall back to starting the scanner directly if availability check fails.
                launchBarcodeScanner()
            }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Paired Controllers",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )

                    Text(
                        text = when {
                            isLoading -> "Loading controllers..."
                            controllers.isEmpty() -> "No controller paired yet"
                            controllers.size == 1 -> "1 controller paired"
                            else -> "${controllers.size} controllers paired"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Text(
                    text = if (expanded) "▲" else "▼",
                    color = MaterialTheme.colorScheme.primary
                )
            }

            if (expanded) {
                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { startQrScan() },
                        enabled = !isScanningOrLookingUp,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = LocalAppColors.current.actionButton,
                            contentColor = Color.White
                        )
                    ) {
                        if (isScanningOrLookingUp) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = Color.White
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.QrCodeScanner,
                                contentDescription = "Scan QR Code",
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Scan QR")
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            errorMessage = null
                            statusMessage = null
                            showManualCodeDialog = true
                        },
                        enabled = !isScanningOrLookingUp,
                        modifier = Modifier.weight(1f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.primary
                        )
                    ) {
                        Text("Enter Code")
                    }
                }

                statusMessage?.let { msg ->
                    Text(
                        text = msg,
                        color = LocalAppColors.current.statusOnText,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                errorMessage?.let { msg ->
                    Text(
                        text = msg,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                when {
                    isLoading -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        }
                    }

                    controllers.isEmpty() -> {
                        Text(
                            text = "Scan the pairing QR code provided with your controller (or enter its XXXX-XXXX claim code) " +
                                    "to pair it and automatically sync up to 2 terrariums.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    else -> {
                        controllers.forEach { controller ->
                            val linkedIds = resolveLinkedTerrariumIds(controller, terrariums)
                            ControllerSetupCard(
                                controller = controller,
                                linkedTerrariumIds = linkedIds,
                                terrariums = terrariums,
                                onManageTerrariumsClick = {
                                    errorMessage = null
                                    statusMessage = null
                                    pendingIsNewPair = false
                                    pendingController = controller
                                },
                                onTerrariumClick = onTerrariumClick,
                                onUnpairClick = {
                                    controllerToUnpair = controller
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    // MANUAL CLAIM CODE DIALOG

    if (showManualCodeDialog) {
        ManualClaimCodeDialog(
            controllerRepository = controllerRepository,
            onDismiss = { showManualCodeDialog = false },
            onControllerFound = { controller ->
                showManualCodeDialog = false
                pendingIsNewPair = !controller.isClaimed
                pendingController = controller
            }
        )
    }

    // PAIR / LINK TERRARIUMS DIALOG

    pendingController?.let { controller ->
        LinkControllerDialog(
            controller = controller,
            isNewPair = pendingIsNewPair,
            terrariums = terrariums,
            controllerRepository = controllerRepository,
            onDismiss = { pendingController = null },
            onSaved = { linkedCount ->
                val name = controller.displayName
                statusMessage = if (pendingIsNewPair) {
                    "Paired \"$name\" with $linkedCount terrarium${if (linkedCount == 1) "" else "s"}."
                } else {
                    "Updated linked terrariums for \"$name\"."
                }
                errorMessage = null
                pendingController = null
            }
        )
    }

    // UNPAIR CONFIRMATION DIALOG

    controllerToUnpair?.let { controller ->
        AlertDialog(
            onDismissRequest = {
                if (!isUnpairing) {
                    controllerToUnpair = null
                }
            },
            title = { Text("Unpair Controller?") },
            text = {
                Text(
                    "Are you sure you want to unpair \"${controller.displayName}\" (${controller.claimCode})? " +
                            "Its linked terrariums will be detached and this controller will stop syncing until paired again."
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !isUnpairing,
                    onClick = {
                        isUnpairing = true
                        controllerRepository.unpairController(
                            deviceId = controller.deviceId,
                            onSuccess = {
                                isUnpairing = false
                                statusMessage = "Unpaired \"${controller.displayName}\"."
                                errorMessage = null
                                controllerToUnpair = null
                            },
                            onError = { error ->
                                isUnpairing = false
                                errorMessage = error.message ?: "Unable to unpair controller."
                                controllerToUnpair = null
                            }
                        )
                    }
                ) {
                    if (isUnpairing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text("Unpair", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isUnpairing,
                    onClick = { controllerToUnpair = null }
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun ControllerSetupCard(
    controller: PairedController,
    linkedTerrariumIds: List<String>,
    terrariums: List<Terrarium>,
    onManageTerrariumsClick: () -> Unit,
    onTerrariumClick: (String) -> Unit,
    onUnpairClick: () -> Unit
) {
    val online = controller.isOnline()
    val terrariumById = remember(terrariums) { terrariums.associateBy { it.id } }
    val onlineColor = LocalAppColors.current.statusOnText
    val offlineColor = MaterialTheme.colorScheme.onSurfaceVariant

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = controller.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(if (online) onlineColor else offlineColor)
                            )
                            Text(
                                text = if (online) "Online" else "Offline",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (online) onlineColor else offlineColor,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }

                    Text(
                        text = "Code: ${controller.claimCode} • ID: ${controller.deviceId}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    controller.lastSeenMillis?.let { lastSeen ->
                        Text(
                            text = formatLastSeen(lastSeen),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                IconButton(onClick = onUnpairClick) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Unpair Controller",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }

            HorizontalDivider()

            Text(
                text = "Linked Terrariums (${linkedTerrariumIds.size}/${controller.maxTerrariums})",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )

            if (linkedTerrariumIds.isEmpty()) {
                Text(
                    text = "No terrariums linked yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    linkedTerrariumIds.forEach { tid ->
                        val terrarium = terrariumById[tid]
                        val label = terrarium?.name ?: "Terrarium ($tid)"
                        Text(
                            text = "• $label",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.clickable(enabled = terrarium != null) {
                                onTerrariumClick(tid)
                            }
                        )
                    }
                }
            }

            OutlinedButton(
                onClick = onManageTerrariumsClick,
                modifier = Modifier.fillMaxWidth(),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.primary
                )
            ) {
                Text("Manage Linked Terrariums")
            }
        }
    }
}

@Composable
private fun ManualClaimCodeDialog(
    controllerRepository: ControllerRepository,
    onDismiss: () -> Unit,
    onControllerFound: (PairedController) -> Unit
) {
    var codeInput by remember { mutableStateOf("") }
    var isLookingUp by remember { mutableStateOf(false) }
    var dialogError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = {
            if (!isLookingUp) onDismiss()
        },
        title = { Text("Enter Claim Code") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Enter the 8-character claim code provided with your controller (for example, A7K9-2P3Q).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = codeInput,
                    onValueChange = { updated ->
                        if (updated.length <= 24) {
                            codeInput = updated.uppercase()
                            dialogError = null
                        }
                    },
                    label = { Text("Claim Code") },
                    placeholder = { Text("XXXX-XXXX") },
                    singleLine = true,
                    enabled = !isLookingUp,
                    modifier = Modifier.fillMaxWidth()
                )

                dialogError?.let { msg ->
                    Text(
                        text = msg,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = codeInput.isNotBlank() && !isLookingUp,
                onClick = {
                    isLookingUp = true
                    dialogError = null
                    controllerRepository.lookupControllerByClaimCode(
                        rawClaimCode = codeInput,
                        onSuccess = { controller ->
                            isLookingUp = false
                            onControllerFound(controller)
                        },
                        onError = { error ->
                            isLookingUp = false
                            dialogError = error.message ?: "Unable to find controller."
                        }
                    )
                }
            ) {
                if (isLookingUp) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    Text("Find Controller", color = MaterialTheme.colorScheme.primary)
                }
            }
        },
        dismissButton = {
            TextButton(
                enabled = !isLookingUp,
                onClick = onDismiss
            ) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun LinkControllerDialog(
    controller: PairedController,
    isNewPair: Boolean,
    terrariums: List<Terrarium>,
    controllerRepository: ControllerRepository,
    onDismiss: () -> Unit,
    onSaved: (Int) -> Unit
) {
    val maxAllowed = controller.maxTerrariums.coerceAtLeast(1)
    val initialSelected = remember(controller.deviceId, terrariums) {
        resolveLinkedTerrariumIds(controller, terrariums)
            .filter { id -> terrariums.any { it.id == id } }
            .take(maxAllowed)
            .toSet()
    }

    var selectedIds by remember(controller.deviceId) { mutableStateOf(initialSelected) }
    var isSaving by remember { mutableStateOf(false) }
    var dialogError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = {
            if (!isSaving) onDismiss()
        },
        title = {
            Text(if (isNewPair) "Pair Controller" else "Link Terrariums")
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "${controller.displayName} (${controller.claimCode})",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold
                )

                Text(
                    text = "Select up to $maxAllowed terrarium${if (maxAllowed == 1) "" else "s"} for this controller to manage.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (terrariums.isEmpty()) {
                    Text(
                        text = "You haven't created any terrariums yet. You can pair this controller now and link terrariums later.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        terrariums.forEach { terrarium ->
                            val isSelected = terrarium.id in selectedIds
                            val isAtLimit = !isSelected && selectedIds.size >= maxAllowed
                            val linkedElsewhere = terrarium.deviceId.isNotBlank() &&
                                    terrarium.deviceId != controller.deviceId

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !isSaving && !isAtLimit) {
                                        dialogError = null
                                        selectedIds = if (isSelected) {
                                            selectedIds - terrarium.id
                                        } else {
                                            selectedIds + terrarium.id
                                        }
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = isSelected,
                                    enabled = !isSaving && !isAtLimit,
                                    onCheckedChange = { checked ->
                                        dialogError = null
                                        selectedIds = if (checked) {
                                            if (selectedIds.size < maxAllowed) {
                                                selectedIds + terrarium.id
                                            } else {
                                                selectedIds
                                            }
                                        } else {
                                            selectedIds - terrarium.id
                                        }
                                    },
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = LocalAppColors.current.actionButton,
                                        checkmarkColor = Color.White
                                    )
                                )

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = terrarium.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (isAtLimit) {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        } else {
                                            Color.Unspecified
                                        }
                                    )
                                    if (linkedElsewhere) {
                                        Text(
                                            text = "Currently linked to another controller (will reassign)",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (selectedIds.size >= maxAllowed) {
                        Text(
                            text = "Limit reached ($maxAllowed/$maxAllowed). Uncheck one to pick another.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                dialogError?.let { msg ->
                    Text(
                        text = msg,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !isSaving,
                onClick = {
                    isSaving = true
                    dialogError = null
                    val orderedSelection = terrariums
                        .map { it.id }
                        .filter { it in selectedIds }

                    controllerRepository.claimAndLinkController(
                        deviceId = controller.deviceId,
                        expectedClaimCode = controller.claimCode,
                        selectedTerrariumIds = orderedSelection,
                        onSuccess = {
                            isSaving = false
                            onSaved(orderedSelection.size)
                        },
                        onError = { error ->
                            isSaving = false
                            dialogError = error.message ?: "Unable to save controller pairing."
                        }
                    )
                }
            ) {
                if (isSaving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    Text(
                        text = if (isNewPair) "Pair Controller" else "Save",
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        dismissButton = {
            TextButton(
                enabled = !isSaving,
                onClick = onDismiss
            ) {
                Text("Cancel")
            }
        }
    )
}

private fun resolveLinkedTerrariumIds(
    controller: PairedController,
    terrariums: List<Terrarium>
): List<String> {
    val fromTerrariums = terrariums
        .filter { it.deviceId == controller.deviceId }
        .map { it.id }
    return (controller.terrariumIds + fromTerrariums).distinct()
}

private fun formatLastSeen(lastSeenMillis: Long): String {
    val elapsedSeconds = ((System.currentTimeMillis() - lastSeenMillis) / 1000L).coerceAtLeast(0L)
    return when {
        elapsedSeconds < 60L -> "Last seen just now"
        elapsedSeconds < 3600L -> "Last seen ${elapsedSeconds / 60L}m ago"
        elapsedSeconds < 86400L -> "Last seen ${elapsedSeconds / 3600L}h ago"
        else -> "Last seen ${elapsedSeconds / 86400L}d ago"
    }
}
