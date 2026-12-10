package io.openflux.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import io.openflux.desktop.model.Profile
import io.openflux.desktop.model.ProfileSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import io.openflux.android.web.WebBrowserViews
import io.openflux.desktop.model.ConnectionState
import io.openflux.desktop.model.ThemeMode
import io.openflux.desktop.ui.NoScrollbars
import io.openflux.desktop.ui.Shortcuts
import io.openflux.desktop.ui.home.HomeTab
import io.openflux.desktop.ui.shell.OpenFluxApp

class MainActivity : ComponentActivity() {
    private val app get() = openFlux

    private val vpnConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        app.bridge.onVpnConsent(it.resultCode == RESULT_OK)
    }
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { app.bridge.onPicked(it) }
    private val scanner = registerForActivityResult(ScanContract()) { app.bridge.onScanned(it.contents) }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app.bridge.attach(this)
        val container = app.container
        if (savedInstanceState == null) {
            handleLink(intent)
            importLegacyProfiles()
            // "Подключаться при запуске", once per launch of the app, not per screen rotation.
            if (container.settings.settings.value.autoConnect && container.connection.state.value == ConnectionState.Idle) {
                HomeTab.connectSelected(container)
            }
        }
        setContent {
            val settings by container.settings.settings.collectAsState()
            val dark = when (settings.theme) {
                ThemeMode.System -> isSystemInDarkTheme()
                ThemeMode.Light -> false
                ThemeMode.Dark -> true
            }
            // System bar icons follow the app's theme, which may differ from the system's.
            LaunchedEffect(dark) {
                val bars = if (dark) SystemBarStyle.dark(Color.TRANSPARENT)
                else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            }
            OpenFluxApp(container, NoScrollbars, remember { Shortcuts() }, WebBrowserViews, ::returnToConfiguration)
        }
    }

    private fun returnToConfiguration() {
        startActivity(Intent(packageName + ".SHOW_CONFIGURATION").setClassName(packageName, "io.nekohasekai.sagernet.ui.MainActivity")
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLink(intent)
    }

    override fun onStart() {
        super.onStart()
        app.visible = true
        app.connection.onAppVisible()
    }

    override fun onStop() {
        app.visible = false
        super.onStop()
    }

    override fun onDestroy() {
        app.bridge.detach(this)
        super.onDestroy()
    }

    private fun importLegacyProfiles() {
        val directory = File(noBackupFilesDir, "openflux-import")
        val pending = File(directory, "profiles.json")
        val marker = File(directory, "done")
        lifecycleScope.launch(Dispatchers.IO) {
            if (marker.exists() || !pending.exists()) return@launch
            val links = runCatching { JSONObject(pending.readText()) }.getOrNull() ?: return@launch
            val container = app.container
            val known = container.profiles.profiles.value.mapTo(mutableSetOf()) { it.id }
            for (id in links.keys()) {
                val profileId = "nekobox-$id"
                if (profileId in known) continue
                val config = runCatching { container.shareCodec.decode(links.getString(id)) }.getOrNull() ?: continue
                container.profiles.upsert(Profile.fromShare(config, profileId, System.currentTimeMillis(), ProfileSource.Link))
            }
            marker.createNewFile()
            pending.delete()
        }
    }

    /** An openflux:// link from the system camera or a chat goes to the import dialog. */
    private fun handleLink(intent: Intent?) {
        val link = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.dataString ?: return
        if (link.startsWith("openflux://")) app.container.incomingLink.value = link
    }

    internal fun launchVpnConsent(intent: Intent) = vpnConsent.launch(intent)

    internal fun launchPicker(types: Array<String>) = picker.launch(types)

    internal fun launchScanner() = scanner.launch(
        ScanOptions()
            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            .setPrompt("Наведите камеру на QR-код OpenFlux")
            .setBeepEnabled(false)
            .setOrientationLocked(false),
    )

    internal fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}
