package dev.myhub.reminders

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** Full-screen alarm: shows on the lock screen, big Stop and Snooze. */
class AlarmRingActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setContent {
            val ringing by AlarmService.ringing.collectAsStateWithLifecycle()
            var seen by remember { mutableStateOf(false) }
            LaunchedEffect(ringing) {
                if (ringing != null) seen = true
                else if (seen) finish()
                else { delay(1500); if (AlarmService.ringing.value == null) finish() }
            }
            var clock by remember { mutableStateOf(LocalTime.now()) }
            LaunchedEffect(Unit) { while (true) { clock = LocalTime.now(); delay(1000) } }

            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize(), color = Color(0xFF101418)) {
                    Column(
                        Modifier.fillMaxSize().systemBarsPadding().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Spacer(Modifier.weight(1f))
                        Text(clock.format(DateTimeFormatter.ofPattern("HH:mm")), fontSize = 76.sp, fontWeight = FontWeight.Light, color = Color.White)
                        Spacer(Modifier.height(12.dp))
                        Text(
                            ringing?.label?.ifBlank { null } ?: "Alarm",
                            fontSize = 26.sp, color = Color.White, textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.weight(1.2f))
                        Text("Snooze", color = Color(0xFFB0B8C0))
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            listOf(5, 10, 15).forEach { m ->
                                FilledTonalButton(onClick = { snooze(m) }, modifier = Modifier.height(52.dp)) { Text("$m min", fontSize = 17.sp) }
                            }
                        }
                        Spacer(Modifier.height(28.dp))
                        Button(
                            onClick = { stop() },
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE5484D)),
                            modifier = Modifier.size(150.dp),
                        ) { Text("Stop", fontSize = 26.sp, fontWeight = FontWeight.SemiBold) }
                        Spacer(Modifier.height(40.dp))
                    }
                }
            }
        }
    }

    private fun stop() {
        AlarmService.command(this, AlarmService.ACTION_STOP)
        finish()
    }

    private fun snooze(m: Int) {
        AlarmService.command(this, AlarmService.ACTION_SNOOZE, m)
        finish()
    }

    // Volume keys / back don't silently dismiss; only the buttons do.
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { }

    companion object {
        fun intent(context: Context) = Intent(context, AlarmRingActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}
