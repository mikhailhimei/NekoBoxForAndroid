package io.nekohasekai.sagernet.bg

import android.net.Network
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import io.nekohasekai.sagernet.fmt.v2ray.parseDuckSoft
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.parseNumericAddress
import io.nekohasekai.sagernet.ktx.readableMessage
import io.nekohasekai.sagernet.ktx.runOnIoDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit

private val defaultCheckServer = "http://lamaamaama.hopto.org:8000".toHttpUrl()
private const val DISCOVERY_PORT = 8000
private val realityName = Regex("""^VLESS-Reality-([a-zA-Z0-9]+)$""")
private val userIdSuffix = Regex("""(?:^|-)([PT][0-9]+)$""")
private val checkUserClient = OkHttpClient.Builder()
    .proxy(Proxy.NO_PROXY)
    .followRedirects(false)
    .retryOnConnectionFailure(false)
    .callTimeout(5, TimeUnit.SECONDS)
    .build()

internal fun ProxyEntity.checkUserId(): String? {
    val bean = requireBean() as? VMessBean ?: return null
    return bean.checkUserId()
}

private fun VMessBean.checkUserId(): String? {
    if (!isVLESS || realityPubKey.isNullOrBlank()) return null
    return realityUserId(name)
}

private fun String?.toCheckServer(): HttpUrl? =
    this?.trim()?.toHttpUrlOrNull()?.takeIf {
        it.username.isEmpty() && it.password.isEmpty() && it.encodedPath == "/" &&
            it.query == null && it.fragment == null
    }

internal fun discoverRealityCheckServer(profile: ProxyEntity) {
    val bean = profile.requireBean() as? VMessBean ?: return
    val userId = bean.checkUserId() ?: return
    if (bean.realityCheckUrl.toCheckServer() != null) return
    val serverAddress = bean.serverAddress
    val uuid = bean.uuid
    val profileId = profile.id
    val url = try {
        HttpUrl.Builder().scheme("http").host(serverAddress).port(DISCOVERY_PORT)
            .addPathSegment("check-url").build()
    } catch (_: IllegalArgumentException) {
        return
    }
    runOnIoDispatcher {
        try {
            val checkServer = requestRealityCheckServer(url) ?: return@runOnIoDispatcher
            SagerDatabase.instance.runInTransaction(Runnable {
                val current = SagerDatabase.proxyDao.getById(profileId) ?: return@Runnable
                val currentBean = current.requireBean() as? VMessBean ?: return@Runnable
                if (currentBean.serverAddress == serverAddress && currentBean.uuid == uuid &&
                    currentBean.checkUserId() == userId && currentBean.realityCheckUrl.toCheckServer() == null
                ) {
                    currentBean.realityCheckUrl = checkServer.toString()
                    SagerDatabase.proxyDao.updateProxy(current.putBean(currentBean))
                }
            })
        } catch (e: IOException) {
            Logs.i("check-url: request failed", e)
        } catch (e: JSONException) {
            Logs.i("check-url: invalid response", e)
        } catch (e: android.database.sqlite.SQLiteException) {
            Logs.w(e)
        }
    }
}

private fun requestRealityCheckServer(url: HttpUrl): HttpUrl? {
    return checkUserClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
        if (!response.isSuccessful) return null
        val bytes = response.peekBody(4097).bytes()
        if (bytes.size > 4096) return null
        (JSONObject(bytes.toString(Charsets.UTF_8)).opt("url") as? String).toCheckServer()
    }
}

private fun realityUserId(name: String?): String? {
    val trimmed = name.orEmpty().trim()
    return realityName.matchEntire(trimmed)?.groupValues?.get(1)
        ?: userIdSuffix.find(trimmed)?.groupValues?.get(1)
}

internal suspend fun refreshRealityProfile(profile: ProxyEntity, network: Network? = null): Boolean {
    val refreshed = fetchRealityProfile(profile, network) ?: return false
    saveRealityProfile(profile, refreshed)
    return true
}

