package dev.pebblelog.systemfixture.host

import android.app.Activity
import android.os.Bundle
import android.widget.TextView

class ConsentActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply { text = "PebbleLog 合成事件验收" })
    }
}
