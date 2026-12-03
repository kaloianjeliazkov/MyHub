package dev.myhub

import android.app.Application
import dev.myhub.banking.BalanceRefreshWorker
import dev.myhub.banking.BankingRepository
import dev.myhub.cars.CarReminderWorker
import dev.myhub.cars.CarsRepository
import dev.myhub.reminders.RemindersRepository
import dev.myhub.core.BackupRepository

/**
 * Tiny manual service locator. When the app grows, swap for Hilt/Koin –
 * every feature only talks to [MyHubApp.graph].
 */
class AppGraph(app: Application) {
    val banking = BankingRepository(app)
    val cars = CarsRepository(app)
    val reminders = RemindersRepository(app)
    val backup = BackupRepository(app)
}

class MyHubApp : Application() {
    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        BalanceRefreshWorker.schedule(this)
        CarReminderWorker.schedule(this)
    }

    companion object {
        lateinit var graph: AppGraph
            private set
    }
}
