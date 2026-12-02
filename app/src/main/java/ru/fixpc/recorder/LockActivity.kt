package ru.fixpc.recorder

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.Toast

class LockActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        setContentView(R.layout.activity_lock)
        title = ""
        val input = findViewById<EditText>(R.id.editLockPassword)
        findViewById<Button>(R.id.btnUnlock).setOnClickListener {
            val value = input.text.toString()
            if (AppPrefs.checkPassword(this, value)) {
                AppPrefs.setLocked(this, false)
                AppPrefs.setBackgrounded(this, false)
                startActivity(Intent(this, MainActivity::class.java))
                finish()
            } else {
                input.setText("")
                Toast.makeText(this, R.string.password_wrong, Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onBackPressed() {
        moveTaskToBack(true)
    }
}
