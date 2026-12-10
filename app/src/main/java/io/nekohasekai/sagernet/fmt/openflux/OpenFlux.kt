package io.nekohasekai.sagernet.fmt.openflux

import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import org.json.JSONObject
import java.io.File
import java.util.UUID

internal object OpenFlux {
    const val SCHEME = "openflux://"
    private const val MAX_LINK_LENGTH = 32768

    fun executable() = File(
        SagerNet.application.applicationInfo.nativeLibraryDir,
        "libopenflux_exec.so",
    )

    fun parse(input: String): SOCKSBean {
        val link = input.trim()
        val app = SagerNet.application
        require(link.startsWith(SCHEME) && link.length <= MAX_LINK_LENGTH) {
            app.getString(R.string.openflux_invalid_link)
        }
        val file = executable()
        check(file.canExecute()) { app.getString(R.string.openflux_unavailable) }
        val process = ProcessBuilder(file.absolutePath, "inspect").redirectErrorStream(true).start()
        try {
            process.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(link) }
            val response = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readLine() }
            require(process.waitFor() == 0 && response != null) {
                app.getString(R.string.openflux_invalid_link)
            }
            return SOCKSBean().apply {
                openFluxLink = link
                name = JSONObject(response).optString("name").trim().take(128).ifEmpty { "OpenFlux" }
                serverAddress = "127.0.0.1"
                username = UUID.randomUUID().toString()
                password = UUID.randomUUID().toString()
                initializeDefaultValues()
            }
        } finally {
            process.destroy()
        }
    }

    fun configuration(bean: SOCKSBean, port: Int, cookieStore: File) = JSONObject()
        .put("Link", bean.openFluxLink)
        .put("Listen", "127.0.0.1:$port")
        .put("Username", bean.username)
        .put("Password", bean.password)
        .put("CookieStore", cookieStore.absolutePath)
        .toString()
}
