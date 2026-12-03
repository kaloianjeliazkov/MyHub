package dev.myhub.reminders

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.myhub.MyHubApp
import dev.myhub.R
import dev.myhub.core.Notifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What is ringing right now (the alarm screen watches this to close itself). */
data class Ringing(val id: Int, val label: String, val startedAt: Long)

/**
 * Plays the alarm on the ALARM volume (so it rings on silent), vibrates, and shows the
 * full-screen Stop / Snooze screen. Keeps ringing until stopped, or gives up after [MAX_RING_MS].
 */
class AlarmService : Service() {
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var wake: PowerManager.WakeLock? = null
    private val handler = Handler(Looper.getMainLooper())
    private var current: Ringing? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { finishRinging(); return START_NOT_STICKY }
            ACTION_SNOOZE -> {
                val r = current
                if (r != null) {
                    val minutes = intent.getIntExtra(EXTRA_MINUTES, 10)
                    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                    scope.launch { MyHubApp.graph.reminders.snooze(r.label, minutes) }
                }
                finishRinging(); return START_NOT_STICKY
            }
        }
        val id = intent?.getIntExtra(EXTRA_ID, 0) ?: 0
        val label = intent?.getStringExtra(EXTRA_LABEL).orEmpty()
        val tone = intent?.getStringExtra(EXTRA_TONE)

        // A new alarm while one is ringing replaces it.
        stopSound()
        val r = Ringing(id, label, System.currentTimeMillis())
        current = r
        _ringing.value = r

        val n = buildNotification(r)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else startForeground(NOTIF_ID, n)

        wake = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "myhub:alarm").apply { acquire(MAX_RING_MS + 5_000) }
        startSound(tone)
        startVibration()
        handler.postDelayed({
            // Nobody stopped it: leave a "missed" notification and go quiet.
            current?.let { Notifier.alarmReminder(this, it.id, it.label.ifBlank { "Alarm" } + " (missed)") }
            finishRinging()
        }, MAX_RING_MS)

        // Open the alarm screen directly if we're allowed (screen on / app visible);
        // otherwise the full-screen intent on the notification does it.
        runCatching { startActivity(AlarmRingActivity.intent(this).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        return START_NOT_STICKY
    }

    private fun buildNotification(r: Ringing): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Alarms", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null) // we play the sound ourselves on the alarm stream
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            })
        }
        val full = PendingIntent.getActivity(this, 10, AlarmRingActivity.intent(this),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        fun svc(action: String, req: Int, minutes: Int = 0) = PendingIntent.getService(this, req,
            Intent(this, AlarmService::class.java).setAction(action).putExtra(EXTRA_MINUTES, minutes),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(r.label.ifBlank { "Alarm" })
            .setContentText("MyHub alarm")
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setFullScreenIntent(full, true)
            .setContentIntent(full)
            .addAction(0, "Snooze 10 min", svc(ACTION_SNOOZE, 11, 10))
            .addAction(0, "Stop", svc(ACTION_STOP, 12))
            .build()
    }

    private fun startSound(tone: String?) {
        val uri: Uri = tone?.let(Uri::parse)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: return
        val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        fun play(u: Uri): Boolean = runCatching {
            player = MediaPlayer().apply {
                setAudioAttributes(attrs)
                setDataSource(this@AlarmService, u)
                isLooping = true
                setVolume(0.15f, 0.15f)
                prepare()
                start()
            }
            true
        }.getOrDefault(false)
        if (!play(uri)) {
            player?.release(); player = null
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)?.let { play(it) }
        }
        // Gentle start, full volume after ~20 s.
        var step = 0
        val ramp = object : Runnable {
            override fun run() {
                val p = player ?: return
                step++
                val v = (0.15f + step * 0.085f).coerceAtMost(1f)
                runCatching { p.setVolume(v, v) }
                if (v < 1f) handler.postDelayed(this, 2_000)
            }
        }
        handler.postDelayed(ramp, 2_000)
    }

    @SuppressLint("MissingPermission")
    private fun startVibration() {
        val v = if (Build.VERSION.SDK_INT >= 31) getSystemService(VibratorManager::class.java).defaultVibrator
        else @Suppress("DEPRECATION") getSystemService(VIBRATOR_SERVICE) as Vibrator
        vibrator = v
        val pattern = longArrayOf(0, 600, 400, 600, 1200)
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                v.vibrate(VibrationEffect.createWaveform(pattern, 0),
                    android.os.VibrationAttributes.createForUsage(android.os.VibrationAttributes.USAGE_ALARM))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(VibrationEffect.createWaveform(pattern, 0),
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
            }
        }
    }

    private fun stopSound() {
        handler.removeCallbacksAndMessages(null)
        runCatching { player?.stop() }
        player?.release(); player = null
        runCatching { vibrator?.cancel() }
        runCatching { wake?.takeIf { it.isHeld }?.release() }
    }

    private fun finishRinging() {
        stopSound()
        current = null
        _ringing.value = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { stopSound(); _ringing.value = null; super.onDestroy() }

    companion object {
        const val CHANNEL = "alarms"
        const val NOTIF_ID = 4711
        const val ACTION_STOP = "dev.myhub.alarm.STOP"
        const val ACTION_SNOOZE = "dev.myhub.alarm.SNOOZE"
        const val EXTRA_ID = "id"
        const val EXTRA_LABEL = "label"
        const val EXTRA_TONE = "tone"
        const val EXTRA_MINUTES = "minutes"
        const val MAX_RING_MS = 10 * 60_000L

        private val _ringing = MutableStateFlow<Ringing?>(null)
        val ringing: StateFlow<Ringing?> = _ringing

        fun start(context: Context, id: Int, label: String, tone: String?) {
            val i = Intent(context, AlarmService::class.java)
                .putExtra(EXTRA_ID, id).putExtra(EXTRA_LABEL, label).putExtra(EXTRA_TONE, tone)
            ContextCompat.startForegroundService(context, i)
        }

        fun command(context: Context, action: String, minutes: Int = 0) {
            context.startService(Intent(context, AlarmService::class.java).setAction(action).putExtra(EXTRA_MINUTES, minutes))
        }
    }
}
