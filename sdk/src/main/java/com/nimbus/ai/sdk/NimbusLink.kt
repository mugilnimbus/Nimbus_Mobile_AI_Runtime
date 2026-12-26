package com.nimbus.ai.sdk

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import com.nimbus.ai.api.INimbusService
import com.nimbus.ai.api.NimbusApi
import com.nimbus.ai.api.NimbusErrorCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.security.MessageDigest

/** The connection to the genuine Nimbus AI. It is made again after the server stopped. */
internal class NimbusLink(private val context: Context, private val target: NimbusTarget) {
    private class Bound(val service: INimbusService, val connection: ServiceConnection)

    private val opening = Mutex()
    @Volatile private var bound: Bound? = null
    @Volatile private var closed = false

    /** A checked connection. Throws a [NimbusException] with the reason if there is none. */
    suspend fun open(): INimbusService = opening.withLock {
        if (closed) fail(NimbusErrorCode.CANNOT_START, "This client is closed")
        // A paused app hears late that the server stopped, and isBinderAlive only repeats what it heard. So ask the server.
        bound?.let { if (it.service.asBinder().pingBinder()) return it.service else drop(it) }
        checkGenuine()
        val made = bind()
        // The app could have been replaced between the check and the connection.
        try {
            checkGenuine()
            val version = withContext(Dispatchers.IO) { JSONObject(made.service.info).optInt("apiVersion") }
            if (version < NimbusApi.VERSION) fail(NimbusErrorCode.API_NOT_SUPPORTED, "Nimbus AI is too old for this SDK")
        } catch (error: Exception) {
            unbind(made.connection)
            throw if (error is NimbusException || error is kotlinx.coroutines.CancellationException) error
            else NimbusException(sdkError(NimbusErrorCode.CANNOT_START, "Nimbus AI stopped while it started"))
        }
        bound = made
        made.service
    }

    /** Android's own restart is refused on some phones, so a dead connection is dropped and made again. */
    fun lost(service: INimbusService) {
        bound?.takeIf { it.service.asBinder() === service.asBinder() }?.let(::drop)
    }

    fun close() {
        closed = true
        bound?.let(::drop)
    }

    private fun drop(old: Bound) {
        if (bound === old) bound = null
        unbind(old.connection)
    }

    private fun unbind(connection: ServiceConnection) {
        runCatching { context.unbindService(connection) }
    }

    private suspend fun bind(): Bound {
        val arrived = CompletableDeferred<IBinder?>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) { arrived.complete(service) }
            override fun onServiceDisconnected(name: ComponentName) = Unit
            override fun onBindingDied(name: ComponentName) { arrived.complete(null) }
            override fun onNullBinding(name: ComponentName) { arrived.complete(null) }
        }
        val intent = Intent(NimbusApi.ACTION_SERVE).setPackage(target.packageName)
        try {
            val known = context.bindService(intent, connection, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
            // An older Nimbus AI has no such service.
            if (!known) fail(NimbusErrorCode.API_NOT_SUPPORTED, "Nimbus AI is too old for this SDK")
            val binder = withTimeoutOrNull(QUICK_MS) { arrived.await() } ?: awake { withTimeoutOrNull(CONNECT_MS - QUICK_MS) { arrived.await() } } ?: fail(NimbusErrorCode.CANNOT_START, "The phone did not start Nimbus AI")
            return Bound(INimbusService.Stub.asInterface(binder), connection)
        } catch (error: Exception) {
            unbind(connection)
            throw if (error is SecurityException) NimbusException(sdkError(NimbusErrorCode.CANNOT_START, "The phone refused the connection")) else error
        }
    }

    /**
     * Some phones freeze Nimbus AI as a whole while its screen is in the background. A server process that starts then
     * is frozen from its first moment. A connection to the process of the screen ends that.
     */
    private suspend fun <T> awake(action: suspend () -> T): T {
        val nothing = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) = Unit
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        runCatching { context.bindService(Intent(NimbusApi.ACTION_WAKE).setPackage(target.packageName), nothing, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT) }
        try { return action() } finally { unbind(nothing) }
    }

    private fun checkGenuine() {
        val packages = context.packageManager
        try {
            packages.getPackageInfo(target.packageName, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            fail(NimbusErrorCode.NOT_INSTALLED, "Nimbus AI is not installed")
        }
        if (!isGenuine(context, target)) fail(NimbusErrorCode.UNTRUSTED_SERVER, "The installed app is not signed by Nimbus AI")
    }

    private fun fail(code: String, message: String): Nothing = throw NimbusException(sdkError(code, message))

    private companion object {
        const val CONNECT_MS = 10_000L
        /** A stopped server connects in about 0.1 s. */
        const val QUICK_MS = 500L
    }
}

/** True if the installed app has the key of [target]. */
internal fun isGenuine(context: Context, target: NimbusTarget): Boolean {
    val packages = context.packageManager
    if (Build.VERSION.SDK_INT >= 28) {
        val digest = target.certificateSha256.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        return packages.hasSigningCertificate(target.packageName, digest, PackageManager.CERT_INPUT_SHA256)
    }
    return try {
        @Suppress("DEPRECATION")
        val signature = packages.getPackageInfo(target.packageName, PackageManager.GET_SIGNATURES).signatures?.singleOrNull()
        signature != null && sha256(signature.toByteArray()) == target.certificateSha256
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }
}

private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/** The key that signed the app that runs this code. */
internal fun ownCertificate(context: Context): String {
    val packages = context.packageManager
    val signatures = if (Build.VERSION.SDK_INT >= 28) packages.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
    else @Suppress("DEPRECATION") packages.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures
    return sha256(requireNotNull(signatures?.firstOrNull()) { "This app has no signature" }.toByteArray())
}
