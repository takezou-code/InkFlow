package com.vic.inkflow.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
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
    var host by remember { mutableStateOf(IosSyncSettings.host) }
    var port by remember { mutableStateOf(IosSyncSettings.port.toString()) }
    var psk by remember { mutableStateOf(IosSyncSettings.psk) }
    var status by remember { mutableStateOf(IosStrings.notConnected) }
    var manifest by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var docUri by remember { mutableStateOf(initialNoteUri) }

    suspend fun run() {
        busy = true
        status = IosStrings.working
        manifest = null
        val client = IosSyncClient(
            host = host.trim(),
            port = port.trim().toIntOrNull() ?: 53531,
            deviceId = "ios-${com.vic.inkflow.util.iosNowMillis()}",
            psk = psk.trim()
        )
        try {
            if (!client.connect()) {
                status = IosStrings.handshakeFailed
                return
            }
            status = IosStrings.manifestReceived + " (${client.instanceId?.take(8)}…)"
            manifest = client.docManifest()
            status = if (manifest != null) IosStrings.manifestReceived else IosStrings.manifestFailed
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
                .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(20.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .glassClickable(onClick = onBack, shape = RoundedCornerShape(10.dp))
                    .padding(4.dp)
            ) {
                Icon(
                    com.vic.inkflow.ui.theme.InkIcons.ChevronLeft,
                    contentDescription = IosStrings.back,
                    tint = DefaultAccentColor,
                    modifier = Modifier.size(20.dp)
                )
                Text(IosStrings.back, color = DefaultAccentColor, fontSize = 14.sp)
            }
            Text(
                text = IosStrings.syncTitle,
                color = contentColor,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(start = 12.dp)
            )
        }

        SyncField(IosStrings.host, host, isDark, contentColor) { host = it; IosSyncSettings.host = it; IosSettingsStore.saveSync() }
        SyncField(IosStrings.port, port, isDark, contentColor) {
            port = it
            port.trim().toIntOrNull()?.let { n -> IosSyncSettings.port = n; IosSettingsStore.saveSync() }
        }
        SyncField(IosStrings.pairingCode, psk, isDark, contentColor) { psk = it; IosSyncSettings.psk = it; IosSettingsStore.saveSync() }

        SyncField(IosStrings.noteUri, docUri, isDark, contentColor) { docUri = it }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SyncAction(if (busy) IosStrings.working else IosStrings.connect, contentColor, isDark, Modifier.weight(1f), com.vic.inkflow.ui.theme.InkIcons.Sync) {
                if (!busy) scope.launch { run() }
            }
            SyncAction(IosStrings.push, DefaultAccentColor, isDark, Modifier.weight(1f), com.vic.inkflow.ui.theme.InkIcons.ArrowUp) {
                if (!busy && docUri.isNotBlank()) {
                    onPushNote(
                        host.trim(),
                        port.trim().toIntOrNull() ?: 53531,
                        psk.trim(),
                        docUri.trim()
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SyncAction(IosStrings.pull, DefaultAccentColor, isDark, Modifier.weight(1f), com.vic.inkflow.ui.theme.InkIcons.Download) {
                if (!busy && docUri.isNotBlank()) {
                    onPullDoc(host.trim(), port.trim().toIntOrNull() ?: 53531, psk.trim(), docUri.trim())
                }
            }
            SyncAction(IosStrings.pullInk, DefaultAccentColor, isDark, Modifier.weight(1f), com.vic.inkflow.ui.theme.InkIcons.Pen) {
                if (!busy && docUri.isNotBlank()) {
                    onPullStrokes(host.trim(), port.trim().toIntOrNull() ?: 53531, psk.trim(), docUri.trim())
                }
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
private fun SyncAction(
    label: String,
    color: androidx.compose.ui.graphics.Color,
    isDark: Boolean,
    modifier: Modifier = Modifier,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(14.dp))
            .glassClickable(onClick = onClick, shape = RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (icon != null) {
                Icon(icon, contentDescription = label, tint = color, modifier = Modifier.size(17.dp))
            }
            Text(label, color = color, fontSize = 13.sp)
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
