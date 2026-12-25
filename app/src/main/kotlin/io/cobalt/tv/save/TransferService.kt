package io.cobalt.tv.save

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.cobalt.transfers.Kind
import io.cobalt.transfers.State
import io.cobalt.transfers.TransferJob
import io.cobalt.tv.CobaltApp
import io.cobalt.tv.MainActivity
import io.cobalt.tv.log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps the app's process alive, awake and on the network while something is
 * being saved, with the app closed or the TV showing something else. The
 * transfers themselves belong to the app's [io.cobalt.transfers.TransferManager];
 * this holds the door open for them, says how they are going in a
 * notification, runs the portals' keepalive, and goes when they are done.
 */
class TransferService : Service() {
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val graph = (application as CobaltApp).graph
        show(TransferNotice.of(graph.transfers.jobs.value, System.currentTimeMillis()))
        if (!started) {
            started = true
            hold()
            scope.launch {
                graph.transfers.jobs.map { jobs -> jobs.any { it.active } }.distinctUntilChanged().collectLatest { saving ->
                    if (saving) {
                        // The numbers move many times a second; a notification is redrawn once.
                        while (true) {
                            show(TransferNotice.of(graph.transfers.jobs.value, System.currentTimeMillis()))
                            delay(NOTICE_EVERY_MILLIS)
                        }
                    } else {
                        // Left a moment, so one file ending as the next begins is not a stop and a start.
                        delay(LINGER_MILLIS)
                        graph.portals.release()
                        stopSelf()
                    }
                }
            }
            scope.launch { graph.portals.keepAlive() }
        }
        // Killed for memory, the system starts it again, and the app picks the transfers up.
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        runCatching { wake?.takeIf { it.isHeld }?.release() }
        runCatching { wifi?.takeIf { it.isHeld }?.release() }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    /** The CPU and the Wi-Fi radio stay up with the screen off. */
    private fun hold() {
        runCatching {
            val power = getSystemService(Context.POWER_SERVICE) as PowerManager
            wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cobalt:saving").apply {
                setReferenceCounted(false)
                acquire(WAKE_LIMIT_MILLIS)
            }
            val manager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            wifi = manager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "cobalt:saving").apply {
                setReferenceCounted(false)
                acquire()
            }
        }.onFailure { log("Saving: could not hold the device awake: ${it.message}") }
    }

    private fun show(notice: TransferNotice) {
        val notification = build(notice)
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
            )
        } catch (e: Exception) {
            // Started again by the system with the app out of sight, a newer
            // Android may refuse the foreground: carry on for as long as it lets.
            log("Saving: not in the foreground: ${e.message}")
        }
    }

    private fun build(notice: TransferNotice): Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Saving to SAND", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Films being saved and channels being recorded"
                    setShowBadge(false)
                },
            )
        }
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(if (notice.recording) android.R.drawable.presence_video_online else android.R.drawable.stat_sys_download)
            .setContentTitle(notice.title)
            .setContentText(notice.text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .apply { notice.percent?.let { setProgress(100, it, false) } ?: setProgress(0, 0, notice.busy) }
            .build()
    }

    companion object {
        private const val CHANNEL = "saving"
        private const val NOTIFICATION_ID = 41
        private const val LINGER_MILLIS = 3_000L
        private const val NOTICE_EVERY_MILLIS = 1_000L

        /** A wake lock is given back by the system after this, whatever happens to the app. */
        private const val WAKE_LIMIT_MILLIS = 12 * 60 * 60 * 1000L

        /** Starts the service; a no-op if it is running. False if the system would not. */
        fun start(context: Context): Boolean = try {
            ContextCompat.startForegroundService(context, Intent(context, TransferService::class.java))
            true
        } catch (e: Exception) {
            log("Saving: the background service would not start: ${e.message}")
            false
        }
    }
}

