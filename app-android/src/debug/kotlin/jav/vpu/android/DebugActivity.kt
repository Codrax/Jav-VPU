package jav.vpu.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import jav.vpu.debugui.VpuDebugScreen

/** Debug build only: realtime view of the VPU running in [VpuService]. */
class DebugActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Permissions.startService(this)
        setContent {
            val engine by EngineHolder.engine.collectAsState()
            val status by EngineHolder.status.collectAsState()
            val e = engine
            if (e != null) {
                VpuDebugScreen(
                    e,
                    modifier = Modifier.safeDrawingPadding(),
                    onConfigChange = { c ->
                        val reload = c.processor != EngineHolder.loadConfig(this).processor
                        EngineHolder.saveConfig(this, c)
                        if (reload) Thread { EngineHolder.restart(this) }.start()
                    },
                    processors = remember { EngineHolder.processors(this) },
                    hostActions = { OutlinedButton(onClick = { VpuService.stop(this) }) { Text("Stop service") } },
                )
            } else {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    Surface(Modifier.fillMaxSize()) {
                        Column(
                            Modifier.safeDrawingPadding().padding(24.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(status)
                            if (status == "Not running") Button(onClick = { Permissions.startService(this@DebugActivity) }) { Text("Start") }
                        }
                    }
                }
            }
        }
    }
}
