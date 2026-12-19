package com.example.image_back

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.image_back.ui.BackupApp
import com.example.image_back.ui.theme.ImageBackTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ImageBackTheme {
                BackupApp((application as ImageBackApplication).container)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        (application as ImageBackApplication).container.onAppForeground()
    }
}
