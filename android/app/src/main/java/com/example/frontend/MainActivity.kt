
package com.example.frontend

// Android core
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle

// Activity and permissions
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat

// Jetpack Compose - Foundation
import androidx.compose.foundation.clickable

// Jetpack Compose - Layout
import androidx.compose.foundation.layout.*

// Jetpack Compose - Lazy Lists
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items

// Jetpack Compose - Material UI
import androidx.compose.material3.*

// Jetpack Compose - Runtime
import androidx.compose.runtime.*

// Jetpack Compose - UI
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

// Jetpack Compose - Text
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign

// Jetpack Compose - Dimensions
import androidx.compose.ui.unit.dp

// Application data
import com.example.frontend.data.Measurement
import com.example.frontend.data.SensorReading
import com.example.frontend.data.SensorRepository
import com.example.frontend.data.SensorAlert

// Application navigation
import com.example.frontend.navigation.AppNavigation

// Application notifications
import com.example.frontend.notifications.AlertNotifications

// Application theme
import com.example.frontend.ui.theme.FrontendTheme

// Firebase
import com.google.firebase.FirebaseApp

// Java utilities
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {

    private val requestNotificationPermission =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { isGranted ->
            // Notification permission result
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge()

        AlertNotifications.ensureChannel(this)

        if (FirebaseApp.getApps(this).isNotEmpty()) {
            AlertNotifications.subscribeToAlerts()
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            requestNotificationPermission.launch(
                Manifest.permission.POST_NOTIFICATIONS
            )
        }

        setContent {
            FrontendTheme {
                AppNavigation()
            }
        }
    }
}
