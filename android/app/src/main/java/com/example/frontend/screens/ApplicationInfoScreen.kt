
package com.example.frontend.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.frontend.components.TopBar

@Composable
fun ApplicationInfoScreen(
    onBackClick: () -> Unit,
    onTerrariumClick: (String) -> Unit = {}
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier.fillMaxSize()
        ) {
            TopBar(
                onBackClick = onBackClick,
                onTerrariumClick = onTerrariumClick
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {

                Text(
                    text = "Application Information",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold
                )

                Text(
                    text = "Information about Monitor and the technologies behind it.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                InfoSection(title = "Application") {
                    InfoItem("Name", "Monitor")
                    InfoItem("Version", "1.0")
                    InfoItem("Platform", "Android")
                }

                InfoSection(title = "About") {
                    Text(
                        text = "Monitor is a terrarium monitoring application " +
                                "designed to help users monitor environmental " +
                                "conditions such as temperature and humidity. " +
                                "It provides a centralized interface for managing " +
                                "terrariums, viewing sensor information, and " +
                                "configuring environmental alerts."
                    )
                }

                InfoSection(title = "Technologies") {
                    InfoItem("Frontend", "Kotlin / Jetpack Compose")
                    InfoItem("Authentication", "Firebase Authentication")
                    InfoItem("Database", "Cloud Firestore")
                    InfoItem("Hardware", "Raspberry Pi 5")
                    InfoItem("Sensors", "SHT31")
                    InfoItem("Backend", "Python / FastAPI")
                }

                InfoSection(title = "Project") {
                    InfoItem("Course", "COEN390")
                    InfoItem("Project", "Terrarium Monitoring System")
                }

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = "Monitor © 2026",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
private fun InfoSection(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )

            content()
        }
    }
}

@Composable
private fun InfoItem(
    label: String,
    value: String
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            fontWeight = FontWeight.Medium
        )

        Text(
            text = value,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
