package com.example.frontend.navigation

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument

import android.util.Log
import com.example.frontend.components.AppAlertsState
import com.example.frontend.components.BottomBar
import com.example.frontend.components.LocalAppAlerts
import com.example.frontend.data.AuthRepository
import com.example.frontend.data.SensorAlert
import com.example.frontend.data.SensorRepository
import com.example.frontend.screens.DashboardScreen
import com.example.frontend.screens.TerrariumScreen
import com.example.frontend.screens.SensorScreen
import com.example.frontend.screens.SetupScreen
import com.example.frontend.screens.SettingsScreen
import com.example.frontend.screens.LoginScreen
import com.example.frontend.screens.SignUpScreen
import com.example.frontend.screens.ForgotPasswordScreen
import com.google.firebase.auth.FirebaseAuth
import com.example.frontend.screens.ApplicationInfoScreen

@Composable
fun AppNavigation() {

    val navController = rememberNavController()
    val authRepository = remember { AuthRepository() }
    val sensorRepository = remember { SensorRepository.create() }

    val firebaseAuth = remember {
        FirebaseAuth.getInstance()
    }
    var signedInUid by remember { mutableStateOf(firebaseAuth.currentUser?.uid) }
    var alertsEnabled by remember { mutableStateOf(true) }
    var alerts by remember { mutableStateOf<List<SensorAlert>>(emptyList()) }
    var resetLoading by remember { mutableStateOf(false) }
    var resetError by remember { mutableStateOf<String?>(null) }
    var resetSuccess by remember { mutableStateOf<String?>(null) }

    // Listen for Firebase authentication changes.
    DisposableEffect(firebaseAuth, navController) {

        val authListener = FirebaseAuth.AuthStateListener { auth ->
            signedInUid = auth.currentUser?.uid

            val destination = if (auth.currentUser != null) {
                "dashboard"
            } else {
                "login"
            }

            navController.navigate(destination) {
                popUpTo(navController.graph.id) {
                    inclusive = true
                }
                launchSingleTop = true
            }
        }

        firebaseAuth.addAuthStateListener(authListener)

        onDispose {
            firebaseAuth.removeAuthStateListener(authListener)
        }
    }

    // Single app-wide alert preference listener while signed in.
    DisposableEffect(sensorRepository, signedInUid) {
        if (sensorRepository != null && !signedInUid.isNullOrBlank()) {
            val preferenceListener = sensorRepository.listenToAlertPreference(
                onUpdate = { enabled ->
                    alertsEnabled = enabled
                    if (!enabled) {
                        alerts = emptyList()
                    }
                },
                onError = { error ->
                    Log.e("AppNavigation", "Failed to read alert preference", error)
                }
            )
            onDispose { preferenceListener.remove() }
        } else {
            alertsEnabled = false
            alerts = emptyList()
            onDispose {}
        }
    }

    // Single app-wide alerts listener shared across every TopBar.
    DisposableEffect(sensorRepository, signedInUid, alertsEnabled) {
        if (sensorRepository != null && !signedInUid.isNullOrBlank() && alertsEnabled) {
            val alertListener = sensorRepository.listenToAlerts(
                onUpdate = { updatedAlerts ->
                    alerts = updatedAlerts
                },
                onError = { error ->
                    Log.e("AppNavigation", "Failed to load alerts", error)
                }
            )
            onDispose { alertListener.remove() }
        } else {
            alerts = emptyList()
            onDispose {}
        }
    }

    val appAlertsState = remember(alertsEnabled, alerts, sensorRepository) {
        AppAlertsState(
            alertsEnabled = alertsEnabled,
            alerts = alerts,
            onDismissAlert = { alert, onSuccess ->
                sensorRepository?.deleteAlert(
                    terrariumId = alert.terrariumId,
                    alertId = alert.id,
                    onSuccess = onSuccess,
                    onError = { error ->
                        Log.e("AppNavigation", "Failed to delete selected alert", error)
                    }
                )
            }
        )
    }

    // Wait for Firebase to determine authentication state.
    val startDestination = "auth_loading"

    // Authentication form state.
    var isLoading by remember { mutableStateOf(false) }
    var loginError by remember { mutableStateOf<String?>(null) }
    var signUpError by remember { mutableStateOf<String?>(null) }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    val showBottomBar = currentRoute != null &&
            currentRoute !in listOf(
        "auth_loading",
        "login",
        "signup",
        "forgot_password"
    )

    val openTerrarium: (String) -> Unit = { terrariumId ->
        navController.navigate("terrarium/${Uri.encode(terrariumId)}") {
            launchSingleTop = true
        }
    }

    val navigateToTopLevelTab: (String) -> Unit = { route ->
        navController.navigate(route) {
            popUpTo("dashboard") {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    CompositionLocalProvider(LocalAppAlerts provides appAlertsState) {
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
                        navigateToTopLevelTab("setup")
                    },

                    onSettingsClick = {
                        navigateToTopLevelTab("settings")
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

            // AUTHENTICATION LOADING
            composable("auth_loading") {

                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            }

            // LOGIN
            composable("login") {

                LoginScreen(
                    isLoading = isLoading,
                    errorMessage = loginError,

                    onClearError = {
                        loginError = null
                    },

                    onSignUpClick = {
                        loginError = null
                        signUpError = null
                        navController.navigate("signup")
                    },

                    onForgotPasswordClick = {
                        loginError = null
                        navController.navigate("forgot_password")
                    },

                    onLoginClick = { email, password ->

                        isLoading = true
                        loginError = null

                        authRepository.signIn(
                            email = email,
                            password = password,

                            onSuccess = {
                                // AuthStateListener handles navigation.
                                isLoading = false
                            },

                            onError = { error ->
                                isLoading = false
                                loginError = error
                            }
                        )
                    }
                )
            }

            // SIGN UP
            composable("signup") {

                SignUpScreen(
                    isLoading = isLoading,
                    errorMessage = signUpError,

                    onClearError = {
                        signUpError = null
                    },

                    onLoginClick = {
                        signUpError = null
                        loginError = null
                        navController.popBackStack()
                    },

                    onSignUpClick = { email, password, displayName ->

                        isLoading = true
                        signUpError = null

                        authRepository.signUp(
                            email = email,
                            password = password,
                            displayName = displayName,

                            onSuccess = {
                                // AuthStateListener handles navigation.
                                isLoading = false
                            },

                            onError = { error ->
                                isLoading = false
                                signUpError = error
                            }
                        )
                    }
                )
            }

            // DASHBOARD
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

            // TERRARIUM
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

            // SENSOR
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

            // SETUP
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

            composable("application_info") {
                ApplicationInfoScreen(
                    onBackClick = {
                        navController.popBackStack()
                    },
                    onTerrariumClick = openTerrarium
                )
            }

            composable("forgot_password") {

                ForgotPasswordScreen(
                    onBackClick = {
                        resetError = null
                        resetSuccess = null
                        navController.popBackStack()
                    },

                    isLoading = resetLoading,
                    successMessage = resetSuccess,
                    errorMessage = resetError,

                    onResetPasswordClick = { email ->

                        resetLoading = true
                        resetError = null
                        resetSuccess = null

                        firebaseAuth.sendPasswordResetEmail(email)
                            .addOnCompleteListener { task ->

                                resetLoading = false

                                if (task.isSuccessful) {
                                    resetSuccess =
                                        "If an account exists for this email, a password reset link has been sent."
                                } else {
                                    resetError =
                                        task.exception?.localizedMessage
                                            ?: "Unable to send password reset email."
                                }
                            }
                    }
                )
            }

            // SETTINGS
            composable("settings") {
                SettingsScreen(
                    onLogoutClick = {
                        authRepository.signOut()
                    },
                    onApplicationInfoClick = {
                        navController.navigate("application_info")
                    }
                )
            }
        }
    }
    }
}