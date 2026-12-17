package app.hermes.android

import android.net.Uri
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import app.hermes.android.core.AppContext
import app.hermes.android.core.AppScope
import app.hermes.android.core.PermissionBroker
import app.hermes.android.net.NativeSignIn
import app.hermes.android.ui.HermesTheme
import app.hermes.android.ui.RootScreen
import app.hermes.android.ui.Theme
import app.hermes.android.vm.AppStore
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {
    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        PermissionBroker.onResult(granted)
    }
    private var wasPaused = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        AppContext.activity = this
        PermissionBroker.launcher = { permissionLauncher.launch(it) }
        setContent {
            HermesTheme {
                // Status / navigation bar icons follow the app's appearance, not the system's.
                val view = LocalView.current
                val dark = Theme.isDark
                LaunchedEffect(dark) {
                    val c = WindowCompat.getInsetsController(window, view)
                    c.isAppearanceLightStatusBars = !dark
                    c.isAppearanceLightNavigationBars = !dark
                }
                RootScreen()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        AppStore.foreground = true
        AppContext.activity = this
        NativeSignIn.onAppResumed()
        if (wasPaused) AppScope.launch { AppStore.wakeAll() }
    }

    override fun onPause() {
        super.onPause()
        wasPaused = true
    }

    override fun onStop() {
        AppStore.foreground = false
        AppStore.chat?.browser?.close()
        app.hermes.android.vm.Voice.cancelListening()
        app.hermes.android.vm.Voice.stopSpeaking()
        super.onStop()
    }

    override fun onDestroy() {
        if (AppContext.activity === this) AppContext.activity = null
        super.onDestroy()
    }
}