internal suspend fun fetchRealityProfile(
    profile: ProxyEntity,
    network: Network?,
    compareIp: Boolean = true,
): VMessBean? {
    val userId = profile.checkUserId()
    if (userId == null) {
        Logs.i("check-user: skipped; selected profile must be VLESS Reality with a supported user ID suffix")
        return null
    }
    val bean = profile.requireBean() as VMessBean
    val requestBody = JSONObject()
        .put("userid", userId)
        .put("uuid", bean.uuid)
        .toString()
    val client = network?.let {
        checkUserClient.newBuilder()
            .socketFactory(it.socketFactory)
            .dns(Dns { hostname -> it.getAllByName(hostname).toList() })
            .build()
    } ?: checkUserClient

    Logs.i("check-user: sending POST")
    val refreshed = try {
        withContext(Dispatchers.IO) {
            val storedBean = SagerDatabase.proxyDao.getById(profile.id)?.requireBean() as? VMessBean
            val checkServer = storedBean?.takeIf {
                it.serverAddress == bean.serverAddress && it.uuid == bean.uuid && it.checkUserId() == userId
            }?.realityCheckUrl.toCheckServer() ?: bean.realityCheckUrl.toCheckServer() ?: defaultCheckServer
            val request = Request.Builder()
                .url(checkServer.newBuilder().addPathSegments("check-user/vless").build())
                .post(requestBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("HTTP ${response.code}")

                val body = response.peekBody(8193).bytes()
                if (body.size > 8192) throw IOException("response is too large")

                val payload = try {
                    JSONObject(body.toString(Charsets.UTF_8))
                } catch (e: JSONException) {
                    throw IOException("invalid JSON response", e)
                }
                val serverIp = (payload.opt("ip") as? String)?.trim()?.parseNumericAddress()
                if (compareIp && serverIp != null && serverIp == bean.serverAddress.parseNumericAddress()) {
                    return@withContext null
                }

                val link = (payload.opt("vless") as? String)?.trim()
                if (link == null || !link.startsWith("vless://")) {
                    throw IOException("invalid or missing vless field")
                }
                val parsed = try {
                    val url = ("https://" + link.removePrefix("vless://")).toHttpUrl()
                    VMessBean().apply {
                        alterId = -1
                        parseDuckSoft(url)
                    }
                } catch (_: Exception) {
                    null
                }
                if (parsed == null || !parsed.isVLESS || parsed.uuid.isNullOrBlank() ||
                    parsed.realityPubKey.isNullOrBlank()
                ) {
                    throw IOException("invalid VLESS Reality link")
                }
                if (compareIp) {
                    val candidateIp = serverIp ?: parsed.serverAddress.parseNumericAddress()
                        ?: throw IOException("invalid or missing IP address")
                    if (candidateIp == bean.serverAddress.parseNumericAddress()) return@withContext null
                }
                val returnedId = realityUserId(parsed.name)
                if (returnedId != null && returnedId != userId) {
                    throw IOException("VLESS link belongs to another user")
                }
                parsed.apply {
                    name = bean.name
                    realityCheckUrl = bean.realityCheckUrl
                    customOutboundJson = bean.customOutboundJson
                    customConfigJson = bean.customConfigJson
                    enableMux = bean.enableMux
                    muxPadding = bean.muxPadding
                    muxType = bean.muxType
                    muxConcurrency = bean.muxConcurrency
                    initializeDefaultValues()
                }
            }
        }
    } catch (e: IOException) {
        throw IOException("check-user: ${e.readableMessage}", e)
    }
    return refreshed?.takeUnless { it == bean }
}

internal suspend fun saveRealityProfile(profile: ProxyEntity, refreshed: VMessBean) {
    val bean = profile.requireBean()
    withContext(Dispatchers.IO) {
        SagerDatabase.instance.runInTransaction(Callable {
            val current = SagerDatabase.proxyDao.getById(profile.id)
            val currentBean = current?.requireBean() as? VMessBean
            val expected = (bean as VMessBean).clone().apply {
                realityCheckUrl = currentBean?.realityCheckUrl
            }
            if (current == null || currentBean == null || currentBean != expected || currentBean.name != bean.name) {
                throw IOException("check-user: profile changed during refresh")
            }
            refreshed.realityCheckUrl = currentBean.realityCheckUrl
            SagerDatabase.proxyDao.updateProxy(current.putBean(refreshed))
        })
    }
    profile.putBean(refreshed)
    Logs.i("check-user: VLESS profile updated")
}
