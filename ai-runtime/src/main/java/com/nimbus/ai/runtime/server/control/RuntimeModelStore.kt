package com.nimbus.ai.runtime.server.control

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import com.nimbus.ai.runtime.CatalogModel
import com.nimbus.ai.runtime.DownloadState
import com.nimbus.ai.runtime.InstalledModel
import com.nimbus.ai.runtime.ModelCapability
import com.nimbus.ai.runtime.RECOMMENDED_MODEL
import com.nimbus.ai.runtime.automaticDefault
import com.nimbus.ai.runtime.downloadBecomesDefault
import com.nimbus.ai.runtime.isCompatibleRuntimeModelName
import com.nimbus.ai.runtime.isEmbedding
import com.nimbus.ai.runtime.isRetiredPack
import com.nimbus.ai.runtime.publicModels
import com.nimbus.ai.runtime.readableSize
import com.nimbus.ai.runtime.shouldRetryModelVerification
import com.nimbus.ai.runtime.control.installedModel
import com.nimbus.ai.runtime.control.toJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

/** Where LiteRT-LM keeps its prepared data. Each file name starts with the name of the model file. */
internal fun chatCache(context: Context) = File(context.cacheDir, "litertlm")
internal fun embeddingCache(context: Context) = File(context.cacheDir, "litertlm-embedding")
private fun engineCaches(context: Context) = listOf(chatCache(context), embeddingCache(context))

class DownloadStillFinalizingException(message: String) : IllegalStateException(message)

class RuntimeModelStore(private val context: Context) {
    private val directory = (context.getExternalFilesDir("models") ?: File(context.filesDir, "models")).apply { mkdirs() }
    private val preferences = context.getSharedPreferences("runtime_models_v2", Context.MODE_PRIVATE)
    private val downloads = context.getSystemService(DownloadManager::class.java)

    fun installed(): List<InstalledModel> {
        migrateLegacyPrivateModel()
        val decoded = decodeIndex()
        val repaired = decoded.map { installed ->
            publicModels.firstOrNull { installed.fileName == "${it.id}${it.fileExtension}" }
                ?.let { catalog -> installed.copy(id = catalog.id) }
                ?: installed
        }.distinctBy { it.id }
        if (repaired != decoded) writeIndex(repaired)
        return repaired.filter { File(directory, it.fileName).isFile }
    }
    fun active(): InstalledModel? = preferences.getString("active_id", null)?.let { id -> installed().firstOrNull { it.id == id } }
    fun fileFor(model: InstalledModel) = File(directory, model.fileName)

    /**
     * True if the file is still the one that was checked when it was installed. It reads the whole file again only
     * after its size or its time changed, which takes about 3 s for 3.5 GB. Call it off the main thread.
     */
    @Synchronized fun intact(model: InstalledModel): Boolean {
        val file = fileFor(model)
        val now = factsKey(file)
        if (preferences.getString(CHECKED + model.id, null) == now) return true
        if (isDamaged(model)) return false
        val good = file.isFile && file.length() == model.bytes && sha256(file).equals(model.sha256, true)
        preferences.edit().putString((if (good) CHECKED else DAMAGED) + model.id, now).apply()
        return good
    }

    /** True if [intact] found the file changed and nobody replaced it since. */
    fun isDamaged(model: InstalledModel): Boolean = preferences.getString(DAMAGED + model.id, null) == factsKey(fileFor(model))

    private fun factsKey(file: File) = adoptionKey(file.name, FileFacts(file.length(), file.lastModified()))

    val usableBytes: Long get() = directory.usableSpace

    fun activate(id: String): InstalledModel {
        val model = installed().firstOrNull { it.id == id } ?: error("That model is no longer installed")
        require(!model.isEmbedding) { "${model.name} makes embeddings for apps; it cannot be the chat model" }
        require(!model.isRetiredPack) { "${model.name} is not used any more; it cannot be the chat model" }
        preferences.edit().putString("active_id", id).apply()
        return model
    }

    /** Removes the parts of a copy or a download that ended with the process. They can take 3.5 GB. Call it before new work starts. */
    fun removeLeftovers() {
        val downloading = pending()?.let { "${it.modelId}.downloading" }
        directory.listFiles { file -> file.name.endsWith(".importing") || (file.name.endsWith(".downloading") && file.name != downloading) }?.forEach(File::delete)
    }

