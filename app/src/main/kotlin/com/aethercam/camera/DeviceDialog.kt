package com.aethercam.camera

import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.aethercam.device.DiagnosticsReport
import com.aethercam.device.EventLog
import com.aethercam.engine.EngineVersion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun report(context: Context, model: CameraViewModel, graded: Boolean, raw: Boolean): String {
    val app = context.applicationContext as AetherApp
    val shots = app.store.all().groupingBy { it.state.name }.eachCount()
    val c = model.capabilities
    return DiagnosticsReport.build(
        mapOf(
            "device" to mapOf(
                "model" to "${Build.MANUFACTURER} ${Build.MODEL}",
                "android" to "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                "tier" to "${model.tier.label}: ${model.tier.reasons.joinToString()}",
                "camera level" to c.hardwareLevel.name,
                "raw capable" to c.hasRaw.toString(),
                "memory MB" to c.totalRamMb.toString(),
            ),
            "state" to mapOf(
                "engine" to EngineVersion.NAME,
                "preview look" to graded.toString(),
                "raw bound" to raw.toString(),
                "raw disabled after failure" to model.rawFailed.toString(),
                "thermal status" to model.thermalStatus.toString(),
                "pose coach unavailable" to model.coachUnavailable.toString(),
                "shots by state" to shots.toString(),
            ),
        ),
        EventLog.snapshot(),
    )
}

/** The debug screen. Export writes a file only where the user chooses. */
@Composable
fun DeviceDialog(model: CameraViewModel, graded: Boolean, raw: Boolean, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val save = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)!!.use {
                            it.write(report(context, model, graded, raw).toByteArray())
                        }
                    }.isSuccess
                }
                val text = if (ok) "Diagnostics saved" else "Could not save diagnostics"
                Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
            }
        }
    }
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
        dismissButton = {
            TextButton(onClick = { save.launch("aethercam-diagnostics.txt") }) {
                Text("Export diagnostics")
            }
        },
        title = { Text(model.tier.label) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(model.tier.reasons.joinToString("\n"))
                Text("Preview LUT: ${if (graded) "OpenGL ES 3" else "off"}")
                Text("RAW burst: ${if (raw) "${model.plan.rawFrames} frames" else "off"}")
                Text("Thermal status: ${model.thermalStatus}")
                Text("Coach rate: ${model.plan.analysisFps} frames per second")
            }
        },
    )
}
