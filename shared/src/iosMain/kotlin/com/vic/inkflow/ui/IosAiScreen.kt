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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vic.inkflow.ios.IosAiClient
import com.vic.inkflow.ui.theme.DefaultAccentColor
import kotlinx.coroutines.launch

/**
 * AI ask screen (M4): paste an API key + endpoint and ask a question. The
 * request goes out through [IosAiClient] (NSURLSession, OpenAI-compatible);
 * the reply text is shown raw.
 */

/** Process-wide AI settings so the screen keeps values across navigation (Keychain later). */
object IosAiSettings {
    var endpoint: String = "https://api.openai.com/v1/chat/completions"
    var apiKey: String = ""
    var model: String = "gpt-4o-mini"
    var accent: androidx.compose.ui.graphics.Color = com.vic.inkflow.ui.theme.DefaultAccentColor
}

@Composable
fun IosAiScreen(
    isDark: Boolean,
    onBack: () -> Unit,
    noteUri: String? = null,
    source: com.vic.inkflow.data.store.DocumentSource? = null
) {
    val contentColor = glassContentColor(isDark)
    val scope = rememberCoroutineScope()

    var endpoint by remember { mutableStateOf(IosAiSettings.endpoint) }
    var apiKey by remember { mutableStateOf(IosAiSettings.apiKey) }
    var model by remember { mutableStateOf(IosAiSettings.model) }
    var question by remember { mutableStateOf("") }
    var answer by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var useAgentLoop by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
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
                text = IosStrings.aiTitle,
                color = contentColor,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(start = 12.dp)
            )
        }

        AiField(IosStrings.endpoint, endpoint, isDark, contentColor) {
            endpoint = it; IosAiSettings.endpoint = it; IosSettingsStore.saveAi()
        }
        AiField(IosStrings.apiKey, apiKey, isDark, contentColor) {
            apiKey = it; IosAiSettings.apiKey = it; IosSettingsStore.saveAi()
        }
        AiField(IosStrings.model, model, isDark, contentColor) {
            model = it; IosAiSettings.model = it; IosSettingsStore.saveAi()
        }
        AiField(IosStrings.question, question, isDark, contentColor) { question = it }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(14.dp))
                .glassClickable(onClick = { useAgentLoop = !useAgentLoop }, shape = RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Text(
                text = if (useAgentLoop) "✓ " + IosStrings.useAgent else IosStrings.useAgent,
                color = if (useAgentLoop) DefaultAccentColor else contentColor.copy(alpha = 0.75f),
                fontSize = 13.sp
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(16.dp))
                .glassClickable(
                    onClick = {
                        if (busy) return@glassClickable
                        if (apiKey.isBlank() || question.isBlank()) {
                            status = IosStrings.needKey
                            return@glassClickable
                        }
                        busy = true
                        status = IosStrings.asking
                        answer = null
                        scope.launch {
                            val client = IosAiClient(
                                endpoint = endpoint.trim(),
                                apiKey = apiKey.trim(),
                                model = model.trim()
                            )
                            val reply = if (useAgentLoop) {
                                val provider = com.vic.inkflow.ai.IosHttpAgentProvider(
                                    endpoint = endpoint.trim(),
                                    apiKey = apiKey.trim(),
                                    model = model.trim()
                                ) { body -> client.postRaw(body) }
                                val noteText = if (source != null && !noteUri.isNullOrBlank()) {
                                    val strokes = com.vic.inkflow.ui.IosEditorState(source).loadAllPages(noteUri)
                                        .values.flatten()
                                    "Note has ${strokes.size} stroke(s); " +
                                        strokes.take(20).joinToString(" ") { st ->
                                            val xs = st.points.map { it.x }
                                            val ys = st.points.map { it.y }
                                            "stroke(${st.points.size} pts, w=${st.width}, " +
                                                "bbox=(${xs.minOrNull() ?: 0f},${ys.minOrNull() ?: 0f})-(${xs.maxOrNull() ?: 0f},${ys.maxOrNull() ?: 0f}))"
                                        }
                                } else ""
                                com.vic.inkflow.ai.IosAiHost(provider).run(question.trim(), documentText = noteText)
                            } else {
                                client.ask(question.trim())
                            }
                            answer = reply
                            status = if (reply != null) IosStrings.aiDone else IosStrings.aiFailed
                            busy = false
                        }
                    },
                    shape = RoundedCornerShape(16.dp)
                )
                .padding(horizontal = 14.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            val enabled = apiKey.isNotBlank() && question.isNotBlank() && !busy
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(
                    com.vic.inkflow.ui.theme.InkIcons.Sparkle,
                    contentDescription = IosStrings.ask,
                    tint = if (enabled) DefaultAccentColor else contentColor.copy(alpha = 0.35f),
                    modifier = Modifier.size(17.dp)
                )
                Text(
                    text = if (busy) IosStrings.working else IosStrings.ask,
                    color = if (enabled) DefaultAccentColor else contentColor.copy(alpha = 0.45f),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        Text(status, color = contentColor.copy(alpha = 0.7f), fontSize = 12.sp)

        answer?.let { text ->
            Text(
                text = text.take(8000),
                color = contentColor,
                fontSize = 13.sp,
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
            )
        }
    }
}

@Composable
private fun AiField(
    label: String,
    value: String,
    isDark: Boolean,
    contentColor: Color,
    onChange: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Text(label, color = contentColor.copy(alpha = 0.55f), fontSize = 11.sp)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = TextStyle(color = contentColor, fontSize = 15.sp),
            modifier = Modifier.fillMaxWidth()
        )
    }
}
