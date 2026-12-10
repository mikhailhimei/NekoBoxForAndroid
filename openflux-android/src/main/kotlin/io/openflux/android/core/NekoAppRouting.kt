package io.openflux.android.core

import android.content.Context
import android.content.pm.PackageManager
import android.net.VpnService
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

private fun routingFile(context: Context) = AtomicFile(File(context.noBackupFilesDir, "openflux-app-routing.json"))

@Synchronized
fun saveNekoAppRouting(context: Context, enabled: Boolean, bypass: Boolean, packages: String) {
    val snapshot = JSONObject()
        .put("enabled", enabled)
        .put("bypass", bypass)
        .put("packages", JSONArray(packages.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct().toList()))
    val file = routingFile(context)
    val output = file.startWrite()
    try {
        output.write(snapshot.toString().toByteArray(Charsets.UTF_8))
        file.finishWrite(output)
    } catch (e: Exception) {
        file.failWrite(output)
        throw e
    }
}

internal fun VpnService.Builder.applyNekoAppRouting(context: Context) {
    val file = routingFile(context)
    val snapshot = try {
        JSONObject(String(file.readFully(), Charsets.UTF_8))
    } catch (_: java.io.FileNotFoundException) {
        JSONObject()
    }
    if (!snapshot.optBoolean("enabled")) {
        addDisallowedApplication(context.packageName)
        return
    }
    val bypass = snapshot.getBoolean("bypass")
    val packages = snapshot.getJSONArray("packages")
    if (bypass) addDisallowedApplication(context.packageName)
    var applied = 0
    for (index in 0 until packages.length()) {
        val name = packages.getString(index)
        if (name == context.packageName) continue
        try {
            if (bypass) addDisallowedApplication(name) else addAllowedApplication(name)
            applied++
        } catch (_: PackageManager.NameNotFoundException) {
            // A saved application can have been uninstalled.
        }
    }
    check(bypass || applied > 0) { "В списке VPN нет установленных приложений" }
}
