package dev.myhub.banking

import android.content.Context
import androidx.work.*
import dev.myhub.MyHubApp
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

/**
 * Refreshes balances in the background.
 *
 * Every 6 hours on purpose: under PSD2, banks only have to allow ~4 refreshes per day
 * when you're not actively using the app, and many reject anything more with HTTP 429.
 */
class BalanceRefreshWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val repo = MyHubApp.graph.banking
        val manual = inputData.getBoolean(KEY_MANUAL, false)
        val ok = runCatching { repo.refreshBalances() }.getOrDefault(false)
        runCatching { repo.syncTransactions(force = false) }
        if (manual) {
            // Widget button: swap the spinner for a green tick for a few seconds, then back to normal.
            repo.update {
                it.copy(widgetRefreshStartedAt = null, widgetTickUntil = if (ok) System.currentTimeMillis() + TICK_MS else null)
            }
            if (ok) {
                delay(TICK_MS)
                repo.update { it.copy(widgetTickUntil = null) }
            }
        }
        return Result.success()
    }

    companion object {
        private const val PERIODIC = "eb-balance-refresh"
        private const val ONE_SHOT = "eb-balance-refresh-now"
        private const val KEY_MANUAL = "manual"
        private const val TICK_MS = 3_000L

        private val network = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<BalanceRefreshWorker>(6, TimeUnit.HOURS)
                .setConstraints(network)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
        }

        fun refreshNow(context: Context) {
            val req = OneTimeWorkRequestBuilder<BalanceRefreshWorker>()
                .setConstraints(network)
                .setInputData(workDataOf(KEY_MANUAL to true))
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(ONE_SHOT, ExistingWorkPolicy.KEEP, req)
        }
    }
}
