package ru.fixpc.recorder

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class MainActivity : Activity() {

    companion object {
        private const val REQ_PERMS = 101
        private const val REQ_SMS = 102
    }

    private lateinit var status: TextView
    private lateinit var stateText: TextView
    private lateinit var timerText: TextView
    private lateinit var btnToggle: Button
    private val handler = Handler(Looper.getMainLooper())
    private var autostartShown = false
    private var timerRunning = false

    private val timerRunnable = object : Runnable {
        override fun run() {
            updateTimer()
            handler.postDelayed(this, 1000L)
        }
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == RecordingService.ACTION_RECORDING_STATE) updateStatus()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mustLock = AppPrefs.isLocked(this) ||
            (AppPrefs.wasBackgrounded(this) && RecordingService.isRecording && AppPrefs.hasPassword(this))
        if (mustLock) {
            if (RecordingService.isRecording && AppPrefs.hasPassword(this)) {
                startActivity(Intent(this, LockActivity::class.java))
                finish()
                return
            }
            AppPrefs.setLocked(this, false)
        }
        setContentView(R.layout.activity_main)
        status = findViewById(R.id.txtStatus)
        stateText = findViewById(R.id.txtState)
        timerText = findViewById(R.id.txtTimer)
        btnToggle = findViewById(R.id.btnToggle)
        btnToggle.setOnClickListener {
            if (RecordingService.isRecording) stopRecording() else requestPermissionsAndStart()
        }
        findViewById<ImageButton>(R.id.btnMenu).setOnClickListener { showMenu(it) }
        updateStatus()
    }

    override fun onStart() {
        super.onStart()
        AppPrefs.setBackgrounded(this, false)
        val filter = IntentFilter(RecordingService.ACTION_RECORDING_STATE)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(stateReceiver, filter)
        }
        updateStatus()
    }

    override fun onStop() {
        AppPrefs.setBackgrounded(this, true)
        if (RecordingService.isRecording && AppPrefs.hasPassword(this)) {
            AppPrefs.setLocked(this, true)
        }
        handler.removeCallbacks(timerRunnable)
        timerRunning = false
        try {
            unregisterReceiver(stateReceiver)
        } catch (_: Exception) {
        }
        super.onStop()
    }

    private fun updateStatus() {
        val active = RecordingService.isRecording
        updateTimerVisibility(active)
        val color = getColor(if (active) R.color.recorder_red_light else R.color.recorder_green_light)
        stateText.text = getString(
            if (active) R.string.status_recording else R.string.status_not_recording
        )
        stateText.setTextColor(color)
        btnToggle.text = getString(
            if (active) R.string.btn_stop_recording else R.string.btn_start_recording
        )
        btnToggle.setBackgroundResource(
            if (active) R.drawable.bg_button_red else R.drawable.bg_button_green
        )
        btnToggle.setTextColor(getColor(R.color.recorder_on_primary))
        status.text = getString(
            if (active) R.string.status_recording_hint else R.string.status_idle_hint
        )
    }

    private fun updateTimerVisibility(active: Boolean) {
        if (!active) {
            handler.removeCallbacks(timerRunnable)
            timerRunning = false
            timerText.visibility = View.GONE
            return
        }
        timerText.visibility = View.VISIBLE
        timerText.setTextColor(getColor(R.color.recorder_red_light))
        updateTimer()
        if (!timerRunning) {
            timerRunning = true
            handler.postDelayed(timerRunnable, 1000L)
        }
    }

    private fun updateTimer() {
        val startedAt = RecordingService.recordingStartedAt
        if (startedAt <= 0L) {
            timerText.text = "00:00"
            return
        }
        val total = ((System.currentTimeMillis() - startedAt) / 1000L).coerceAtLeast(0L)
        val hours = total / 3600L
        val minutes = (total % 3600L) / 60L
        val seconds = total % 60L
        timerText.text = if (hours > 0L) {
            String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    private fun showMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menuInflater.inflate(R.menu.main_menu, popup.menu)
        popup.menu.findItem(R.id.action_password).setTitle(
            if (AppPrefs.hasPassword(this)) R.string.menu_password_change else R.string.menu_password_set
        )
        popup.menu.findItem(R.id.action_phone).setTitle(
            if (AppPrefs.hasEmergencyPhone(this)) R.string.menu_phone_change else R.string.menu_phone_set
        )
        popup.menu.findItem(R.id.action_sms_text).setTitle(
            if (AppPrefs.hasSmsText(this)) R.string.menu_sms_text_change else R.string.menu_sms_text_set
        )
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_accessibility -> {
                    openAccessibilitySettings()
                    true
                }
                R.id.action_autostart -> {
                    autostartShown = false
                    requestBatteryExemption()
                    true
                }
                R.id.action_password -> {
                    showSetPasswordDialog()
                    true
                }
                R.id.action_phone -> {
                    if (hasSmsPermission()) {
                        showSetPhoneDialog()
                    } else {
                        requestPermissions(arrayOf(Manifest.permission.SEND_SMS), REQ_SMS)
                    }
                    true
                }
                R.id.action_sms_text -> {
                    showSmsTextDialog()
                    true
                }
                R.id.action_help -> {
                    showHelp()
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun showHelp() {
        AlertDialog.Builder(this)
            .setTitle(R.string.menu_help)
            .setMessage(R.string.status_initial)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun showSetPasswordDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_password, null)
        val input = view.findViewById<EditText>(R.id.editPassword)
        AlertDialog.Builder(this)
            .setTitle(
                if (AppPrefs.hasPassword(this)) R.string.menu_password_change
                else R.string.menu_password_set
            )
            .setView(view)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val value = input.text.toString()
                if (value.isEmpty()) {
                    Toast.makeText(this, R.string.password_empty, Toast.LENGTH_SHORT).show()
                } else {
                    AppPrefs.setPassword(this, value)
                    Toast.makeText(this, R.string.password_saved, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showSetPhoneDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_phone, null)
        val input = view.findViewById<EditText>(R.id.editPhone)
        input.setText(AppPrefs.getEmergencyPhone(this))
        AlertDialog.Builder(this)
            .setTitle(
                if (AppPrefs.hasEmergencyPhone(this)) R.string.menu_phone_change
                else R.string.menu_phone_set
            )
            .setView(view)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val value = input.text.toString().trim()
                when {
                    value.isEmpty() -> Toast.makeText(this, R.string.phone_empty, Toast.LENGTH_SHORT).show()
                    value.any { it.isLetter() } -> Toast.makeText(this, R.string.phone_invalid, Toast.LENGTH_SHORT).show()
                    else -> {
                        AppPrefs.setEmergencyPhone(this, value)
                        Toast.makeText(this, R.string.phone_saved, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showSmsTextDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_sms_text, null)
        val input = view.findViewById<EditText>(R.id.editSmsText)
        input.setText(AppPrefs.getSmsText(this))
        AlertDialog.Builder(this)
            .setTitle(
                if (AppPrefs.hasSmsText(this)) R.string.menu_sms_text_change
                else R.string.menu_sms_text_set
            )
            .setView(view)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val value = input.text.toString().trim()
                if (value.isEmpty()) {
                    Toast.makeText(this, R.string.sms_text_empty, Toast.LENGTH_SHORT).show()
                } else {
                    AppPrefs.setSmsText(this, value)
                    Toast.makeText(this, R.string.sms_text_saved, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun hasSmsPermission(): Boolean =
        checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    private fun requestPermissionsAndStart() {
        val missing = ArrayList<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (AppPrefs.hasEmergencyPhone(this) && !hasSmsPermission()) {
            missing.add(Manifest.permission.SEND_SMS)
        }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), REQ_PERMS) else launchAll()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_SMS) {
            if (hasSmsPermission()) {
                showSetPhoneDialog()
            } else {
                Toast.makeText(this, R.string.err_sms, Toast.LENGTH_LONG).show()
            }
            return
        }
        if (requestCode != REQ_PERMS) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            launchAll()
            if (AppPrefs.hasEmergencyPhone(this) && !hasSmsPermission()) {
                Toast.makeText(this, R.string.err_sms, Toast.LENGTH_LONG).show()
            }
        } else {
            status.text = getString(R.string.err_audio)
            Toast.makeText(this, R.string.err_audio, Toast.LENGTH_LONG).show()
        }
    }

    private fun launchAll() {
        startRecorderService(startRecording = true)
        status.text = getString(R.string.status_started)
    }

    private fun requestBatteryExemption() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (e: Exception) {
                try {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                } catch (_: Exception) {
                }
                Toast.makeText(this, R.string.autostart_manual, Toast.LENGTH_LONG).show()
            }
        } else {
            openAutostart()
        }
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
    }

    private fun startRecorderService(startRecording: Boolean = false) {
        val intent = Intent(this, RecordingService::class.java)
        if (startRecording) intent.action = RecordingService.ACTION_START_RECORDING
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
    }

    private fun stopRecording() {
        val intent = Intent(this, RecordingService::class.java)
            .setAction(RecordingService.ACTION_STOP)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        handler.postDelayed({ updateStatus() }, 300L)
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            Toast.makeText(this, R.string.accessibility_hint, Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, R.string.accessibility_error, Toast.LENGTH_LONG).show()
        }
    }

    private fun openAutostart() {
        if (autostartShown) return
        autostartShown = true
        val candidates = listOf(
            ComponentName(
                "com.hihonor.systemmanager",
                "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
            ),
            ComponentName(
                "com.hihonor.systemmanager",
                "com.hihonor.systemmanager.appcontrol.activity.StartupAppControlActivity"
            ),
            ComponentName(
                "com.huawei.systemmanager",
                "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
            ),
            ComponentName(
                "com.huawei.systemmanager",
                "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"
            )
        )
        for (component in candidates) {
            try {
                startActivity(Intent().setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: Exception) {
            }
        }
        try {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
        }
        Toast.makeText(this, R.string.autostart_manual, Toast.LENGTH_LONG).show()
    }
}
