package dev.myhub.banking

import android.content.Context
import androidx.work.*
import dev.myhub.MyHubApp
import java.util.concurrent.TimeUnit

/**
 * Refreshes balances in the background.
 *
 * Every 6 hours on purpose: under PSD2, banks only have to allow ~4 refreshes per day
 * when you're not actively using the app, and many reject anything more with HTTP 429.
 */
class BalanceRefreshWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        MyHubApp.graph.banking.refreshAll()
        return Result.success()
    }

    companion object {
        private const val PERIODIC = "eb-balance-refresh"
        private const val ONE_SHOT = "eb-balance-refresh-now"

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
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(ONE_SHOT, ExistingWorkPolicy.KEEP, req)
        }
    }
}
