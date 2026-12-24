package com.ikykalok.notype

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ikykalok.notype.data.ThemePreference
import com.ikykalok.notype.ui.HomeScreen
import com.ikykalok.notype.ui.MainViewModel
import com.ikykalok.notype.ui.OnboardingScreen
import com.ikykalok.notype.ui.RunLogScreen
import com.ikykalok.notype.ui.SettingsScreen
import com.ikykalok.notype.ui.StudioScreen
import com.ikykalok.notype.ui.TypewriterScreen
import com.ikykalok.notype.ui.theme.NotypeTheme

enum class NavTab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Default.Mic),
    TYPEWRITER("Typewriter", Icons.Default.EditNote),
    STUDIO("Studio", Icons.Default.AutoFixHigh),
    HISTORY("History", Icons.Default.History),
    SETTINGS("Settings", Icons.Default.Settings)
}

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            val settings by viewModel.settings.collectAsState()
            val darkTheme = when (settings.themePreference) {
                ThemePreference.DARK -> true
                ThemePreference.LIGHT -> false
                ThemePreference.SYSTEM -> isSystemInDarkTheme()
            }

            val refreshPermissions = {
                val hasMic = ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                val hasNotif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) == PackageManager.PERMISSION_GRANTED
                } else {
                    true
                }
                viewModel.refreshSystemStatus(hasMic = hasMic, hasNotifications = hasNotif)
            }

            val micLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { refreshPermissions() }

            val notifLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { refreshPermissions() }

            val lifecycleOwner = LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_RESUME -> refreshPermissions()
                        Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> viewModel.flushPendingState()
                        else -> Unit
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }

            LaunchedEffect(Unit) {
                refreshPermissions()
            }

            val openOverlaySettings = {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            }

            val openImeSettings = {
                startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            }

            val showImePicker = {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showInputMethodPicker()
            }

            val openAccessibilitySettings = {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }

            val requestNotifPermission = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }

            NotypeTheme(darkTheme = darkTheme) {
                if (!settings.onboardingCompleted) {
                    OnboardingScreen(
                        viewModel = viewModel,
                        onRequestMicPermission = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                        onRequestNotificationPermission = requestNotifPermission,
                        onOpenOverlaySettings = openOverlaySettings,
                        onOpenImeSettings = openImeSettings,
                        onOpenAccessibilitySettings = openAccessibilitySettings
                    )
                } else {
                    MainTabsScaffold(
                        viewModel = viewModel,
                        onRequestMicPermission = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                        onOpenOverlaySettings = openOverlaySettings,
                        onOpenImeSettings = openImeSettings,
                        onShowImePicker = showImePicker,
                        onOpenAccessibilitySettings = openAccessibilitySettings
                    )
                }
            }
        }
    }
}

@Composable
private fun MainTabsScaffold(
    viewModel: MainViewModel,
    onRequestMicPermission: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenImeSettings: () -> Unit,
    onShowImePicker: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit
) {
    var currentTab by rememberSaveable { mutableStateOf(NavTab.HOME) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surface
            ) {
                NavTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = currentTab == tab,
                        onClick = { currentTab = tab },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label) }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (currentTab) {
                NavTab.HOME -> HomeScreen(
                    viewModel = viewModel,
                    onRequestMicPermission = onRequestMicPermission,
                    onOpenOverlaySettings = onOpenOverlaySettings,
                    onOpenImeSettings = onOpenImeSettings,
                    onShowImePicker = onShowImePicker,
                    onOpenProviders = { currentTab = NavTab.SETTINGS }
                )
                NavTab.TYPEWRITER -> TypewriterScreen(
                    viewModel = viewModel,
                    onRequestMicPermission = onRequestMicPermission
                )
                NavTab.STUDIO -> StudioScreen(viewModel = viewModel)
                NavTab.HISTORY -> RunLogScreen(viewModel = viewModel)
                NavTab.SETTINGS -> SettingsScreen(
                    viewModel = viewModel,
                    onOpenOverlaySettings = onOpenOverlaySettings,
                    onOpenImeSettings = onOpenImeSettings,
                    onOpenAccessibilitySettings = onOpenAccessibilitySettings
                )
            }
        }
    }
}
