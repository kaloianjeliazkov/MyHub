package dev.myhub.reminders

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.AlarmClock
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.myhub.MyHubApp
import dev.myhub.core.Notifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

@Serializable
data class Reminder(
    val id: Int,
    val atMillis: Long,
    val label: String,
    /** true = put into the phone's Clock app as an alarm; false = MyHub notification */
    val inClock: Boolean,
) {
    val at: LocalDateTime get() = LocalDateTime.ofInstant(Instant.ofEpochMilli(atMillis), ZoneId.systemDefault())
}

@Serializable
data class RemindersState(
    val items: List<Reminder> = emptyList(),
    /** Speech language: null = phone default, else e.g. "bg-BG", "en-US" */
    val voiceLang: String? = null,
    /** Always use a MyHub notification instead of a Clock alarm */
    val preferNotification: Boolean = false,
)

enum class SetResult { CLOCK_ALARM, NOTIFICATION }

private val Context.remindersStore by preferencesDataStore(name = "reminders")
private val RJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

class RemindersRepository(private val context: Context) {
    private val key = stringPreferencesKey("state")
    private fun decode(raw: String?) =
        raw?.let { runCatching { RJson.decodeFromString(RemindersState.serializer(), it) }.getOrNull() } ?: RemindersState()

    val state: Flow<RemindersState> = context.remindersStore.data.map { decode(it[key]) }
    suspend fun current() = state.first()
    private suspend fun update(f: (RemindersState) -> RemindersState) {
        context.remindersStore.edit { it[key] = RJson.encodeToString(RemindersState.serializer(), f(decode(it[key]))) }
    }

    suspend fun setVoiceLang(lang: String?) = update { it.copy(voiceLang = lang) }
    suspend fun setPreferNotification(v: Boolean) = update { it.copy(preferNotification = v) }

    /**
     * Within the next 24 h → a real alarm in the phone's Clock app (rings even on silent).
     * Further away (Clock alarms can't hold a date) → an exact MyHub reminder notification.
     */
    suspend fun schedule(p: ParsedReminder): SetResult {
        val atMillis = p.at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val within24h = Duration.between(LocalDateTime.now(), p.at) < Duration.ofHours(23).plusMinutes(59)
        val id = (atMillis / 1000 % Int.MAX_VALUE).toInt() xor p.label.hashCode()
        val useClock = within24h && !current().preferNotification && setClockAlarm(p)
        if (!useClock) setExact(id, atMillis, p.label)
        update { s ->
            val now = System.currentTimeMillis()
            s.copy(items = (s.items.filter { it.atMillis > now - 60_000 } + Reminder(id, atMillis, p.label, useClock)).sortedBy { it.atMillis })
        }
        return if (useClock) SetResult.CLOCK_ALARM else SetResult.NOTIFICATION
    }

    private fun setClockAlarm(p: ParsedReminder): Boolean {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, p.at.hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, p.at.minute)
            .putExtra(AlarmClock.EXTRA_MESSAGE, p.label.ifBlank { "MyHub" })
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent); true }.getOrDefault(false)
    }

    private fun pending(id: Int, label: String?): PendingIntent =
        PendingIntent.getBroadcast(
            context, id,
            Intent(context, ReminderReceiver::class.java).putExtra("id", id).putExtra("label", label),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun setExact(id: Int, atMillis: Long, label: String) {
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = pending(id, label)
        val canExact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        if (canExact) {
            val show = PendingIntent.getActivity(
                context, 2, Intent(context, dev.myhub.MainActivity::class.java).putExtra("open", "reminders"),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            am.setAlarmClock(AlarmManager.AlarmClockInfo(atMillis, show), pi)
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
        }
    }

    suspend fun delete(r: Reminder) {
        if (!r.inClock) context.getSystemService(AlarmManager::class.java).cancel(pending(r.id, r.label))
        update { s -> s.copy(items = s.items.filterNot { it.id == r.id }) }
    }

    suspend fun fired(id: Int) = update { s -> s.copy(items = s.items.filterNot { it.id == id }) }

    /** AlarmManager forgets everything on reboot — put MyHub reminders back. */
    suspend fun rescheduleAll() {
        val now = System.currentTimeMillis()
        current().items.filter { !it.inClock }.forEach { r ->
            if (r.atMillis > now) setExact(r.id, r.atMillis, r.label)
            else { Notifier.alarmReminder(context, r.id, r.label); fired(r.id) }
        }
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val id = intent.getIntExtra("id", 0)
        Notifier.alarmReminder(context, id, intent.getStringExtra("label").orEmpty())
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try { MyHubApp.graph.reminders.fired(id) } finally { pending.finish() }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != "android.intent.action.MY_PACKAGE_REPLACED") return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try { MyHubApp.graph.reminders.rescheduleAll() } finally { pending.finish() }
        }
    }
}
