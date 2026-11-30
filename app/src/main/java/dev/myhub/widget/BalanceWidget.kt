package dev.myhub.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.glance.unit.ColorProvider
import androidx.compose.ui.unit.sp
import androidx.glance.*
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.*
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.layout.*
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import dev.myhub.MainActivity
import dev.myhub.MyHubApp
import dev.myhub.R
import dev.myhub.banking.BalanceRefreshWorker
import dev.myhub.banking.BankingState
import dev.myhub.banking.summary

/**
 * Home-screen balance. Pages: Total → each account. Android widgets can't do a real
 * horizontal swipe, so ‹ › flip pages and tapping the amount goes to the next one.
 */
class BalanceWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val repo = MyHubApp.graph.banking
        val initial = repo.current()
        provideContent {
            val state by repo.state.collectAsState(initial = initial)
            GlanceTheme { Content(state) }
        }
    }

    @Composable
    private fun Content(state: BankingState) {
        val s = state.summary()
        val multi = s.page.isNotEmpty()
        val muted = GlanceTheme.colors.onSurfaceVariant

        Row(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(GlanceTheme.colors.widgetBackground)
                .cornerRadius(20.dp)
                .padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (multi) Arrow("‹", actionRunCallback<PrevPageAction>())

            Column(
                modifier = GlanceModifier
                    .defaultWeight()
                    .padding(horizontal = 6.dp)
                    .clickable(if (multi) actionRunCallback<NextPageAction>() else actionStartActivity<MainActivity>()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = GlanceModifier.fillMaxWidth()) {
                    Text(
                        text = s.label,
                        maxLines = 1,
                        style = TextStyle(color = muted, fontSize = 12.sp),
                        modifier = GlanceModifier.defaultWeight(),
                    )
                    if (multi) Text(s.page, style = TextStyle(color = muted, fontSize = 10.sp))
                }
                Text(
                    text = s.amount,
                    maxLines = 1,
                    style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 22.sp, fontWeight = FontWeight.Bold),
                )
                Row(verticalAlignment = Alignment.CenterVertically, modifier = GlanceModifier.fillMaxWidth()) {
                    Text(
                        text = s.updated,
                        maxLines = 1,
                        style = TextStyle(color = muted, fontSize = 10.sp),
                        modifier = GlanceModifier.defaultWeight().clickable(actionStartActivity<MainActivity>()),
                    )
                    if (state.isConnected) RefreshButton(state)
                }
            }

            if (multi) Arrow("›", actionRunCallback<NextPageAction>())
        }
    }

    /** Refresh icon → spinner while loading → green tick for a moment → refresh icon. */
    @Composable
    private fun RefreshButton(state: BankingState) {
        val now = System.currentTimeMillis()
        val loading = state.widgetRefreshStartedAt?.let { now - it < 2 * 60_000 } == true
        val tick = !loading && state.widgetTickUntil?.let { now < it } == true
        when {
            loading -> CircularProgressIndicator(
                modifier = GlanceModifier.size(16.dp),
                color = GlanceTheme.colors.onSurfaceVariant,
            )
            tick -> Image(
                provider = ImageProvider(R.drawable.ic_check),
                contentDescription = "Updated",
                colorFilter = ColorFilter.tint(ColorProvider(Color(0xFF2E9E5B))),
                modifier = GlanceModifier.size(18.dp),
            )
            else -> Image(
                provider = ImageProvider(R.drawable.ic_refresh),
                contentDescription = "Refresh",
                colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurfaceVariant),
                modifier = GlanceModifier.size(18.dp).clickable(actionRunCallback<RefreshAction>()),
            )
        }
    }

    @Composable
    private fun Arrow(symbol: String, action: androidx.glance.action.Action) {
        Box(
            modifier = GlanceModifier.width(28.dp).fillMaxHeight().clickable(action),
            contentAlignment = Alignment.Center,
        ) {
            Text(symbol, style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 26.sp))
        }
    }

    companion object {
        suspend fun refreshAll(context: Context) {
            runCatching { BalanceWidget().updateAll(context) }
        }
    }
}

/** Widget refresh button → hand off to WorkManager (bank calls can outlive a broadcast). */
class RefreshAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        MyHubApp.graph.banking.update {
            it.copy(widgetRefreshStartedAt = System.currentTimeMillis(), widgetTickUntil = null)
        }
        BalanceRefreshWorker.refreshNow(context)
    }
}

class NextPageAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        MyHubApp.graph.banking.cycleWidget(+1)
    }
}

class PrevPageAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        MyHubApp.graph.banking.cycleWidget(-1)
    }
}

class BalanceWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = BalanceWidget()
}
