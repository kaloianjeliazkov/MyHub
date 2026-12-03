package dev.myhub.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.work.*
import dev.myhub.MyHubApp
import dev.myhub.banking.EbJson
import dev.myhub.banking.StoredTx
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.*
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/** One backup file: everything MyHub knows, as readable JSON. No password (by choice). */
@Serializable
data class BackupFile(
    val format: String = FORMAT,
    val version: Int = 1,
    val createdAt: Long = System.currentTimeMillis(),
    val appVersion: String? = null,
    val banking: JsonElement? = null,
    val transactions: JsonElement? = null,
    val cars: JsonElement? = null,
    val reminders: JsonElement? = null,
) {
    companion object { const val FORMAT = "myhub-backup" }
}

/** What a backup contains, shown before restoring. */
data class BackupSummary(
    val createdAt: Long,
    val banks: Int,
    val transactions: Int,
    val budgets: Int,
    val cars: Int,
    val carDates: Int,
    val reminders: Int,
    val oldestTx: String?,
)

@Serializable
data class BackupSettings(
    /** Folder (SAF tree uri) for automatic weekly backups; null = off */
    val folderUri: String? = null,
    val folderName: String? = null,
    val lastBackupAt: Long? = null,
    val lastAutoBackupAt: Long? = null,
    val lastError: String? = null,
)

private val Context.backupStore by preferencesDataStore(name = "backup")
private val BJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = false }

class BackupRepository(private val context: Context) {
    private val key = stringPreferencesKey("settings")
    private fun decode(raw: String?) =
        raw?.let { runCatching { BJson.decodeFromString(BackupSettings.serializer(), it) }.getOrNull() } ?: BackupSettings()

    val settings: Flow<BackupSettings> = context.backupStore.data.map { decode(it[key]) }
    suspend fun current() = settings.first()
    private suspend fun update(f: (BackupSettings) -> BackupSettings) {
        context.backupStore.edit { it[key] = BJson.encodeToString(BackupSettings.serializer(), f(decode(it[key]))) }
    }

    fun fileName(date: LocalDate = LocalDate.now()) = "MyHub-backup-$date.json"

    // ---------- build / read ----------

    suspend fun build(): String {
        val g = MyHubApp.graph
        val txs = g.banking.transactions.exportAll()
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        val file = BackupFile(
            appVersion = version,
            banking = Json.parseToJsonElement(g.banking.exportState()),
            transactions = EbJson.encodeToJsonElement(ListSerializer(StoredTx.serializer()), txs),
            cars = Json.parseToJsonElement(g.cars.exportRaw()),
            reminders = Json.parseToJsonElement(g.reminders.exportRaw()),
        )
        return BJson.encodeToString(BackupFile.serializer(), file)
    }

    fun parse(text: String): BackupFile {
        val f = runCatching { BJson.decodeFromString(BackupFile.serializer(), text) }
            .getOrElse { throw IllegalArgumentException("This isn't a MyHub backup file.") }
        require(f.format == BackupFile.FORMAT) { "This isn't a MyHub backup file." }
        require(f.version <= 1) { "This backup is from a newer MyHub. Update the app first." }
        return f
    }

    fun summarize(f: BackupFile): BackupSummary {
        val b = f.banking as? JsonObject
        fun JsonElement?.count(): Int = when (this) {
            is JsonArray -> size
            is JsonObject -> size
            else -> 0
        }
        val txs = f.transactions as? JsonArray
        val cars = (f.cars as? JsonObject)?.get("cars") as? JsonArray
        return BackupSummary(
            createdAt = f.createdAt,
            banks = b?.get("connections").count(),
            transactions = txs?.size ?: 0,
            budgets = b?.get("budgets").count(),
            cars = cars?.size ?: 0,
            carDates = cars?.sumOf { ((it as? JsonObject)?.get("items") as? JsonArray)?.size ?: 0 } ?: 0,
            reminders = ((f.reminders as? JsonObject)?.get("items") as? JsonArray)
                ?.count { ((it as? JsonObject)?.get("atMillis") as? JsonPrimitive)?.longOrNull?.let { t -> t > System.currentTimeMillis() } == true } ?: 0,
            oldestTx = txs?.mapNotNull { ((it as? JsonObject)?.get("date") as? JsonPrimitive)?.contentOrNull }?.minOrNull(),
        )
    }

