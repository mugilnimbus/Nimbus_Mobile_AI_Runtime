package com.nimbus.ai.sdk

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContract
import com.nimbus.ai.api.NimbusApi

/** What the person can allow your app. */
public enum class Permission { CHAT, IMAGES, AUDIO, EMBEDDINGS }

/** @param reason why your app needs the model, at most 200 characters. The Allow screen shows it as your words. */
public data class AccessRequest(val permissions: Set<Permission> = setOf(Permission.CHAT), val reason: String? = null) {
    init {
        require(permissions.isNotEmpty()) { "Name at least one permission" }
        require(reason == null || reason.length <= NimbusApi.MAX_REASON_CHARACTERS) { "The reason has at most ${NimbusApi.MAX_REASON_CHARACTERS} characters" }
    }
}

/**
 * Opens the Allow screen of Nimbus AI. The result holds everything that your app may do now, or nothing if the person
 * refused or the genuine Nimbus AI is not installed. After a refusal, wait until the person asks for the feature again.
 */
public class NimbusAccessContract(private val target: NimbusTarget = NimbusTarget.Release) : ActivityResultContract<AccessRequest, Set<Permission>>() {
    override fun createIntent(context: Context, input: AccessRequest): Intent = Intent(NimbusApi.ACTION_ALLOW_APP).setPackage(target.packageName)
        .putExtra(NimbusApi.EXTRA_PERMISSIONS, input.permissions.map { it.name }.toTypedArray())
        .putExtra(NimbusApi.EXTRA_REASON, input.reason)

    /** Opens nothing if the installed app is not the genuine one, or has no Allow screen yet. */
    override fun getSynchronousResult(context: Context, input: AccessRequest): SynchronousResult<Set<Permission>>? {
        val known = isGenuine(context, target) && createIntent(context, input).resolveActivity(context.packageManager) != null
        return if (known) null else SynchronousResult(emptySet())
    }

    override fun parseResult(resultCode: Int, intent: Intent?): Set<Permission> =
        if (resultCode == Activity.RESULT_OK) permissions(intent?.getStringArrayExtra(NimbusApi.EXTRA_GRANTED)?.asList().orEmpty()) else emptySet()
}

/** A newer Nimbus AI can name permissions that this SDK does not know. */
internal fun permissions(names: Collection<String>): Set<Permission> = Permission.entries.filterTo(linkedSetOf()) { it.name in names }
