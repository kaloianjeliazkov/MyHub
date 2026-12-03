package dev.myhub.cars

import android.content.Context
import androidx.work.*
import dev.myhub.MyHubApp
import java.util.concurrent.TimeUnit

/** Checks car due dates once a day and sends reminders. */
class CarReminderWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        runCatching { MyHubApp.graph.cars.checkReminders() }
        return Result.success()
    }

    companion object {
        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<CarReminderWorker>(1, TimeUnit.DAYS).build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork("car-reminders", ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
