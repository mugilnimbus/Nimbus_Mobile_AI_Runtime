package com.nimbus.ai.runtime.server.access

import android.content.Context
import android.content.pm.PackageManager
import java.security.MessageDigest

/** An installed app as Android reports it. [key] is one digest for all of its signers. */
internal data class AppIdentity(val packageName: String, val uid: Int, val key: String, val label: String)

/** Null if the app is not installed or has no signature. */
internal fun appIdentity(context: Context, packageName: String): AppIdentity? = runCatching {
    val packages = context.packageManager
    val info = packages.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
    val signers = info.signingInfo?.apkContentsSigners
    if (signers.isNullOrEmpty()) return null
    val app = info.applicationInfo ?: return null
    AppIdentity(packageName, app.uid, signerSetDigest(signers.map { it.toByteArray() }), plainLine(packages.getApplicationLabel(app).toString(), 60).ifEmpty { packageName })
}.getOrNull()

/** Android cannot tell two packages apart that share one user ID. */
internal fun sharesUserId(context: Context, uid: Int): Boolean = context.packageManager.getPackagesForUid(uid)?.size != 1

/** With one signer this is the SHA-256 of its certificate. The format is the one of 1.x, so its grants stay valid. */
internal fun signerSetDigest(signers: List<ByteArray>): String =
    signers.map(::sha256Hex).sorted().let { if (it.size == 1) it.single() else sha256Hex(it.joinToString(":").toByteArray()) }

internal fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/** Text from another app as one short line, without marks that could reorder or hide the words around it. */
internal fun plainLine(text: String, longest: Int): String = text.take(longest * 4)
    .map { if (it.isWhitespace() || it.isISOControl()) ' ' else it }
    .filter { Character.getType(it) != Character.FORMAT.toInt() }
    .joinToString("").replace(Regex(" +"), " ").trim().take(longest)
