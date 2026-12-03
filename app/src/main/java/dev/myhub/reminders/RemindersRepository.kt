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
    /** Put alarms within 24 h into the phone's Clock app instead of ringing in MyHub */
    val useClockApp: Boolean = false,
    /** Alarm tone (content:// uri); null = phone's default alarm sound */
    val toneUri: String? = null,
    val toneName: String? = null,
)

enum class SetResult { CLOCK_ALARM, MYHUB_ALARM }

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
    suspend fun setUseClockApp(v: Boolean) = update { it.copy(useClockApp = v) }
    suspend fun setTone(uri: String?, name: String?) = update { it.copy(toneUri = uri, toneName = name) }

    /** Ring again in [minutes]. */
    suspend fun snooze(label: String, minutes: Int) {
        val ms = System.currentTimeMillis() + minutes * 60_000L
        val at = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneId.systemDefault())
        schedule(ParsedReminder(at, label), forceMyHub = true, exactMillis = ms)
    }

    /**
     * Default: MyHub rings itself (full-screen alarm, alarm volume, until stopped).
     * Optional setting: within 24 h put it into the phone's Clock app instead.
     */
    suspend fun schedule(p: ParsedReminder, forceMyHub: Boolean = false, exactMillis: Long? = null): SetResult {
        val atMillis = exactMillis ?: p.at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val within24h = Duration.between(LocalDateTime.now(), p.at) < Duration.ofHours(23).plusMinutes(59)
        val id = (atMillis / 1000 % Int.MAX_VALUE).toInt() xor p.label.hashCode()
        val useClock = !forceMyHub && within24h && current().useClockApp && setClockAlarm(p)
        if (!useClock) setExact(id, atMillis, p.label)
        update { s ->
            val now = System.currentTimeMillis()
            s.copy(items = (s.items.filter { it.atMillis > now - 60_000 } + Reminder(id, atMillis, p.label, useClock)).sortedBy { it.atMillis })
        }
        return if (useClock) SetResult.CLOCK_ALARM else SetResult.MYHUB_ALARM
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
                context, 2, Intent(context, dev.myhub.MainActivity::class.java).putExtra("open", "banking?page=reminders"),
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

    suspend fun exportRaw(): String = RJson.encodeToString(RemindersState.serializer(), current())

    /** Restore: cancel this phone's pending MyHub alarms, take the backup's, schedule the future ones. */
    suspend fun importRaw(raw: String) {
        val restored = RJson.decodeFromString(RemindersState.serializer(), raw)
        val am = context.getSystemService(AlarmManager::class.java)
        current().items.filter { !it.inClock }.forEach { am.cancel(pending(it.id, it.label)) }
        val now = System.currentTimeMillis()
        // Clock-app alarms can't be recreated reliably, and past ones are irrelevant
        val keep = restored.copy(items = restored.items.filter { !it.inClock && it.atMillis > now })
        // The chosen tone may not exist on a new phone
        val toneOk = keep.toneUri == null || runCatching {
            context.contentResolver.openAssetFileDescriptor(android.net.Uri.parse(keep.toneUri), "r")?.close(); true
        }.getOrDefault(false)
        val final = if (toneOk) keep else keep.copy(toneUri = null, toneName = null)
        context.remindersStore.edit { it[key] = RJson.encodeToString(RemindersState.serializer(), final) }
        rescheduleAll()
    }

    suspend fun fired(id: Int) = update { s -> s.copy(items = s.items.filterNot { it.id == id }) }

    /** AlarmManager forgets everything on reboot — put MyHub reminders back. */
    suspend fun rescheduleAll() {
        val now = System.currentTimeMillis()
        current().items.filter { !it.inClock }.forEach { r ->
            if (r.atMillis > now) setExact(r.id, r.atMillis, r.label)
            else { Notifier.alarmReminder(context, r.id, r.label.ifBlank { "Alarm" } + " (missed while phone was off)"); fired(r.id) }
        }
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val id = intent.getIntExtra("id", 0)
        val label = intent.getStringExtra("label").orEmpty()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val repo = MyHubApp.graph.reminders
                val tone = runCatching { repo.current().toneUri }.getOrNull()
                // Exact alarms are allowed to start a foreground service from the background.
                runCatching { AlarmService.start(context, id, label, tone) }
                    .onFailure { Notifier.alarmReminder(context, id, label) }
                repo.fired(id)
            } finally { pending.finish() }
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
