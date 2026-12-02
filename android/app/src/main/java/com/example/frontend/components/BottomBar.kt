
package com.example.frontend.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.example.frontend.ui.theme.LocalAppColors

@Composable
fun BottomBar(
    currentRoute: String?,
    onHomeClick: () -> Unit,
    onSetupClick: () -> Unit,
    onSettingsClick: () -> Unit,
) {
    NavigationBar(
        containerColor = LocalAppColors.current.brandBar,
        contentColor = Color.White
    ) {

        // Home
        NavigationBarItem(
            selected = currentRoute == "dashboard",
            onClick = onHomeClick,
            icon = {
                Icon(Icons.Default.Home, contentDescription = "Home")
            },
            label = { Text("Home") },
            colors = navigationItemColors()
        )

        // Setup
        NavigationBarItem(
            selected = currentRoute == "setup",
            onClick = onSetupClick,
            icon = {
                Icon(Icons.Default.Build, contentDescription = "Setup")
            },
            label = { Text("Setup") },
            colors = navigationItemColors()
        )

        // Settings
        NavigationBarItem(
            selected = currentRoute == "settings",
            onClick = onSettingsClick,
            icon = {
                Icon(Icons.Default.Settings, contentDescription = "Settings")
            },
            label = { Text("Settings") },
            colors = navigationItemColors()
        )
    }
}

@Composable
private fun navigationItemColors() =
    NavigationBarItemDefaults.colors(
        selectedIconColor = Color.White,
        selectedTextColor = Color.White,
        unselectedIconColor = Color.White.copy(alpha = 0.72f),
        unselectedTextColor = Color.White.copy(alpha = 0.72f),
        indicatorColor = LocalAppColors.current.brandBarIndicator
    )
