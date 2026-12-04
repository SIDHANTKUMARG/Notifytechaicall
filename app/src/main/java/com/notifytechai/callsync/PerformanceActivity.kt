package com.notifytechai.callsync

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity

/** Keep the old internal destination compatible; reports now live in the native bottom-tab workspace. */
class PerformanceActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(Intent(this, MainActivity::class.java).putExtra("open_tab", "reports"))
        finish()
    }
}
