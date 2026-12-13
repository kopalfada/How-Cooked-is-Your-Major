package com.losslesspdf.compressor

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.core.content.getSystemService

class PdfCompressorApp : Application() {
    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        // A fresh process cannot have a job running: clear anything a killed process left behind.
        Storage(this).clearAll()
        JobManager.init(this)
    }

    private fun createNotificationChannels() {
        val manager = getSystemService<NotificationManager>() ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_PROGRESS, "Compression progress", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while a PDF is being compressed"
                setShowBadge(false)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_RESULT, "Finished compressions", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Tells you when a PDF is done"
            },
        )
    }

    companion object {
        const val CHANNEL_PROGRESS = "progress"
        const val CHANNEL_RESULT = "result"
    }
}
