package openjoule.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class OpenJouleApp : Application() {
    lateinit var hub: CookerHub
        private set

    override fun onCreate() {
        super.onCreate()
        hub = CookerHub(AndroidPlatform(this))
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_COOK, "Cook in progress", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERT, "Cook alerts", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Add food, cook done, cooker unreachable"
            },
        )
    }

    companion object {
        const val CHANNEL_COOK = "cook"
        const val CHANNEL_ALERT = "alert"
    }
}

val android.content.Context.hub: CookerHub get() = (applicationContext as OpenJouleApp).hub
