package io.nekohasekai.sagernet.ui

import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executor

internal class OpenFluxCaptcha(private val activity: MainActivity) {
    private var dialog: AlertDialog? = null
    private var lastPrompt: Pair<File, String>? = null

    fun start() {
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    val prompt = withContext(Dispatchers.IO) {
                        File(activity.cacheDir, "tmpcfg").listFiles()
                            ?.filter { it.name.startsWith("openflux-") && it.name.endsWith(".json.captcha") }
                            ?.filter { File(it.path.removeSuffix(".captcha")).exists() }
                            ?.maxByOrNull { it.lastModified() }
                            ?.let { file -> runCatching { file to file.readText() }.getOrNull() }
                    }
                    if (dialog != null && prompt != lastPrompt) dismiss()
                    if (prompt != lastPrompt) {
                        lastPrompt = prompt
                        if (prompt != null) show(prompt.first, prompt.second)
                    }
                    delay(500)
                }
            }
        }
    }

    fun dismiss() {
        dialog?.dismiss()
    }

    private fun isYandex(raw: String): Boolean {
        val uri = Uri.parse(raw)
        val host = uri.host?.lowercase() ?: return false
        return uri.scheme == "https" && uri.userInfo == null && (uri.port == -1 || uri.port == 443) &&
            (host == "yandex.ru" || host.endsWith(".yandex.ru") ||
                host == "yandex.com" || host.endsWith(".yandex.com"))
    }

    private fun show(file: File, payload: String) {
        val json = runCatching { JSONObject(payload) }.getOrNull() ?: return
        val url = json.optString("url").takeIf(::isYandex) ?: return
        val proxy = json.optString("proxy")
        if (proxy.isNotEmpty() && !Regex("127\\.0\\.0\\.1:[0-9]{1,5}").matches(proxy)) return
        if (proxy.isNotEmpty() && !WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            MaterialAlertDialogBuilder(activity)
                .setMessage(R.string.openflux_captcha_webview)
                .setPositiveButton(android.R.string.ok, null).show()
            return
        }
        val web = WebView(activity).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                    request.isForMainFrame && !isYandex(request.url.toString())
            }
        }
        val executor = Executor { activity.runOnUiThread(it) }
        val sheet = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.openflux_captcha_title)
            .setView(web)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null)
            .create()
        dialog = sheet
        sheet.setOnDismissListener {
            dialog = null
            web.destroy()
            if (proxy.isNotEmpty()) ProxyController.getInstance().clearProxyOverride(executor) {}
        }
        sheet.show()
        sheet.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val currentUrl = web.url.orEmpty()
            val cookie = sequenceOf(url, currentUrl).filter(::isYandex)
                .mapNotNull { CookieManager.getInstance().getCookie(it) }
                .flatMap { it.splitToSequence(';') }.map { it.trim() }
                .firstOrNull { it.startsWith("spravka=") && it.length > "spravka=".length }
            if (cookie == null) {
                Toast.makeText(activity, R.string.openflux_captcha_pending,
                    Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            activity.lifecycleScope.launch {
                val sent = withContext(Dispatchers.IO) {
                    runCatching {
                        if (file.readText() != payload) return@runCatching false
                        val reply = File(file.path + ".answer")
                        val temporary = File(file.path + ".answer.tmp")
                        try {
                            temporary.writeText(cookie)
                            temporary.renameTo(reply)
                        } finally {
                            temporary.delete()
                        }
                    }.getOrDefault(false)
                }
                if (sent) sheet.dismiss()
            }
        }
        if (proxy.isEmpty()) {
            web.loadUrl(url)
        } else {
            ProxyController.getInstance().setProxyOverride(ProxyConfig.Builder().addProxyRule(proxy).build(), executor) {
                if (sheet.isShowing) web.loadUrl(url)
            }
        }
    }
}
