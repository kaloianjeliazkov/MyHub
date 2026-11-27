package dev.myhub

import android.app.Application
import dev.myhub.banking.BalanceRefreshWorker
import dev.myhub.banking.BankingRepository

/**
 * Tiny manual service locator. When the app grows, swap for Hilt/Koin –
 * every feature only talks to [MyHubApp.graph].
 */
class AppGraph(app: Application) {
    val banking = BankingRepository(app)
}

class MyHubApp : Application() {
    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        BalanceRefreshWorker.schedule(this)
    }

    companion object {
        lateinit var graph: AppGraph
            private set
    }
}
