package dev.myhub.banking.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.myhub.MyHubApp
import dev.myhub.banking.Aspsp
import dev.myhub.banking.BankingState
import dev.myhub.banking.Connection
import dev.myhub.banking.Preconfig
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class BankingViewModel : ViewModel() {
    private val repo = MyHubApp.graph.banking

    val state: StateFlow<BankingState> =
        repo.state.stateIn(viewModelScope, SharingStarted.Eagerly, BankingState())

    var banks by mutableStateOf<List<Aspsp>>(emptyList()); private set
    var busy by mutableStateOf(false); private set
    var message by mutableStateOf<String?>(null)
    var hasKey by mutableStateOf(repo.vault.hasKey); private set
    /** When set, the in-app bank login is shown. */
    var authUrl by mutableStateOf<String?>(null)

    init {
        viewModelScope.launch {
            runCatching { repo.ensurePreconfigured() }
            hasKey = repo.vault.hasKey
        }
    }

    private fun run(block: suspend () -> Unit) {
        viewModelScope.launch {
            busy = true
            message = null
            try {
                block()
            } catch (e: Exception) {
                message = e.message ?: e.toString()
            } finally {
                busy = false
            }
        }
    }

    fun saveSettings(appId: String, redirect: String, country: String) = run {
        repo.saveSettings(appId, redirect, country)
        message = "Saved"
    }

    fun importKey(pem: String) = run {
        repo.importKey(pem)
        hasKey = true
        message = "Private key imported and encrypted on this device"
    }

    fun loadBanks(country: String) = run {
        banks = repo.listBanks(country)
        if (banks.isEmpty()) message = "No banks found for $country"
    }

    fun connect(bank: Aspsp) = run { authUrl = repo.startAuth(bank) }

    fun reconnect(conn: Connection) = run { authUrl = repo.startReconnect(conn) }

    fun connectQuick(qb: Preconfig.QuickBank) = run { authUrl = repo.startQuickBankAuth(qb) }

    fun completeAuth(url: String) = run {
        authUrl = null
        repo.completeAuth(url)
        banks = emptyList()
        message = "Bank connected"
    }

    fun refresh() = run {
        val ok = repo.refreshBalances()
        repo.syncTransactions(force = true)
        if (!ok) message = state.value.lastError ?: "Refresh failed"
    }

    fun setWidgetAccount(uid: String?) = run { repo.setWidgetAccount(uid) }
    fun setHideAmounts(hide: Boolean) = run { repo.setHideAmounts(hide) }
    fun setOnWidget(accountKey: String, show: Boolean) = run { repo.setOnWidget(accountKey, show) }
    fun setWidgetShowTotal(show: Boolean) = run { repo.setWidgetShowTotal(show) }
    fun rename(accountKey: String, name: String) = run { repo.setNickname(accountKey, name) }
    fun disconnect(sessionId: String) = run { repo.disconnect(sessionId) }
}