    /** Copies a model file into the library and makes it the default. Closes nothing: the caller owns [input]. */
    suspend fun import(name: String, input: InputStream): Result<InstalledModel> = withContext(Dispatchers.IO) {
        runCatching {
            val displayName = name.take(160)
            require(isCompatibleRuntimeModelName(displayName)) { "Choose a LiteRT-LM .litertlm model" }
            val id = "import-${UUID.randomUUID()}"
            val temp = File(directory, "$id.importing")
            val digest = MessageDigest.getInstance("SHA-256")
            val total = copyValidated(input, temp, digest)
            val finalFile = File(directory, "$id.litertlm")
            require(temp.renameTo(finalFile)) { "The imported model could not be installed" }
            val model = InstalledModel(id, displayName.removeSuffix(".litertlm"), finalFile.name, total,
                digest.digest().toHex(), setOf(ModelCapability.TEXT), 4096, "Imported model", "Local file")
            saveModel(model)
            activate(model.id)
        }.onFailure { directory.listFiles { f -> f.name.endsWith(".importing") }?.forEach(File::delete) }
    }

    fun startDownload(model: CatalogModel): DownloadState {
        require(installed().none { it.id == model.id }) { "That model is already installed" }
        require(usableBytes >= model.expectedBytes + STORAGE_RESERVE_BYTES) {
            "Not enough free storage. Keep at least ${readableSize(model.expectedBytes + STORAGE_RESERVE_BYTES)} free."
        }
        pending()?.let { error("Finish or cancel the current model download first") }
        val target = File(directory, "${model.id}.downloading").also(File::delete)
        val request = DownloadManager.Request(Uri.parse(model.url))
            .setTitle(model.title)
            .setDescription("Downloading model for Nimbus AI")
            .setMimeType("application/octet-stream")
            .setAllowedOverMetered(true).setAllowedOverRoaming(false)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(context, "models", target.name)
        val id = downloads.enqueue(request)
        preferences.edit().putLong("download_id", id).putString("download_model", model.id).apply()
        return DownloadState(model.id, id, 0, model.expectedBytes, DownloadManager.STATUS_PENDING, 0)
    }

    fun pending(): DownloadState? {
        val downloadId = preferences.getLong("download_id", -1L).takeIf { it >= 0 } ?: return null
        val modelId = preferences.getString("download_model", null) ?: return null
        downloads.query(DownloadManager.Query().setFilterById(downloadId))?.use { cursor ->
            if (!cursor.moveToFirst()) return null
            fun value(column: String) = cursor.getLong(cursor.getColumnIndexOrThrow(column))
            return DownloadState(modelId, downloadId, value(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR),
                value(DownloadManager.COLUMN_TOTAL_SIZE_BYTES), value(DownloadManager.COLUMN_STATUS).toInt(),
                value(DownloadManager.COLUMN_REASON).toInt())
        }
        return null
    }

    suspend fun finishDownload(state: DownloadState): Result<InstalledModel> = withContext(Dispatchers.IO) {
        runCatching {
            require(state.status == DownloadManager.STATUS_SUCCESSFUL) { "The download has not completed" }
            val catalog = publicModels.firstOrNull { it.id == state.modelId } ?: error("Unknown catalog model")
            val temp = File(directory, "${catalog.id}.downloading")
            require(temp.isFile && temp.length() >= MIN_MODEL_BYTES) { "The downloaded model is incomplete" }
            require(temp.length() <= MAX_MODEL_BYTES) { "The model exceeds the 4 GB library limit" }
            val sha = sha256(temp)
            catalog.sha256?.let { expected ->
                if (!sha.equals(expected, true) && shouldRetryModelVerification(
                        System.currentTimeMillis(), temp.lastModified(), DOWNLOAD_FINALIZE_GRACE_MS
                    )) {
                    throw DownloadStillFinalizingException("Android is still finalizing the downloaded file")
                }
                require(sha.equals(expected, true)) { "Model fingerprint verification failed" }
            }
            val finalFile = File(directory, "${catalog.id}${catalog.fileExtension}").also(File::delete)
            require(temp.renameTo(finalFile)) { "The downloaded model could not be installed" }
            val model = InstalledModel(catalog.id, catalog.title, finalFile.name, finalFile.length(), sha,
                catalog.capabilities, catalog.contextWindow, catalog.license, catalog.source)
            clearPending(); saveModel(model)
            if (downloadBecomesDefault(model, active()?.id, RECOMMENDED_MODEL)) activate(model.id) else model
        }.onFailure { failure ->
            // A completed but invalid file must not be hashed again every second or
            // offered as an installable model. Android may preallocate the final file
            // length before all blocks are flushed, so preserve it during a bounded
            // finalization grace period and retry. Remove only a stable invalid file.
            if (state.status == DownloadManager.STATUS_FAILED ||
                (state.status == DownloadManager.STATUS_SUCCESSFUL && failure !is DownloadStillFinalizingException)) {
                downloads.remove(state.downloadId)
                File(directory, "${state.modelId}.downloading").delete()
                clearPending()
            }
        }
    }

