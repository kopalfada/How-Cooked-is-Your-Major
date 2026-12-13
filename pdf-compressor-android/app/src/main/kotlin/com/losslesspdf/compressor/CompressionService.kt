package com.losslesspdf.compressor

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps the process alive (and the CPU awake) while [JobManager]
 * compresses a file, with a progress notification and a Cancel action. The work itself runs
 * on JobManager's thread; this service only mirrors its state.
 */
class CompressionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observer: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var shownPercent = -1
    private var shownText: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            JobManager.cancel()
            if (observer == null) stopSelf()
            return START_NOT_STICKY
        }
        // startForeground() must always be called after startForegroundService(), even when
        // the job has already finished, or the system kills the app.
        val state = JobManager.state.value
        val running = state.job as? JobState.Running ?: JobState.Running(stage = null, fraction = 0f)
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_PROGRESS,
                progressNotification(state.picked?.name, running),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
            )
        } catch (e: Exception) {
            Log.w(TAG, "could not enter the foreground", e)
        }
        acquireWakeLock()
        if (observer == null) {
            observer = scope.launch {
                JobManager.state.collect { s ->
                    val job = s.job
                    if (job is JobState.Running) updateProgress(s.picked?.name, job) else finish(s)
                }
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15+: data-sync services get at most 6 hours a day. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        JobManager.cancel()
        finish(null)
    }

    override fun onDestroy() {
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    private fun updateProgress(name: String?, job: JobState.Running) {
        val percent = (job.fraction * 100).toInt()
        val text = statusText(job)
        if (percent == shownPercent && text == shownText) return
        shownPercent = percent
        shownText = text
        notifyIfAllowed(NOTIFICATION_PROGRESS, progressNotification(name, job))
    }

    private fun finish(state: UiState?) {
        observer?.cancel()
        observer = null
        releaseWakeLock()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        state?.let { resultNotification(it) }?.let { notifyIfAllowed(NOTIFICATION_RESULT, it) }
        stopSelf()
    }

    private fun statusText(job: JobState.Running): String = when {
        job.cancelling -> "Cancelling…"
        job.note != null -> job.note
        job.stage != null -> "${job.stage.label} · ${(job.fraction * 100).toInt()}%"
        else -> "Starting…"
    }

    private fun progressNotification(name: String?, job: JobState.Running): Notification {
        val cancel = PendingIntent.getService(
            this,
            1,
            Intent(this, CompressionService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, PdfCompressorApp.CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(name?.let { "Compressing $it" } ?: "Compressing PDF")
            .setContentText(statusText(job))
            .setProgress(100, (job.fraction * 100).toInt(), job.stage == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openAppIntent())
            .addAction(0, "Cancel", cancel)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun resultNotification(state: UiState): Notification? {
        val (title, text) = when (val job = state.job) {
            is JobState.Finished -> if (job.output != null) {
                "PDF compressed: ${formatPercent(job.report.savedFraction)} smaller" to
                    "${formatSize(job.report.originalSize)} → ${formatSize(job.report.compressedSize)}. Tap to save or share."
            } else {
                "No savings possible" to "${state.picked?.name ?: "This PDF"} is already compressed as well as it can be without losing quality."
            }
            is JobState.Failed -> "Compression failed" to job.message
            else -> return null // cancelled or reset: nothing to report
        }
        return NotificationCompat.Builder(this, PdfCompressorApp.CHANNEL_RESULT)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    @SuppressLint("MissingPermission") // checked just above
    private fun notifyIfAllowed(id: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        NotificationManagerCompat.from(this).notify(id, notification)
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        wakeLock = getSystemService<PowerManager>()
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PdfCompressor:compress")
            ?.apply {
                setReferenceCounted(false)
                acquire(3 * 60 * 60 * 1000L) // safety net; released as soon as the job ends
            }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    companion object {
        private const val TAG = "CompressionService"
        private const val ACTION_CANCEL = "com.losslesspdf.compressor.CANCEL"
        const val NOTIFICATION_PROGRESS = 1
        const val NOTIFICATION_RESULT = 2

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, CompressionService::class.java))
            } catch (e: Exception) {
                // E.g. not allowed from the background on Android 12+. The job still runs;
                // it just is not protected from being stopped while the app is hidden.
                Log.w(TAG, "could not start the foreground service", e)
            }
        }
    }
}
