package dev.myhub.core

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.PieChart
import androidx.compose.material.icons.outlined.Savings
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * Every "thing" the app does is a Feature. To add a new one:
 *  1. create a package under dev.myhub.<feature>
 *  2. add an entry here
 *  3. add its composable route in MainActivity's NavHost
 */
data class Feature(
    val route: String,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
)

object Features {
    val all = listOf(
        Feature(
            route = "spending",
            title = "Spending",
            subtitle = "Where your money goes, by category and month",
            icon = Icons.Outlined.PieChart,
        ),
        Feature(
            route = "budgets",
            title = "Budgets",
            subtitle = "Monthly limits with warnings at 50%, 80% and 100%",
            icon = Icons.Outlined.Savings,
        ),
        Feature(
            route = "insights",
            title = "Insights",
            subtitle = "Observations, monthly and yearly charts, trends, biggest expenses",
            icon = Icons.Outlined.Insights,
        ),
        Feature(
            route = "cars",
            title = "Cars",
            subtitle = "Insurance, inspection, vignette and other yearly dates",
            icon = Icons.Outlined.DirectionsCar,
        ),
        Feature(
            route = "reminders",
            title = "Reminders",
            subtitle = "Say it, and it sets an alarm",
            icon = Icons.Outlined.Alarm,
        ),
        // Feature(route = "next-thing", ...)
    )
}