/** What the notification says: pure, so it can be tested without one. */
data class TransferNotice(
    val title: String,
    val text: String,
    /** 0 to 100 when the total is known; null otherwise. */
    val percent: Int?,
    /** Something is under way whose end is not known as a fraction. */
    val busy: Boolean,
    val recording: Boolean,
) {
    companion object {
        fun of(jobs: List<TransferJob>, now: Long): TransferNotice {
            val active = jobs.filter { it.active }
            val running = active.filter { it.state == State.RUNNING || it.state == State.STORING }
            val recording = running.firstOrNull { it.kind == Kind.LIVE }
            val file = running.firstOrNull { it.kind == Kind.FILE }
            val waiting = active.count { it.state == State.QUEUED }
            val more = if (waiting > 0) " · $waiting waiting" else ""
            return when {
                file != null -> TransferNotice(
                    title = "Saving ${file.title}",
                    text = TransferText.progress(file, now) + more + (recording?.let { " · recording ${it.title}" } ?: ""),
                    percent = TransferText.fraction(file)?.let { (it * 100).toInt() },
                    busy = true,
                    recording = false,
                )
                recording != null -> TransferNotice(
                    title = "Recording ${recording.title}",
                    text = TransferText.progress(recording, now) + more,
                    percent = TransferText.fraction(recording, now)?.let { (it * 100).toInt() },
                    busy = true,
                    recording = true,
                )
                else -> TransferNotice("Saving to SAND", if (waiting > 0) "$waiting waiting" else "Finishing", null, busy = waiting > 0, recording = false)
            }
        }
    }
}

/** How a transfer is going, in a line. */
object TransferText {
    /** How far through, 0 to 1: bytes of a file, or time of a recording. Null if unknown. */
    fun fraction(job: TransferJob, now: Long = 0): Float? {
        val total = job.total
        val endsAt = job.endsAt
        return when {
            job.state == State.DONE -> 1f
            job.kind == Kind.LIVE && endsAt != null -> {
                val length = endsAt - job.createdAt
                if (length <= 0) null else ((now - job.createdAt).toFloat() / length).coerceIn(0f, 1f)
            }
            total != null && total > 0 -> (job.sent.toFloat() / total).coerceIn(0f, 1f)
            else -> null
        }
    }

    /** The speed of a transfer under way, "3.1 MB/s"; null while it is not moving or not yet measured. */
    fun speed(job: TransferJob): String? =
        job.bytesPerSecond.takeIf { it > 0 && job.state == State.RUNNING }?.let(Sizes::speed)

    /**
     * "420 MB of 1.4 GB · 3.1 MB/s · 5 min left", or what of it is known.
     * Without the speed where it is shown on its own ([withSpeed] false).
     */
    fun progress(job: TransferJob, now: Long, withSpeed: Boolean = true): String {
        val total = job.total
        val endsAt = job.endsAt
        return when (job.state) {
            State.QUEUED -> if (job.sent > 0) "Waiting · ${Sizes.bytes(job.sent)} saved so far" else "Waiting"
            State.PAUSED -> if (job.sent > 0) "Paused · ${Sizes.bytes(job.sent)} saved so far" else "Paused"
            State.STORING -> "Being stored on SAND · ${Sizes.bytes(job.sent)}"
            State.DONE -> if (job.skipped) "Already on SAND · ${Sizes.bytes(job.sent)}" else "Saved · ${Sizes.bytes(job.sent)}"
            State.CANCELLED -> "Cancelled"
            State.FAILED -> job.error ?: "Failed"
            State.RUNNING -> listOfNotNull(
                if (total != null && total > 0) "${Sizes.bytes(job.sent)} of ${Sizes.bytes(total)}" else Sizes.bytes(job.sent),
                speed(job).takeIf { withSpeed },
                when {
                    job.kind == Kind.LIVE && endsAt != null && endsAt > now -> "${Sizes.left(endsAt - now)} left"
                    total != null && job.bytesPerSecond > 0 && total > job.sent ->
                        "${Sizes.left((total - job.sent) * 1000 / job.bytesPerSecond)} left"
                    else -> null
                },
            ).joinToString(" · ")
        }
    }
}
