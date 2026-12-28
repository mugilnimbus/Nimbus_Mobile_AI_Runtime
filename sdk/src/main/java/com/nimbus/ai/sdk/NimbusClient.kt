package com.nimbus.ai.sdk

import android.content.Context
import android.content.pm.ApplicationInfo
import com.nimbus.ai.api.NimbusApi
import kotlinx.coroutines.flow.Flow

/** Talks to Nimbus AI on this phone. Create one for your app, and [close] it when the app no longer needs the model. */
public interface NimbusClient : AutoCloseable {
    /** Tells whether a request can work now. It never opens a screen. */
    public suspend fun availability(): Availability

    /** The model and its context. It never loads the model. Throws a [NimbusException] without access. */
    public suspend fun status(): NimbusStatus

    /**
     * Sends the whole conversation and gives the answer in pieces. It never throws: the last event is
     * [NimbusEvent.Completed], [NimbusEvent.Failed] or [NimbusEvent.Cancelled]. Stop collecting to cancel.
     */
    public fun respond(request: NimbusRequest): Flow<NimbusEvent>

    /**
     * Turns each input into one vector for search, in the same order. Throws a [NimbusException] if it cannot.
     * A text can find a picture, a sound or a video, because all vectors of one model fit together.
     * @param dimensions 128, 256, 512 or 768.
     * @param priority [Priority.BACKGROUND] for an index, so that it does not delay a search.
     */
    public suspend fun embed(inputs: List<EmbeddingInput>, dimensions: Int = 768, priority: Priority = Priority.INTERACTIVE): Embeddings
}

/** @param target the released Nimbus AI, or [NimbusTarget.dev] in a debug build. */
public fun NimbusClient(context: Context, target: NimbusTarget = NimbusTarget.Release): NimbusClient {
    val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    require(target == NimbusTarget.Release || target.packageName == context.packageName || debuggable) { "Only a debuggable app can use another Nimbus AI than the released one" }
    return BinderNimbusClient(context.applicationContext, target)
}

/** Which Nimbus AI to use, with the key that must have signed it. */
public class NimbusTarget private constructor(internal val packageName: String, internal val certificateSha256: String) {
    public companion object {
        public val Release: NimbusTarget = NimbusTarget(NimbusApi.PACKAGE, NimbusApi.CERTIFICATE_SHA256)

        /** Nimbus AI Dev. Your manifest must also name its package `com.nimbus.ai.runtime.dev` in `queries`. */
        public fun dev(certificateSha256: String): NimbusTarget =
            NimbusTarget("${NimbusApi.PACKAGE}.dev", certificateSha256.lowercase().replace(":", ""))

        /** For the screen of Nimbus AI itself. In another app it finds no server. */
        public fun own(context: Context): NimbusTarget = NimbusTarget(context.packageName, ownCertificate(context))
    }
}

public enum class Availability { READY, NOT_INSTALLED, UNTRUSTED_SERVER, UPDATE_REQUIRED, CANNOT_START, ACCESS_REQUIRED }

public data class NimbusStatus(
    val appVersion: String,
    /** False if the person has not installed a model. */
    val ready: Boolean,
    val modelId: String?,
    val modelName: String?,
    val loaded: Boolean,
    /** `text`, `image` and `audio`. The list can grow. */
    val inputs: Set<String>,
    val contextTokens: Int,
    val embeddings: Boolean,
    /** What the person allowed your app. */
    val granted: Set<Permission> = emptySet()
)

/** @param embeddingModelId store it beside your vectors: vectors of different models cannot be compared. */
public class Embeddings(public val vectors: List<FloatArray>, public val embeddingModelId: String, public val dimensions: Int)

public class NimbusException(public val error: NimbusError) : Exception("${error.code}: ${error.message}")
