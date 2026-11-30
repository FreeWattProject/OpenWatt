package openjoule.app.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import openjoule.app.OpenJouleApp
import openjoule.app.hub
import openjoule.app.ui.MainActivity
import openjoule.planner.CookSession

/**
 * Keeps the cook running with the screen off or the app swiped away: owns the polling loop and
 * posts the "add food", "done" and "cooker unreachable" alerts.
 */
class CookService : LifecycleService() {
    private var lastPhase: CookSession.Phase? = null
    private var lastAlarm: String? = null
    private var running = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        ServiceCompat.startForeground(this, ONGOING_ID, ongoing("Starting…"), type)
        if (!running) {
            running = true
            val h = hub
            lifecycleScope.launch {
                h.runSession()
                stopSelf()
            }
            lifecycleScope.launch {
                h.sessionStatus.collect { st ->
                    if (st == null) return@collect
                    update(st)
                    if (st.phase == CookSession.Phase.STOPPED) stopSelf()
                }
            }
        }
        return START_STICKY
    }

    private fun update(st: CookSession.Status) {
        val nm = getSystemService(NotificationManager::class.java)
        val water = st.waterC?.let { "%.1f °C".format(it) } ?: "—"
        val core = st.coreC?.let { " · core ≈ %.1f °C".format(it) } ?: ""
        nm.notify(ONGOING_ID, ongoing("${label(st.phase)} · water $water$core"))

        if (st.phase != lastPhase) {
            when (st.phase) {
                CookSession.Phase.READY_FOR_FOOD -> alert("Water is ready", "Add the food and tap “Food is in”.")
                CookSession.Phase.DONE -> alert("Food is done", "The cooker keeps holding the target temperature.")
                else -> Unit
            }
            lastPhase = st.phase
        }
        if (st.alarm != null && st.alarm != lastAlarm) alert("Attention", st.alarm)
        lastAlarm = st.alarm
    }

    private fun label(p: CookSession.Phase) = when (p) {
        CookSession.Phase.PREHEATING -> "Preheating"
        CookSession.Phase.READY_FOR_FOOD -> "Add food"
        CookSession.Phase.HOT -> "Turbo phase"
        CookSession.Phase.COASTING -> "Cooling to target"
        CookSession.Phase.HOLDING -> "Holding"
        CookSession.Phase.DONE -> "Done"
        CookSession.Phase.STOPPED -> "Stopped"
    }

    private fun contentIntent() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun ongoing(text: String): Notification =
        Notification.Builder(this, OpenJouleApp.CHANNEL_COOK)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("OpenJoule")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(contentIntent())
            .build()

    private fun alert(title: String, text: String) {
        val n = Notification.Builder(this, OpenJouleApp.CHANNEL_ALERT)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(contentIntent())
            .build()
        getSystemService(NotificationManager::class.java).notify(ALERT_ID, n)
    }

    companion object {
        const val ONGOING_ID = 1
        const val ALERT_ID = 2
    }
}
