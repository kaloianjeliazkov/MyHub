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

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val nm = applicationContext.getSystemService(android.app.NotificationManager::class.java)
        if (android.os.Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel("sync") == null) {
            nm.createNotificationChannel(
                android.app.NotificationChannel("sync", "Refreshing balances", android.app.NotificationManager.IMPORTANCE_MIN),
            )
        }
        val n = androidx.core.app.NotificationCompat.Builder(applicationContext, "sync")
            .setSmallIcon(dev.myhub.R.drawable.ic_refresh)
            .setContentTitle("Refreshing balances…")
            .setPriority(androidx.core.app.NotificationCompat.PRIORITY_MIN)
            .build()
        return ForegroundInfo(42, n)
    }

    override suspend fun doWork(): Result {
        val repo = MyHubApp.graph.banking
        val manual = inputData.getBoolean(KEY_MANUAL, false)
        val ok = runCatching { repo.refreshBalances() }.getOrDefault(false)
        // Widget button: also fetch new transactions, so Spending / Budgets / Insights in the app are up to date.
        runCatching { if (manual) repo.syncTransactions(minAgeMs = 10 * 60_000L) else repo.syncTransactions() }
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
        // Background run failed (usually the network dropped): try again soon instead of waiting 6 hours.
        return if (!ok && !manual && runAttemptCount < 3) Result.retry() else Result.success()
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
            // Expedited = Android starts it right away instead of whenever it suits the scheduler.
            val req = OneTimeWorkRequestBuilder<BalanceRefreshWorker>()
                .setConstraints(network)
                .setInputData(workDataOf(KEY_MANUAL to true))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(ONE_SHOT, ExistingWorkPolicy.KEEP, req)
        }
    }
}
