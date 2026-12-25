package jav.vpu.android

import android.app.Activity
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Release build: no debug UI. Starts the service, offers Stop. */
class LauncherActivity : Activity() {
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply { textSize = 16f; setPadding(32, 32, 32, 16) }
        val start = Button(this).apply {
            text = "Start"
            setOnClickListener { Permissions.startService(this@LauncherActivity); refresh() }
        }
        val stop = Button(this).apply {
            text = "Stop"
            setOnClickListener { VpuService.stop(this@LauncherActivity); refresh() }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
            addView(status); addView(start); addView(stop)
        })
        Permissions.startService(this)
        refresh()
    }

    private fun refresh() = status.postDelayed({
        status.text = "Jav voice processing: ${EngineHolder.status.value}"
    }, 500)
}
