package ru.fixpc.recorder

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.telephony.SmsManager
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

class RecordingService : Service() {

    companion object {
        private const val TAG = "RecordingService"
        const val ACTION_START_RECORDING = "ru.fixpc.recorder.START_RECORDING"
        const val ACTION_STOP = "ru.fixpc.recorder.ACTION_STOP"
        const val ACTION_RECORDING_STATE = "ru.fixpc.recorder.RECORDING_STATE"
        const val EXTRA_RECORDING = "recording"
        private const val CHANNEL_ID = "recorder_service"
        private const val NOTIF_ID = 1001
        private const val SEGMENT_MS = 60_000L
        private const val EMERGENCY_SMS_DELAY_MS = 120_000L
        private const val DIR_NAME = "recordings"
        private const val RESTART_DELAY_MS = 100L

        @Volatile
        var isRecording: Boolean = false
            private set

        @Volatile
        var recordingStartedAt: Long = 0L
            private set
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var uploader: Uploader
    private val handler = Handler(Looper.getMainLooper())
    private var recording = false
    private var recorder: MediaRecorder? = null
    private var currentFile: File? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var foregroundStarted = false

    private val segmentTimeout = Runnable { finishSegment(true) }
    private val emergencySmsTimeout = Runnable { sendEmergencySms() }
    private var emergencySmsSent = false

    private val recordingReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_START_RECORDING -> startRecording()
                ACTION_STOP -> if (recording) stopRecording()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        uploader = Uploader(cacheDir, scope)
        uploader.scan()
        cleanupStaleParts()
        val filter = IntentFilter().apply {
            addAction(ACTION_START_RECORDING)
            addAction(ACTION_STOP)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(recordingReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(recordingReceiver, filter)
        }
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "recorder:audio")
            .apply { setReferenceCounted(false) }
        startForegroundCompat()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                if (recording) stopRecording() else stopSelf()
                return START_STICKY
            }
            ACTION_START_RECORDING -> {
                uploader.scan()
                startForegroundCompat()
                startRecording()
                return START_STICKY
            }
        }
        uploader.scan()
        startForegroundCompat()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        try {
            unregisterReceiver(recordingReceiver)
        } catch (_: Exception) {
        }
        handler.removeCallbacksAndMessages(null)
        if (recording) {
            recording = false
            isRecording = false
            recordingStartedAt = 0L
            finishSegment(false)
            broadcastState()
        }
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    private fun startRecording() {
        if (recording) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Log.e(TAG, "RECORD_AUDIO permission is not granted")
            return
        }
        recording = true
        isRecording = true
        recordingStartedAt = System.currentTimeMillis()
        emergencySmsSent = false
        handler.removeCallbacks(emergencySmsTimeout)
        handler.postDelayed(emergencySmsTimeout, EMERGENCY_SMS_DELAY_MS)
        acquireWakeLock()
        startSegment()
        updateNotification()
        broadcastState()
        Log.i(TAG, "Recording started")
    }

    private fun stopRecording() {
        if (!recording) return
        recording = false
        isRecording = false
        recordingStartedAt = 0L
        handler.removeCallbacks(segmentTimeout)
        handler.removeCallbacks(emergencySmsTimeout)
        finishSegment(false)
        releaseWakeLock()
        updateNotification()
        broadcastState()
        Log.i(TAG, "Recording stopped")
    }

    private fun sendEmergencySms() {
        if (emergencySmsSent || !recording) return
        val phone = AppPrefs.getEmergencyPhone(this)
        if (phone.isBlank()) {
            Log.w(TAG, "Emergency phone is not configured")
            return
        }
        val text = AppPrefs.getSmsText(this)
        if (text.isBlank()) {
            Log.w(TAG, "Emergency SMS text is not configured")
            return
        }
        if (checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            Log.e(TAG, "SEND_SMS permission is not granted")
            return
        }
        emergencySmsSent = true
        try {
            val smsManager = SmsManager.getDefault()
            val parts = smsManager.divideMessage(text)
            smsManager.sendMultipartTextMessage(phone, null, parts, null, null)
            Log.i(TAG, "Emergency SMS sent")
        } catch (e: Exception) {
            Log.e(TAG, "Cannot send emergency SMS", e)
        }
    }

    private fun broadcastState() {
        sendBroadcast(
            Intent(ACTION_RECORDING_STATE)
                .setPackage(packageName)
                .putExtra(EXTRA_RECORDING, recording)
        )
    }

    private fun startSegment() {
        if (!recording || recorder != null) return
        val dir = File(cacheDir, DIR_NAME).apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        var part = File(dir, "rec_${stamp}.m4a.part")
        var suffix = 1
        while (part.exists()) {
            part = File(dir, "rec_${stamp}_$suffix.m4a.part")
            suffix++
        }
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else newLegacyRecorder()
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(44100)
            r.setAudioEncodingBitRate(128000)
            r.setAudioChannels(1)
            r.setOutputFile(part.absolutePath)
            r.prepare()
            r.start()
            recorder = r
            currentFile = part
            handler.postDelayed(segmentTimeout, SEGMENT_MS)
            Log.i(TAG, "Segment started: ${part.name}")
        } catch (e: Exception) {
            Log.e(TAG, "Cannot start segment", e)
            try {
                r.release()
            } catch (_: Exception) {
            }
            recorder = null
            currentFile = null
            part.delete()
            if (recording) {
                handler.postDelayed({ if (recording) startSegment() }, 2000L)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun newLegacyRecorder(): MediaRecorder = MediaRecorder()

    private fun finishSegment(startNext: Boolean) {
        handler.removeCallbacks(segmentTimeout)
        val r = recorder
        val part = currentFile
        recorder = null
        currentFile = null
        var stopped = false
        if (r != null) {
            try {
                r.stop()
                stopped = true
            } catch (e: Exception) {
                Log.e(TAG, "MediaRecorder.stop failed", e)
            }
            try {
                r.release()
            } catch (_: Exception) {
            }
        }
        if (stopped && part != null && part.exists() && part.length() > 0L) {
            val ready = File(part.parentFile, part.name.removeSuffix(".part"))
            if (part.renameTo(ready)) {
                uploader.enqueue(ready)
                Log.i(TAG, "Segment ready: ${ready.name} (${ready.length()} bytes)")
            } else {
                uploader.enqueue(part)
            }
        } else {
            part?.delete()
        }
        if (startNext && recording) {
            handler.postDelayed({ if (recording) startSegment() }, RESTART_DELAY_MS)
        }
    }

    private fun cleanupStaleParts() {
        File(cacheDir, DIR_NAME).listFiles()
            ?.filter { it.isFile && it.name.endsWith(".part") }
            ?.forEach { it.delete() }
    }

    private fun acquireWakeLock() {
        val lock = wakeLock ?: return
        if (!lock.isHeld) lock.acquire()
    }

    private fun releaseWakeLock() {
        val lock = wakeLock ?: return
        if (lock.isHeld) lock.release()
    }

    private fun createChannel() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel),
            NotificationManager.IMPORTANCE_LOW
        )
        channel.setShowBadge(false)
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, RecordingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val icon = Icon.createWithResource(this, R.drawable.ic_stat_rec)
        val text = getString(if (recording) R.string.notif_recording else R.string.notif_waiting)
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setSmallIcon(R.drawable.ic_stat_rec)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (recording) {
            builder.addAction(
                Notification.Action.Builder(icon, getString(R.string.notif_stop), stop).build()
            )
        }
        return builder.build()
    }

    private fun updateNotification() {
        try {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification())
        } catch (e: Exception) {
            Log.e(TAG, "notify failed", e)
        }
    }

    private fun startForegroundCompat() {
        if (foregroundStarted) return
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(
                    NOTIF_ID,
                    buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIF_ID, buildNotification())
            }
            foregroundStarted = true
        } catch (e: Exception) {
            Log.e(TAG, "startForeground failed", e)
            stopSelf()
        }
    }
}
