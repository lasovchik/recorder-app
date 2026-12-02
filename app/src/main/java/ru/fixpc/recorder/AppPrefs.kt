package ru.fixpc.recorder

import android.content.Context
import android.content.SharedPreferences
import java.security.MessageDigest

object AppPrefs {
    private const val NAME = "emergency_recorder"
    private const val KEY_PASSWORD_HASH = "password_hash"
    private const val KEY_EMERGENCY_PHONE = "emergency_phone"
    private const val KEY_SMS_TEXT = "sms_text"
    private const val KEY_LOCKED = "locked"
    private const val KEY_BACKGROUNDED = "backgrounded"
    private const val SALT = "emergency-recorder-v1"

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun hasPassword(context: Context): Boolean =
        prefs(context).getString(KEY_PASSWORD_HASH, null)?.isNotBlank() == true

    fun setPassword(context: Context, password: String) {
        prefs(context).edit().putString(KEY_PASSWORD_HASH, hash(password)).apply()
    }

    fun checkPassword(context: Context, password: String): Boolean {
        val stored = prefs(context).getString(KEY_PASSWORD_HASH, null) ?: return false
        return stored == hash(password)
    }

    fun hasEmergencyPhone(context: Context): Boolean =
        prefs(context).getString(KEY_EMERGENCY_PHONE, null)?.isNotBlank() == true

    fun getEmergencyPhone(context: Context): String =
        prefs(context).getString(KEY_EMERGENCY_PHONE, null)?.trim().orEmpty()

    fun setEmergencyPhone(context: Context, phone: String) {
        prefs(context).edit().putString(KEY_EMERGENCY_PHONE, phone.trim()).apply()
    }

    fun hasSmsText(context: Context): Boolean =
        prefs(context).getString(KEY_SMS_TEXT, null)?.isNotBlank() == true

    fun getSmsText(context: Context): String =
        prefs(context).getString(KEY_SMS_TEXT, null)?.trim().orEmpty()

    fun setSmsText(context: Context, text: String) {
        prefs(context).edit().putString(KEY_SMS_TEXT, text.trim()).apply()
    }

    fun isLocked(context: Context): Boolean = prefs(context).getBoolean(KEY_LOCKED, false)

    fun setLocked(context: Context, locked: Boolean) {
        prefs(context).edit().putBoolean(KEY_LOCKED, locked).apply()
    }

    fun wasBackgrounded(context: Context): Boolean =
        prefs(context).getBoolean(KEY_BACKGROUNDED, false)

    fun setBackgrounded(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_BACKGROUNDED, value).apply()
    }

    private fun hash(password: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest((SALT + password).toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
