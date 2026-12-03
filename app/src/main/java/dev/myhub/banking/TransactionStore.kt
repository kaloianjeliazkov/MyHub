package dev.myhub.banking

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

/** All synced transactions, kept in one JSON file in app-private storage. */
class TransactionStore(context: Context) {
    private val file = File(context.filesDir, "transactions.json")
    private val lock = Mutex()
    private val serializer = ListSerializer(StoredTx.serializer())
    private val _all = MutableStateFlow<List<StoredTx>?>(null)

    /** null until first loaded. */
    val all: StateFlow<List<StoredTx>?> = _all.asStateFlow()

    suspend fun load(): List<StoredTx> = lock.withLock { loadLocked() }

    private suspend fun loadLocked(): List<StoredTx> {
        _all.value?.let { return it }
        val list = withContext(Dispatchers.IO) {
            if (!file.exists()) emptyList()
            else runCatching { EbJson.decodeFromString(serializer, file.readText()) }.getOrDefault(emptyList())
        }
        _all.value = list
        return list
    }

    /** Latest date we have for an account, or null. */
    suspend fun latestDate(accountKey: String): String? =
        load().filter { it.accountKey == accountKey && !it.pending }.maxOfOrNull { it.date }

    /** Replace everything for [accountKey] dated on/after [from] with [fresh]. */
    suspend fun replaceFrom(accountKey: String, from: String, fresh: List<StoredTx>) = lock.withLock {
        val kept = loadLocked().filterNot { it.accountKey == accountKey && it.date >= from }
        val merged = (kept + fresh.distinctBy { it.id }).sortedByDescending { it.date }
        withContext(Dispatchers.IO) { file.writeText(EbJson.encodeToString(serializer, merged)) }
        _all.value = merged
    }

    /** Everything, for backups. */
    suspend fun exportAll(): List<StoredTx> = load()

    /** Replace everything (restore from backup). */
    suspend fun importAll(list: List<StoredTx>) = lock.withLock {
        val sorted = list.distinctBy { it.id }.sortedByDescending { it.date }
        withContext(Dispatchers.IO) { file.writeText(EbJson.encodeToString(serializer, sorted)) }
        _all.value = sorted
    }
}
