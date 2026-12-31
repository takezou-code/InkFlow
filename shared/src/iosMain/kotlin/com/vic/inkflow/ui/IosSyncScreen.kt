package com.vic.inkflow.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vic.inkflow.sync.IosSyncClient
import com.vic.inkflow.ui.theme.DefaultAccentColor
import kotlinx.coroutines.launch

/**
 * Sync screen (M2): connects to the desktop/tablet sync server with host +
 * pairing code, runs the handshake and shows the document-manifest reply.
 *
 * The client is deliberately manual (one request at a time) so the screen can
 * report exactly which step failed — the same shape as the tablet's pairing
 * flow minus discovery.
 */
@Composable
fun IosSyncScreen(
    isDark: Boolean,
    onBack: () -> Unit,
    initialNoteUri: String = "",
    onPushNote: (host: String, port: Int, psk: String, noteUri: String) -> Unit = { _, _, _, _ -> },
    onPullDoc: (host: String, port: Int, psk: String, remoteUri: String) -> Unit = { _, _, _, _ -> },
    onPullStrokes: (host: String, port: Int, psk: String, remoteUri: String) -> Unit = { _, _, _, _ -> }
) {
    val contentColor = glassContentColor(isDark)
    val scope = rememberCoroutineScope()
    var host by remember { mutableStateOf("192.168.1.100") }
    var port by remember { mutableStateOf("53531") }
    var psk by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("Not connected") }
    var manifest by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var docUri by remember { mutableStateOf(initialNoteUri) }

    suspend fun run() {
        busy = true
        status = "Connecting…"
        manifest = null
        val client = IosSyncClient(
            host = host.trim(),
            port = port.trim().toIntOrNull() ?: 53531,
            deviceId = "ios-${com.vic.inkflow.util.iosNowMillis()}",
            psk = psk.trim()
        )
        try {
            if (!client.connect()) {
                status = "Handshake failed (wrong code or unreachable)"
                return
            }
            status = "Connected (instance ${client.instanceId?.take(8)}); fetching manifest…"
            manifest = client.docManifest()
            status = if (manifest != null) "Manifest received" else "Manifest request failed"
        } finally {
            client.close()
            busy = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(22.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "‹ Library",
                color = DefaultAccentColor,
                fontSize = 15.sp,
                modifier = Modifier.glassClickable(onClick = onBack, shape = RoundedCornerShape(12.dp))
            )
            Text(
                text = "Sync",
                color = contentColor,
                fontSize = 17.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(start = 16.dp)
            )
        }

        SyncField("Host", host, isDark, contentColor) { host = it }
        SyncField("Port", port, isDark, contentColor) { port = it }
        SyncField("Pairing code", psk, isDark, contentColor) { psk = it }

        SyncField("Note URI to push", docUri, isDark, contentColor) { docUri = it }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(16.dp))
                    .glassClickable(
                        onClick = { if (!busy) scope.launch { run() } },
                        shape = RoundedCornerShape(16.dp)
                    )
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(if (busy) "Working…" else "Connect & list", color = contentColor, fontSize = 14.sp)
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(16.dp))
                    .glassClickable(
                        onClick = {
                            if (!busy && docUri.isNotBlank()) {
                                onPushNote(
                                    host.trim(),
                                    port.trim().toIntOrNull() ?: 53531,
                                    psk.trim(),
                                    docUri.trim()
                                )
                            }
                        },
                        shape = RoundedCornerShape(16.dp)
                    )
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("Push note", color = DefaultAccentColor, fontSize = 14.sp)
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(16.dp))
                    .glassClickable(
                        onClick = {
                            if (!busy && docUri.isNotBlank()) {
                                onPullDoc(
                                    host.trim(),
                                    port.trim().toIntOrNull() ?: 53531,
                                    psk.trim(),
                                    docUri.trim()
                                )
                            }
                        },
                        shape = RoundedCornerShape(16.dp)
                    )
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("Pull", color = DefaultAccentColor, fontSize = 14.sp)
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(16.dp))
                    .glassClickable(
                        onClick = {
                            if (!busy && docUri.isNotBlank()) {
                                onPullStrokes(
                                    host.trim(),
                                    port.trim().toIntOrNull() ?: 53531,
                                    psk.trim(),
                                    docUri.trim()
                                )
                            }
                        },
                        shape = RoundedCornerShape(16.dp)
                    )
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("Pull ink", color = DefaultAccentColor, fontSize = 14.sp)
            }
        }

        Text(status, color = contentColor.copy(alpha = 0.75f), fontSize = 13.sp)

        manifest?.let { text ->
            Text(
                text = text.take(4000),
                color = contentColor.copy(alpha = 0.85f),
                fontSize = 12.sp,
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
            )
        }
    }
}

@Composable
private fun SyncField(
    label: String,
    value: String,
    isDark: Boolean,
    contentColor: androidx.compose.ui.graphics.Color,
    onChange: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Text(label, color = contentColor.copy(alpha = 0.55f), fontSize = 11.sp)
        androidx.compose.foundation.text.BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = androidx.compose.ui.text.TextStyle(
                color = contentColor,
                fontSize = 15.sp
            ),
            modifier = Modifier.fillMaxWidth()
        )
    }
}
