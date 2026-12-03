package dev.myhub

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.NavType
import androidx.navigation.navArgument
import dev.myhub.banking.ui.BankingScreen
import dev.myhub.banking.ui.SpendingScreen
import dev.myhub.banking.ui.BudgetsScreen
import dev.myhub.cars.ui.CarsScreen
import dev.myhub.reminders.RemindersScreen
import dev.myhub.banking.ui.InsightsScreen
import dev.myhub.core.Features
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {

    /** Holds an incoming myhub://enablebanking/callback URI until the banking screen consumes it. */
    private val pendingCallback = MutableStateFlow<String?>(null)

    /** Screen to open from a notification (e.g. "budgets"). */
    private val openRoute = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIntent(intent)
        setContent {
            MaterialTheme(colorScheme = if (androidx.compose.foundation.isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                val nav = rememberNavController()
                val start = if (pendingCallback.value != null) "banking?page={page}" else "home"
                val callback by pendingCallback.collectAsState()
                val route by openRoute.collectAsState()
                LaunchedEffect(route) {
                    route?.let { r ->
                        if (nav.currentDestination?.route != r) nav.navigate(r)
                        openRoute.value = null
                    }
                }
                LaunchedEffect(callback) {
                    if (callback != null && nav.currentDestination?.route?.startsWith("banking") != true) {
                        nav.navigate("banking")
                    }
                }
                NavHost(nav, startDestination = start) {
                    composable("home") { HomeScreen(nav) }
                    composable("reminders") {
                        RemindersScreen(
                            onBack = { if (!nav.popBackStack()) nav.navigate("home") },
                            onSettings = { nav.navigate("banking?page=reminders") },
                        )
                    }
                    composable("cars") {
                        CarsScreen(onBack = { if (!nav.popBackStack()) nav.navigate("home") })
                    }
                    composable("budgets") {
                        BudgetsScreen(onBack = { if (!nav.popBackStack()) nav.navigate("home") })
                    }
                    composable("insights") {
                        InsightsScreen(onBack = { if (!nav.popBackStack()) nav.navigate("home") })
                    }
                    composable("spending") {
                        SpendingScreen(onBack = { if (!nav.popBackStack()) nav.navigate("home") })
                    }
                    composable(
                        "banking?page={page}",
                        arguments = listOf(navArgument("page") { type = NavType.StringType; nullable = true; defaultValue = null }),
                    ) { entry ->
                        BankingScreen(
                            callbackFlow = pendingCallback,
                            onBack = { if (!nav.popBackStack()) nav.navigate("home") },
                            initialPage = entry.arguments?.getString("page"),
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent?.getStringExtra("open")?.let { openRoute.value = it }
        val data = intent?.data ?: return
        if (data.scheme == "myhub" && data.host == "enablebanking") {
            pendingCallback.value = data.toString()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeScreen(nav: NavHostController) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("MyHub") },
                actions = {
                    IconButton(onClick = { nav.navigate("banking") }) {
                        Icon(Icons.Outlined.Settings, contentDescription = "Settings")
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(padding),
        ) {
            items(Features.all) { f ->
                Card(Modifier.fillMaxWidth().clickable { nav.navigate(f.route) }) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(f.icon, contentDescription = null, modifier = Modifier.size(32.dp))
                        Spacer(Modifier.width(16.dp))
                        Column {
                            Text(f.title, style = MaterialTheme.typography.titleMedium)
                            Text(f.subtitle, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}
