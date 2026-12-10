package io.openflux.android

import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import java.io.File
import android.content.Context
import android.util.Log
import io.openflux.bridge.mobile.Mobile
import io.openflux.android.core.AndroidConnectionService
import io.openflux.android.core.AndroidScriptRepository
import io.openflux.android.core.MobileCoreLinks
import io.openflux.android.node.AndroidNodeWizard
import io.openflux.android.node.AndroidPhpTransport
import io.openflux.android.platform.AndroidPlatformServices
import io.openflux.desktop.data.FileProfileRepository
import io.openflux.desktop.data.FileSettingsRepository
import io.openflux.desktop.model.AppSettings
import io.openflux.desktop.model.CoreShareLinkCodec
import io.openflux.desktop.service.AppContainer
import io.openflux.desktop.service.NodeKeepingConnection
import io.openflux.desktop.service.PhpHostingService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Holds what the UI and the core service share for the life of the process:
 * the core keeps running in [io.openflux.android.core.CoreService] while the
 * activity comes and goes.
 */
class OpenFluxRuntime(private val context: Context) {
    val bridge = ActivityBridge()
    lateinit var connection: AndroidConnectionService
        private set
    lateinit var container: AppContainer
        private set

    /** An activity of the app is on screen (captcha requests notify otherwise). */
    @Volatile var visible = false

    init {
        val filesDir = File(context.filesDir, "openflux-app").apply { mkdirs() }
        val cacheDir = context.cacheDir
        // On a phone the VPN is what "connected" means; the proxy is the opt-out.
        val settings = FileSettingsRepository(filesDir, defaults = AppSettings(fullTunnel = true))
        val scripts = AndroidScriptRepository(context)
        connection = AndroidConnectionService(context, settings, bridge, scripts)
        val phpHosting = PhpHostingService(AndroidPhpTransport(), clock = System::currentTimeMillis)
        container = AppContainer(
            profiles = FileProfileRepository(filesDir),
            settings = settings,
            scripts = scripts,
            // Connecting a profile made by the "без сервера" wizard first asks its node on the hosting to run.
            connection = NodeKeepingConnection(connection, phpHosting, CoroutineScope(SupervisorJob() + Dispatchers.Default)),
            platform = AndroidPlatformServices(context, bridge),
            shareCodec = CoreShareLinkCodec(MobileCoreLinks),
            nodeWizard = AndroidNodeWizard(),
            phpHosting = phpHosting,
            settingsPageHost = io.openflux.android.web.AndroidSettingsPageHost,
        )

        ContextCompat.registerReceiver(context, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                connection.disconnect()
            }
        }, IntentFilter(stopAction(context)), ContextCompat.RECEIVER_NOT_EXPORTED)

        // The JS (goja) script-transport engine is an experimental feature: nothing of it runs
        // until the user turns "Экспериментальные функции" on. Then the scripts shipped in the
        // APK are installed (or upgraded) and the engine is proved to run in-process once; the
        // result lands in logcat under the tag "OpenFluxJS".
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            settings.settings.map { it.experimental }.distinctUntilChanged().collect { on ->
                if (!on) return@collect
                scripts.syncBundled()
                try {
                    val available = Mobile.scriptEngineAvailable()
                    val result = Mobile.scriptEngineSelfTest(cacheDir.absolutePath)
                    Log.i("OpenFluxJS", "engine available=$available selftest=$result")
                } catch (t: Throwable) {
                    Log.e("OpenFluxJS", "engine self-test failed", t)
                }
            }
        }
    }
}

private var runtime: OpenFluxRuntime? = null

private fun stopAction(context: Context) = context.packageName + ".OPENFLUX_STOP"

val Context.openFlux: OpenFluxRuntime
    get() = synchronized(OpenFluxRuntime::class.java) {
        runtime ?: OpenFluxRuntime(applicationContext).also { runtime = it }
    }

fun stopEmbeddedOpenFlux(context: Context) {
    context.sendBroadcast(Intent(stopAction(context)).setPackage(context.packageName))
}