    fun cancelDownload(): Boolean {
        val state = pending() ?: return false
        downloads.remove(state.downloadId)
        File(directory, "${state.modelId}.downloading").delete()
        clearPending()
        return true
    }

    fun delete(id: String): Boolean {
        val model = installed().firstOrNull { it.id == id } ?: return false
        if (model.isRetiredPack) File(directory, RETIRED_PACK_DRAFT).delete()
        val deleted = !fileFor(model).exists() || fileFor(model).delete()
        if (deleted) {
            // The engine's prepared data for this file. It has 136 MB for Gemma 4 E4B on the GPU and 2.4 GB on the CPU.
            engineCaches(context).flatMap { it.listFiles().orEmpty().toList() }.filter { it.name.startsWith(model.fileName) }.forEach(File::delete)
            val remaining = installed().filterNot { it.id == id }
            writeIndex(remaining)
            preferences.edit().remove(CHECKED + id).remove(DAMAGED + id).apply()
            if (preferences.getString("active_id", null) == id) preferences.edit().putString("active_id", automaticDefault(remaining, RECOMMENDED_MODEL)?.id).apply()
        }
        return deleted
    }

    /**
     * Lists again any catalog model whose file is already in the models folder but missing from the index,
     * for example after a reinstall with the files moved back. A file counts only when its SHA-256 matches
     * the catalog. A file that fails is remembered by name, size and time, so it is not hashed on every start.
     * Reads whole files: call off the main thread. Returns the models it added.
     */
    @Synchronized fun adoptVerifiedFiles(): List<InstalledModel> {
        val rejected = preferences.getStringSet("adopt_rejected", emptySet()).orEmpty()
        val files = directory.listFiles().orEmpty().filter(File::isFile).associate { it.name to FileFacts(it.length(), it.lastModified()) }
        val candidates = adoptionCandidates(publicModels, decodeIndex().map { it.id }.toSet(), files, rejected)
        val adopted = mutableListOf<InstalledModel>()
        val newlyRejected = mutableSetOf<String>()
        candidates.forEach { catalog ->
            val file = File(directory, "${catalog.id}${catalog.fileExtension}")
            val sha = sha256(file)
            if (!sha.equals(catalog.sha256, true)) { newlyRejected += adoptionKey(file.name, FileFacts(file.length(), file.lastModified())); return@forEach }
            val model = InstalledModel(catalog.id, catalog.title, file.name, file.length(), sha,
                catalog.capabilities, catalog.contextWindow, catalog.license, catalog.source)
            saveModel(model)
            adopted += model
        }
        if (newlyRejected.isNotEmpty()) preferences.edit().putStringSet("adopt_rejected", rejected + newlyRejected).apply()
        if (preferences.getString("active_id", null) == null) {
            automaticDefault(adopted, RECOMMENDED_MODEL)?.let { preferences.edit().putString("active_id", it.id).apply() }
        }
        return adopted
    }

    /** The checksum of the file was calculated just before. */
    private fun saveModel(model: InstalledModel) {
        preferences.edit().putString(CHECKED + model.id, factsKey(fileFor(model))).remove(DAMAGED + model.id).apply()
        writeIndex(installed().filterNot { it.id == model.id } + model)
    }

