package com.altraplayer.mobile

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.altraplayer.mobile.ui.AltraRoot
import com.altraplayer.mobile.ui.LibraryViewModel
import com.altraplayer.mobile.ui.RadioViewModel
import com.altraplayer.mobile.ui.theme.AltraPlayerMobileTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val library: LibraryViewModel = viewModel()
            val radio: RadioViewModel = viewModel()
            val settings by library.settings.collectAsStateWithLifecycle()
            AltraPlayerMobileTheme(
                themeMode = settings.themeMode,
                dynamicColor = settings.dynamicColor,
            ) {
                AltraRoot(library, radio)
            }
        }
    }
}