    /** Replaces everything in the app with the backup. The private key and bank logins are untouched. */
    suspend fun restore(f: BackupFile) {
        val g = MyHubApp.graph
        f.banking?.let { g.banking.importState(it.toString()) }
        f.transactions?.let { g.banking.transactions.importAll(EbJson.decodeFromJsonElement(ListSerializer(StoredTx.serializer()), it)) }
        f.cars?.let { g.cars.importRaw(it.toString()) }
        f.reminders?.let { g.reminders.importRaw(it.toString()) }
    }

    // ---------- files ----------

    suspend fun writeTo(uri: Uri) = withContext(Dispatchers.IO) {
        val text = build()
        context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) }
        update { it.copy(lastBackupAt = System.currentTimeMillis(), lastError = null) }
    }

    suspend fun readFrom(uri: Uri): BackupFile = withContext(Dispatchers.IO) {
        val text = context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
        parse(text)
    }

    // ---------- automatic weekly backup to a folder ----------

    suspend fun setFolder(tree: Uri?, name: String?) {
        val old = current().folderUri
        if (old != null && old != tree?.toString()) {
            runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(old), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        }
        if (tree != null) {
            context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        update { it.copy(folderUri = tree?.toString(), folderName = name, lastError = null) }
        BackupWorker.schedule(context, enabled = tree != null)
    }

    /** Writes today's backup into the folder (replacing today's if it exists) and keeps the newest [KEEP]. */
    suspend fun backupToFolder(): Result<String> = withContext(Dispatchers.IO) {
        val folder = current().folderUri ?: return@withContext Result.failure(IllegalStateException("No backup folder chosen"))
        runCatching {
            val tree = Uri.parse(folder)
            val parentId = DocumentsContract.getTreeDocumentId(tree)
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, parentId)
            val existing = listBackups(tree, parentId)
            val name = fileName()
            val target = existing.firstOrNull { it.second == name }?.let { DocumentsContract.buildDocumentUriUsingTree(tree, it.first) }
                ?: DocumentsContract.createDocument(context.contentResolver, parent, "application/json", name)
                ?: error("Couldn't create a file in that folder")
            val text = build()
            context.contentResolver.openOutputStream(target, "wt")!!.use { it.write(text.toByteArray()) }
            // Keep the newest few
            listBackups(tree, parentId).sortedByDescending { it.second }.drop(KEEP).forEach { (id, _) ->
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, DocumentsContract.buildDocumentUriUsingTree(tree, id)) }
            }
            val now = System.currentTimeMillis()
            update { it.copy(lastBackupAt = now, lastAutoBackupAt = now, lastError = null) }
            name
        }.onFailure { e ->
            update { it.copy(lastError = e.message ?: e.javaClass.simpleName) }
        }
    }

    /** (documentId, displayName) of MyHub backups in the folder. */
    private fun listBackups(tree: Uri, parentId: String): List<Pair<String, String>> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val out = mutableListOf<Pair<String, String>>()
        context.contentResolver.query(
            children,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0); val name = c.getString(1) ?: continue
                if (name.startsWith("MyHub-backup-") && name.endsWith(".json")) out += id to name
            }
        }
        return out
    }

    companion object { const val KEEP = 4 }
}

class BackupWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val r = MyHubApp.graph.backup.backupToFolder()
        return if (r.isSuccess || runAttemptCount >= 2) Result.success() else Result.retry()
    }

    companion object {
        private const val NAME = "weekly-backup"
        fun schedule(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) { wm.cancelUniqueWork(NAME); return }
            val req = PeriodicWorkRequestBuilder<BackupWorker>(7, TimeUnit.DAYS)
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .build()
            wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
