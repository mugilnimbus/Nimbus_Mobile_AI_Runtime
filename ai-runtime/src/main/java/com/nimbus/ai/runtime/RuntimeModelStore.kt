package com.nimbus.ai.runtime

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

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
                ?.let { catalog -> installed.copy(id = catalog.id, accelerates = catalog.accelerates) }
                ?: installed
        }.distinctBy { it.id }
        if (repaired != decoded) writeIndex(repaired)
        return repaired.filter { File(directory, it.fileName).isFile }
    }
    fun active(): InstalledModel? = preferences.getString("active_id", null)?.let { id -> installed().firstOrNull { it.id == id } }
    fun fileFor(model: InstalledModel) = File(directory, model.fileName)

    /** The installed NPU pack that runs [model]'s text turns, or null. */
    fun npuPackFor(model: InstalledModel): InstalledModel? = installed().firstOrNull { it.accelerates == model.id }

    /** Fetches [pack]'s missing companion file. Network work: call off the main thread. */
    fun repairCompanion(pack: InstalledModel): Result<Unit> = runCatching {
        publicModels.firstOrNull { it.id == pack.id }?.companion?.let { fetchCompanion(it) }
    }

    /** The second file of a catalog model, such as an NPU pack's MTP draft model. */
    fun companionFor(model: InstalledModel): File? =
        publicModels.firstOrNull { it.id == model.id }?.companion?.let { File(directory, it.fileName) }
    val usableBytes: Long get() = directory.usableSpace

    fun activate(id: String): InstalledModel {
        val model = installed().firstOrNull { it.id == id } ?: error("That model is no longer installed")
        require(!model.isEmbedding) { "${model.name} makes embeddings for apps; it cannot be the chat model" }
        require(!model.isNpuPack) { "${model.name} speeds up another model on the NPU; it cannot be the chat model" }
        preferences.edit().putString("active_id", id).apply()
        return model
    }

    suspend fun import(uri: Uri): Result<InstalledModel> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val displayName = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }?.take(160) ?: "imported.litertlm"
            require(isCompatibleRuntimeModelName(displayName)) { "Choose a LiteRT-LM .litertlm model" }
            val id = "import-${UUID.randomUUID()}"
            val temp = File(directory, "$id.importing")
            val digest = MessageDigest.getInstance("SHA-256")
            val total = resolver.openInputStream(uri)?.use { input -> copyValidated(input, temp, digest) }
                ?: error("The selected model could not be opened")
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
                catalog.capabilities, catalog.contextWindow, catalog.license, catalog.source, catalog.accelerates)
            clearPending(); saveModel(model)
            // The draft model only speeds up writing; the pack works without it, and the NPU engine fetches it again later.
            catalog.companion?.let { runCatching { fetchCompanion(it) } }
            if (model.isEmbedding || model.isNpuPack) model else activate(model.id)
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
        companionFor(model)?.delete()
        val deleted = !fileFor(model).exists() || fileFor(model).delete()
        if (deleted) {
            val remaining = installed().filterNot { it.id == id }
            writeIndex(remaining)
            if (preferences.getString("active_id", null) == id) preferences.edit().putString("active_id", remaining.firstOrNull { !it.isEmbedding && !it.isNpuPack }?.id).apply()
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
                catalog.capabilities, catalog.contextWindow, catalog.license, catalog.source, catalog.accelerates)
            saveModel(model)
            adopted += model
        }
        if (newlyRejected.isNotEmpty()) preferences.edit().putStringSet("adopt_rejected", rejected + newlyRejected).apply()
        if (preferences.getString("active_id", null) == null) {
            adopted.firstOrNull { !it.isEmbedding && !it.isNpuPack }?.let { preferences.edit().putString("active_id", it.id).apply() }
        }
        return adopted
    }

    private fun saveModel(model: InstalledModel) = writeIndex(installed().filterNot { it.id == model.id } + model)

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
            val item = array.getJSONObject(i)
            val caps = item.getJSONArray("capabilities")
            InstalledModel(item.getString("id"), item.getString("name"), item.getString("file"), item.getLong("bytes"),
                item.optString("sha"), (0 until caps.length()).mapNotNull { runCatching { ModelCapability.valueOf(caps.getString(it)) }.getOrNull() }.toSet(),
                item.optInt("context", 4096), item.optString("license", "Unknown"), item.optString("source", "Unknown"),
                item.optString("accelerates").takeIf { it.isNotBlank() })
        }
    }.getOrDefault(emptyList())

    private fun writeIndex(models: List<InstalledModel>) {
        val array = JSONArray()
        models.forEach { model -> array.put(JSONObject().put("id", model.id).put("name", model.name).put("file", model.fileName)
            .put("bytes", model.bytes).put("sha", model.sha256).put("context", model.contextWindow)
            .put("license", model.license).put("source", model.source).put("accelerates", model.accelerates ?: "")
            .put("capabilities", JSONArray(model.capabilities.map(ModelCapability::name)))) }
        preferences.edit().putString("index", array.toString()).apply()
    }

    /** Downloads a small second file over HTTPS and checks its fingerprint. Kept if already valid. */
    @Synchronized private fun fetchCompanion(companion: CatalogCompanion) {
        val target = File(directory, companion.fileName)
        if (target.isFile && target.length() == companion.bytes && sha256(target).equals(companion.sha256, true)) return
        val temp = File(directory, "${companion.fileName}.downloading").also(File::delete)
        val connection = java.net.URL(companion.url).openConnection() as javax.net.ssl.HttpsURLConnection
        try {
            connection.connectTimeout = 30_000
            connection.readTimeout = 60_000
            require(connection.responseCode == 200) { "The NPU draft model could not be downloaded (HTTP ${connection.responseCode})" }
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            connection.inputStream.use { input ->
                temp.outputStream().buffered().use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        val read = input.read(buffer); if (read < 0) break
                        total += read
                        require(total <= companion.bytes) { "The NPU draft model is larger than expected" }
                        digest.update(buffer, 0, read); output.write(buffer, 0, read)
                    }
                }
            }
            require(digest.digest().toHex().equals(companion.sha256, true)) { "NPU draft model fingerprint verification failed" }
            target.delete()
            require(temp.renameTo(target)) { "The NPU draft model could not be installed" }
        } finally {
            connection.disconnect()
            temp.delete()
        }
    }

    private fun clearPending() = preferences.edit().remove("download_id").remove("download_model").apply()

    private fun copyValidated(input: java.io.InputStream, outputFile: File, digest: MessageDigest): Long {
        var total = 0L
        outputFile.outputStream().buffered().use { output ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val read = input.read(buffer); if (read < 0) break
                total += read; require(total <= MAX_MODEL_BYTES) { "The model exceeds the 4 GB library limit" }
                digest.update(buffer, 0, read); output.write(buffer, 0, read)
            }
        }
        require(total >= MIN_MODEL_BYTES) { "That file is too small to be a LiteRT-LM model" }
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
        const val MIN_MODEL_BYTES = 10L * 1024L * 1024L
        const val MAX_MODEL_BYTES = 4L * 1024L * 1024L * 1024L
        const val STORAGE_RESERVE_BYTES = 512L * 1024L * 1024L
        const val DOWNLOAD_FINALIZE_GRACE_MS = 2L * 60L * 1000L
    }
}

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
