package com.nimbus.ai.runtime

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom

/** What an app may do through the local endpoint. */
enum class EndpointScope(val label: String) {
    CHAT("Chat with the model"),
    VISION("Send images"),
    AUDIO("Send audio"),
    EMBEDDINGS("Create embeddings"),
    SESSIONS("Keep conversations on the phone")
}

/** One app's access. Only the token's SHA-256 hash is stored. */
data class EndpointGrant(
    val packageName: String,
    val appLabel: String,
    val certificateSha256: String,
    val uid: Int,
    val scopes: Set<EndpointScope>,
    val tokenHash: String,
    val expiresAtMillis: Long,
    val requestsPerMinute: Int = 30
)

class EndpointTokenStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("endpoint_grants", Context.MODE_PRIVATE)

    fun grants(): List<EndpointGrant> = synchronized(LOCK) {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        runCatching { JSONArray(raw) }.getOrNull()?.let { array -> (0 until array.length()).mapNotNull { array.optJSONObject(it)?.toGrant() } }.orEmpty()
    }

    /** Issues a new token for [packageName]. The plain token is returned once and never stored. */
    fun issue(packageName: String, scopes: Set<EndpointScope>, nowMillis: Long = System.currentTimeMillis()): Pair<String, EndpointGrant> = synchronized(LOCK) {
        val identity = appIdentity(context, packageName) ?: throw RuntimeSessionException("UNKNOWN_APP", "The app is not installed")
        val token = newEndpointToken()
        val grant = EndpointGrant(
            packageName = packageName,
            appLabel = identity.label,
            certificateSha256 = identity.certificateSha256,
            uid = identity.uid,
            scopes = scopes,
            tokenHash = sha256Hex(token),
            expiresAtMillis = nowMillis + TOKEN_LIFETIME_MILLIS
        )
        save(grants().filterNot { it.packageName == packageName } + grant)
        token to grant
    }

    /** The grant for [token], if it is valid, unexpired, and its app is still the same installed app. */
    fun verify(token: String, nowMillis: Long = System.currentTimeMillis()): EndpointGrant? {
        val hash = sha256Hex(token)
        val grant = grants().firstOrNull { MessageDigest.isEqual(it.tokenHash.toByteArray(), hash.toByteArray()) } ?: return null
        if (grant.expiresAtMillis <= nowMillis) return null
        val identity = appIdentity(context, grant.packageName) ?: return null.also { revoke(grant.packageName) }
        if (identity.certificateSha256 != grant.certificateSha256 || identity.uid != grant.uid) return null.also { revoke(grant.packageName) }
        return grant
    }

    fun revoke(packageName: String) = synchronized(LOCK) { save(grants().filterNot { it.packageName == packageName }) }

    private fun save(grants: List<EndpointGrant>) {
        prefs.edit().putString(KEY, JSONArray(grants.map { it.toJson() }).toString()).commit()
    }

    private fun EndpointGrant.toJson() = JSONObject()
        .put("package", packageName).put("label", appLabel).put("cert", certificateSha256).put("uid", uid)
        .put("scopes", JSONArray(scopes.map { it.name })).put("hash", tokenHash).put("expires", expiresAtMillis)
        .put("rpm", requestsPerMinute)

    private fun JSONObject.toGrant(): EndpointGrant? = runCatching {
        val names = optJSONArray("scopes") ?: JSONArray()
        EndpointGrant(
            packageName = getString("package"), appLabel = optString("label"), certificateSha256 = getString("cert"),
            uid = getInt("uid"), scopes = (0 until names.length()).mapNotNull { runCatching { EndpointScope.valueOf(names.getString(it)) }.getOrNull() }.toSet(),
            tokenHash = getString("hash"), expiresAtMillis = getLong("expires"), requestsPerMinute = optInt("rpm", 30)
        )
    }.getOrNull()

    companion object {
        private const val KEY = "grants"
        private val LOCK = Any()
        const val TOKEN_LIFETIME_MILLIS = 24L * 60 * 60 * 1000
    }
}

data class AppIdentity(val uid: Int, val label: String, val certificateSha256: String)

fun appIdentity(context: Context, packageName: String): AppIdentity? = runCatching {
    val pm = context.packageManager
    val info = if (Build.VERSION.SDK_INT >= 28) pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
    else @Suppress("DEPRECATION") pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
    val signers = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners?.map { it.toByteArray() }.orEmpty()
    else @Suppress("DEPRECATION") info.signatures?.map { it.toByteArray() }.orEmpty()
    if (signers.isEmpty()) return null
    AppIdentity(
        uid = info.applicationInfo!!.uid,
        label = pm.getApplicationLabel(info.applicationInfo!!).toString(),
        certificateSha256 = signerSetDigest(signers)
    )
}.getOrNull()

/**
 * One digest for all of an app's signers, so an app with several signers is matched on all of them.
 * With one signer it equals that signer's SHA-256, so grants made before this change stay valid.
 */
internal fun signerSetDigest(signers: List<ByteArray>): String =
    signers.map(::sha256Hex).sorted().let { if (it.size == 1) it.single() else sha256Hex(it.joinToString(":")) }

internal fun newEndpointToken(): String {
    val bytes = ByteArray(32).also(SecureRandom()::nextBytes)
    return "nrt_" + Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
}

internal fun sha256Hex(value: String): String = sha256Hex(value.toByteArray())
internal fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/**
 * Browser protection for a loopback server. A web page cannot call the endpoint because
 * browsers send an Origin header, and DNS rebinding sends a foreign Host header.
 */
internal fun loopbackRequestAllowed(host: String?, origin: String?, port: Int): Boolean =
    origin == null && host != null && host.lowercase() in setOf("127.0.0.1:$port", "localhost:$port")

/** The limit protects the model, so only requests that give it work count; status checks and closing a chat do not. */
internal fun countsTowardRateLimit(method: String): Boolean = method == "POST"

/** A fixed one-minute window per app. */
internal class RequestRateLimiter {
    private val windows = HashMap<String, Pair<Long, Int>>()

    @Synchronized
    fun allow(key: String, perMinute: Int, nowMillis: Long): Boolean {
        val minute = nowMillis / 60_000
        val (windowMinute, count) = windows[key] ?: (minute to 0)
        val next = if (windowMinute == minute) count + 1 else 1
        windows[key] = minute to next
        return next <= perMinute
    }
}
