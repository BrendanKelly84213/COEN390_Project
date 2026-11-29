
package com.example.frontend.navigation

import android.net.Uri
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.navigation.NavType

import com.example.frontend.components.BottomBar
import com.example.frontend.screens.DashboardScreen
import com.example.frontend.screens.TerrariumScreen
import com.example.frontend.screens.SensorScreen
import com.example.frontend.screens.SetupScreen
import com.example.frontend.screens.SettingsScreen

@Composable
fun AppNavigation() {

    val navController = rememberNavController()

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    Scaffold(
        bottomBar = {
            BottomBar(
                currentRoute = currentRoute,

                onHomeClick = {
                    navController.navigate("dashboard") {
                        popUpTo("dashboard") {
                            inclusive = false
                        }
                        launchSingleTop = true
                    }
                },

                onSetupClick = {
                    navController.navigate("setup") {
                        launchSingleTop = true
                    }
                },

                onSettingsClick = {
                    navController.navigate("settings") {
                        launchSingleTop = true
                    }
                }
            )
        }
    ) { innerPadding ->

        NavHost(
            navController = navController,
            startDestination = "dashboard",
            modifier = androidx.compose.ui.Modifier.padding(innerPadding)
        ) {

            composable("dashboard") {
                DashboardScreen(
                    onTerrariumClick = { terrariumId ->
                        navController.navigate(
                            "terrarium/${Uri.encode(terrariumId)}"
                        )
                    },
                    onProfileClick = {
                        navController.navigate("profile")
                    }
                )
            }

            composable(
                route = "terrarium/{terrariumId}",
                arguments = listOf(
                    navArgument("terrariumId") {
                        type = NavType.StringType
                    }
                )
            ) { entry ->

                val terrariumId =
                    entry.arguments?.getString("terrariumId") ?: ""

                TerrariumScreen(
                    terrariumId = terrariumId,

                    onBackClick = {
                        navController.popBackStack()
                    },

                    onSensorClick = { sensorId, selectedTerrariumId ->
                        navController.navigate(
                            "sensor/${Uri.encode(selectedTerrariumId)}/${Uri.encode(sensorId)}"
                        )
                    },

                    onAddSensorClick = {
                        navController.navigate("setup") {
                            launchSingleTop = true
                        }
                    },

                    onProfileClick = {
                        navController.navigate("profile")
                    }
                )
            }

            composable(
                route = "sensor/{terrariumId}/{sensorId}",
                arguments = listOf(
                    navArgument("terrariumId") {
                        type = NavType.StringType
                    },
                    navArgument("sensorId") {
                        type = NavType.StringType
                    }
                )
            ) { entry ->

                val terrariumId =
                    entry.arguments?.getString("terrariumId") ?: ""

                val sensorId =
                    entry.arguments?.getString("sensorId") ?: ""

                SensorScreen(
                    sensorId = sensorId,
                    terrariumId = terrariumId,
                    onBackClick = {
                        navController.popBackStack()
                    }
                )
            }

            composable("setup") {
                SetupScreen(
                    onSensorClick = { sensorId, terrariumId ->
                        navController.navigate(
                            "sensor/${Uri.encode(terrariumId)}/${Uri.encode(sensorId)}"
                        )
                    }
                )
            }

            composable("settings") {
                SettingsScreen(
                    onLogoutClick = {
                        navController.navigate("login") {
                            popUpTo(0) {
                                inclusive = true
                            }
                        }
                    }
                )
            }
        }
    }
}
