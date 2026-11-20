package ru.fixpc.recorder

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

class VolumeKeyAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "VolumeKey"
        private const val TAP_WINDOW_MS = 500L
        private const val TAP_COUNT = 3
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

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN &&
            event.action == KeyEvent.ACTION_DOWN &&
            event.repeatCount == 0
        ) {
            volumeDownCount++
            handler.removeCallbacks(resetRunnable)
            Log.d(TAG, "Volume down tap: $volumeDownCount/$TAP_COUNT")
            if (volumeDownCount >= TAP_COUNT) {
                volumeDownCount = 0
                if (!RecordingService.isRecording) {
                    Log.i(TAG, "Triple volume down detected, requesting recording start")
                    sendBroadcast(
                        Intent(RecordingService.ACTION_START_RECORDING)
                            .setPackage(packageName)
                    )
                }
            } else {
                handler.postDelayed(resetRunnable, TAP_WINDOW_MS)
            }
        }
        return false
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
