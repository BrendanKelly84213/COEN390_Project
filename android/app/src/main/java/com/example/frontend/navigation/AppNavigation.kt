
package com.example.frontend.navigation

import android.net.Uri
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.frontend.components.BottomBar
import com.example.frontend.data.AuthRepository
import com.example.frontend.screens.DashboardScreen
import com.example.frontend.screens.TerrariumScreen
import com.example.frontend.screens.SensorScreen
import com.example.frontend.screens.SetupScreen
import com.example.frontend.screens.SettingsScreen
import com.example.frontend.screens.LoginScreen
import com.example.frontend.screens.SignUpScreen

@Composable
fun AppNavigation() {

    val navController = rememberNavController()
    val authRepository = remember { AuthRepository() }

    // Choose the starting screen based on the Firebase login session.
    val startDestination = remember {
        if (authRepository.isLoggedIn()) {
            "dashboard"
        } else {
            "login"
        }
    }

    // Authentication form state.
    var isLoading by remember { mutableStateOf(false) }
    var loginError by remember { mutableStateOf<String?>(null) }
    var signUpError by remember { mutableStateOf<String?>(null) }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    // Only show the bottom navigation after login.
    val showBottomBar = currentRoute !in listOf("login", "signup")

    val openTerrarium: (String) -> Unit = { terrariumId ->
        navController.navigate("terrarium/${Uri.encode(terrariumId)}") {
            launchSingleTop = true
        }
    }

    Scaffold(
        bottomBar = {
            if (showBottomBar) {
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
        }
    ) { innerPadding ->

        NavHost(
            navController = navController,
            startDestination = startDestination,
            modifier = Modifier.padding(innerPadding)
        ) {

            // -------------------------------------------------
            // LOGIN
            // -------------------------------------------------

            composable("login") {

                LoginScreen(
                    isLoading = isLoading,
                    errorMessage = loginError,

                    onClearError = {
                        loginError = null
                    },

                    // Navigate to the Sign Up screen.
                    onSignUpClick = {
                        loginError = null
                        signUpError = null

                        navController.navigate("signup")
                    },

                    // Authenticate existing user.
                    onLoginClick = { email, password ->

                        isLoading = true
                        loginError = null

                        authRepository.signIn(
                            email = email,
                            password = password,

                            onSuccess = {
                                isLoading = false

                                navController.navigate("dashboard") {
                                    popUpTo("login") {
                                        inclusive = true
                                    }
                                    launchSingleTop = true
                                }
                            },

                            onError = { error ->
                                isLoading = false
                                loginError = error
                            }
                        )
                    }
                )
            }

            // -------------------------------------------------
            // SIGN UP
            // -------------------------------------------------

            composable("signup") {

                SignUpScreen(
                    isLoading = isLoading,
                    errorMessage = signUpError,

                    onClearError = {
                        signUpError = null
                    },

                    // Return to Login.
                    onLoginClick = {
                        signUpError = null
                        loginError = null

                        navController.popBackStack()
                    },

                    // Create account and Firestore user document.
                    onSignUpClick = { email, password, displayName ->

                        isLoading = true
                        signUpError = null

                        authRepository.signUp(
                            email = email,
                            password = password,
                            displayName = displayName,

                            onSuccess = {
                                isLoading = false

                                navController.navigate("dashboard") {
                                    popUpTo("login") {
                                        inclusive = true
                                    }
                                    launchSingleTop = true
                                }
                            },

                            onError = { error ->
                                isLoading = false
                                signUpError = error
                            }
                        )
                    }
                )
            }

            // -------------------------------------------------
            // DASHBOARD
            // -------------------------------------------------

            composable("dashboard") {

                DashboardScreen(
                    onTerrariumClick = { terrariumId ->

                        navController.navigate(
                            "terrarium/${Uri.encode(terrariumId)}"
                        )
                    },

                    onProfileClick = {
                        navController.navigate("settings") {
                            launchSingleTop = true
                        }
                    }
                )
            }

            // -------------------------------------------------
            // TERRARIUM
            // -------------------------------------------------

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

                    onTerrariumClick = openTerrarium

                )
            }

            // -------------------------------------------------
            // SENSOR
            // -------------------------------------------------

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
                    },
                    onTerrariumClick = openTerrarium
                )
            }

            // -------------------------------------------------
            // SETUP
            // -------------------------------------------------

            composable("setup") {

                SetupScreen(
                    onSensorClick = { sensorId, terrariumId ->

                        navController.navigate(
                            "sensor/${Uri.encode(terrariumId)}/${Uri.encode(sensorId)}"
                        )
                    },
                    onTerrariumClick = openTerrarium
                )
            }

            // -------------------------------------------------
            // SETTINGS
            // -------------------------------------------------
            composable("settings") {

                SettingsScreen(
                    onLogoutClick = {
                        // End the Firebase session.
                        authRepository.signOut()

                        // Clear previous navigation history.
                        navController.navigate("login") {
                            popUpTo(navController.graph.id) {
                                inclusive = true
                            }
                            launchSingleTop = true
                        }
                    },
                    onTerrariumClick = openTerrarium
                )
            }
        }
    }
}
