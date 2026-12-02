package ru.fixpc.recorder

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

class VolumeKeyAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "VolumeKey"
        private const val TAP_WINDOW_MS = 800L
        private const val TAP_COUNT = 2
    }

    private val handler = Handler(Looper.getMainLooper())
    private var volumeDownCount = 0

    private val resetRunnable = Runnable {
        volumeDownCount = 0
        Log.d(TAG, "Tap counter reset")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    }

    override fun onInterrupt() {
    }

    private fun isKeyguardLocked(): Boolean {
        val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        return keyguardManager?.isKeyguardLocked() ?: false
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN ||
            event.action != KeyEvent.ACTION_DOWN ||
            event.repeatCount != 0
        ) {
            return false
        }
        if (!isKeyguardLocked()) {
            Log.d(TAG, "Volume down ignored: screen is not locked")
            return false
        }
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN &&
            event.action == KeyEvent.ACTION_DOWN &&
            event.repeatCount == 0
        ) {
            volumeDownCount++
            handler.removeCallbacks(resetRunnable)
            Log.d(TAG, "Volume down tap: $volumeDownCount/$TAP_COUNT")
            if (volumeDownCount >= TAP_COUNT) {
                volumeDownCount = 0
                handler.removeCallbacks(resetRunnable)
                if (!RecordingService.isRecording) {
                    Log.i(TAG, "Repeated volume down detected, requesting recording start")
                    requestRecordingStart()
                }
            } else {
                handler.postDelayed(resetRunnable, TAP_WINDOW_MS)
            }
        }
        return false
    }

    private fun requestRecordingStart() {
        sendBroadcast(
            Intent(RecordingService.ACTION_START_RECORDING)
                .setPackage(packageName)
        )
        try {
            val intent = Intent(this, RecordingService::class.java)
                .setAction(RecordingService.ACTION_START_RECORDING)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Cannot start recording service from accessibility service", e)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
