package com.example.frontend

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.frontend.navigation.AppNavigation
import com.example.frontend.ui.theme.FrontendTheme
import com.google.firebase.auth.FirebaseAuth

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Sign out any previously authenticated user on app launch.
        FirebaseAuth.getInstance().signOut()

        enableEdgeToEdge()

        setContent {
            FrontendTheme {
                AppNavigation()
            }
        }
    }
}