    /** Runtime 2.x kept its active model in private storage. Preserve that model as
     * a transparent local import instead of silently orphaning hundreds of MB when
     * upgrading to the multi-model store. Its provenance and license stay unknown;
     * callers can inspect that metadata and choose a curated replacement later. */
    private fun migrateLegacyPrivateModel() {
        if (preferences.getBoolean("legacy_private_model_checked", false)) return
        val legacy = File(context.filesDir, "models/active.litertlm")
        if (!legacy.isFile || legacy.length() !in MIN_MODEL_BYTES..MAX_MODEL_BYTES) {
            preferences.edit().putBoolean("legacy_private_model_checked", true).apply()
            return
        }
        runCatching {
            val digest = sha256(legacy)
            val id = "legacy-${digest.take(16)}"
            val target = File(directory, "$id.litertlm")
            if (!target.isFile || target.length() != legacy.length()) legacy.copyTo(target, overwrite = true)
            val model = InstalledModel(
                id = id,
                name = "Migrated Runtime 2.x text model",
                fileName = target.name,
                bytes = target.length(),
                sha256 = digest,
                capabilities = setOf(ModelCapability.TEXT),
                contextWindow = 16_384,
                license = "Unknown",
                source = "Runtime 2.x private model"
            )
            val current = decodeIndex()
            if (current.none { it.id == id }) writeIndex(current + model)
            if (preferences.getString("active_id", null) == null) preferences.edit().putString("active_id", id).apply()
            preferences.edit().putBoolean("legacy_private_model_checked", true).apply()
        }
    }

    private fun decodeIndex(): List<InstalledModel> = runCatching {
        val array = JSONArray(preferences.getString("index", "[]"))
        (0 until array.length()).map { i ->
            installedModel(array.getJSONObject(i))
        }
    }.getOrDefault(emptyList())

    private fun writeIndex(models: List<InstalledModel>) {
        preferences.edit().putString("index", JSONArray(models.map { it.toJson() }).toString()).apply()
    }

    private fun clearPending() = preferences.edit().remove("download_id").remove("download_model").apply()

    private fun copyValidated(input: InputStream, outputFile: File, digest: MessageDigest): Long {
        var total = 0L
        val signature = java.io.ByteArrayOutputStream()
        outputFile.outputStream().buffered().use { output ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val read = input.read(buffer); if (read < 0) break
                if (total < MODEL_SIGNATURE.size) signature.write(buffer, 0, minOf(read, MODEL_SIGNATURE.size - total.toInt()))
                total += read; require(total <= MAX_MODEL_BYTES) { "The model exceeds the 4 GB library limit" }
                digest.update(buffer, 0, read); output.write(buffer, 0, read)
            }
        }
        require(total >= MIN_MODEL_BYTES) { "That file is too small to be a LiteRT-LM model" }
        // LiteRT-LM ends the whole process when it opens a file that is not a model.
        require(hasModelSignature(signature.toByteArray())) { "That file is not a LiteRT-LM model" }
        return total
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) { val read = input.read(buffer); if (read < 0) break; digest.update(buffer, 0, read) }
        }
        return digest.digest().toHex()
    }
    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    companion object {
        private const val CHECKED = "checked_"
        private const val DAMAGED = "damaged_"
        const val MIN_MODEL_BYTES = 10L * 1024L * 1024L
        const val MAX_MODEL_BYTES = 4L * 1024L * 1024L * 1024L
        const val STORAGE_RESERVE_BYTES = 512L * 1024L * 1024L
        /** The second file of the NPU pack that versions 1.1 and 1.2 installed. */
        private const val RETIRED_PACK_DRAFT = "gemma-4-e2b-it-npu-mtp.gguf"
        const val DOWNLOAD_FINALIZE_GRACE_MS = 2L * 60L * 1000L
    }
}

private val MODEL_SIGNATURE = "LITERTLM".toByteArray()

/** Every .litertlm file starts with the same eight bytes. */
internal fun hasModelSignature(start: ByteArray) = start.contentEquals(MODEL_SIGNATURE)

internal data class FileFacts(val bytes: Long, val modifiedMillis: Long)

internal fun adoptionKey(name: String, facts: FileFacts) = "$name:${facts.bytes}:${facts.modifiedMillis}"

/** Catalog models whose final file is in the folder, not yet indexed, the right size range, and not rejected before. */
internal fun adoptionCandidates(
    catalog: List<CatalogModel>,
    indexedIds: Set<String>,
    files: Map<String, FileFacts>,
    rejected: Set<String>
): List<CatalogModel> = catalog.filter { model ->
    val name = "${model.id}${model.fileExtension}"
    val facts = files[name] ?: return@filter false
    model.sha256 != null && model.id !in indexedIds &&
        facts.bytes in RuntimeModelStore.MIN_MODEL_BYTES..RuntimeModelStore.MAX_MODEL_BYTES &&
        adoptionKey(name, facts) !in rejected
}
