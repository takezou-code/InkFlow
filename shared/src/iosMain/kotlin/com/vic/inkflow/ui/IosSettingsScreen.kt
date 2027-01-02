package com.vic.inkflow.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vic.inkflow.data.store.DocumentSource
import com.vic.inkflow.ui.theme.DefaultAccentColor
import com.vic.inkflow.ui.theme.InkIcons

/**
 * Settings for the iOS shell (M4): AI endpoint/key/model, appearance, accent
 * colour (only changes the palette from the shared AccentPresets — no brand
 * literals), sync defaults. Values live in [IosAiSettings] for the session.
 */
@Composable
fun IosSettingsScreen(
    isDark: Boolean,
    source: DocumentSource,
    onBack: () -> Unit
) {
    val contentColor = glassContentColor(isDark)
    var accent by remember { mutableStateOf(IosAiSettings.accent) }
    var showAccent by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        SettingsBar(isDark, contentColor, onBack)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(22.dp))
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(IosStrings.aiSection, color = contentColor, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            SettingsField(IosStrings.endpoint, IosAiSettings.endpoint, isDark, contentColor) { IosAiSettings.endpoint = it; IosSettingsStore.saveAi() }
            SettingsField(IosStrings.apiKey, IosAiSettings.apiKey, isDark, contentColor) { IosAiSettings.apiKey = it; IosSettingsStore.saveAi() }
            SettingsField(IosStrings.model, IosAiSettings.model, isDark, contentColor) { IosAiSettings.model = it; IosSettingsStore.saveAi() }

            Text(IosStrings.appearanceSection, color = contentColor, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(IosStrings.accentColor, color = contentColor, fontSize = 14.sp)
                    Text(
                        text = IosStrings.accentHint,
                        color = contentColor.copy(alpha = 0.55f),
                        fontSize = 12.sp
                    )
                }
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .background(accent, RoundedCornerShape(15.dp))
                        .glassClickable(onClick = { showAccent = !showAccent }, shape = RoundedCornerShape(15.dp))
                )
            }
            if (showAccent) {
                val presets = com.vic.inkflow.ui.theme.AccentPresets
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    presets.chunked(4).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            row.forEach { p ->
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .background(p.color, RoundedCornerShape(17.dp))
                                            .glassClickable(
                                                onClick = {
                                                    accent = p.color
                                                    IosAiSettings.accent = p.color
                                                    IosSettingsStore.saveAccent()
                                                },
                                                shape = RoundedCornerShape(17.dp)
                                            )
                                    )
                                    Text(p.label, color = contentColor.copy(alpha = 0.6f), fontSize = 10.sp)
                                }
                            }
                        }
                    }
                }
            }

            Text(IosStrings.aboutSection, color = contentColor, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(
                text = "InkFlow for iOS · " + IosStrings.aboutBody,
                color = contentColor.copy(alpha = 0.65f),
                fontSize = 13.sp
            )
        }
    }
}

@Composable
private fun SettingsBar(isDark: Boolean, contentColor: Color, onBack: () -> Unit) {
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
            Icon(InkIcons.ChevronLeft, contentDescription = IosStrings.back, tint = DefaultAccentColor, modifier = Modifier.size(20.dp))
            Text(IosStrings.back, color = DefaultAccentColor, fontSize = 15.sp)
        }
        Text(
            text = IosStrings.settings,
            color = contentColor,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(start = 12.dp)
        )
    }
}

@Composable
private fun SettingsField(
    label: String,
    value: String,
    isDark: Boolean,
    contentColor: Color,
    onChange: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Text(label, color = contentColor.copy(alpha = 0.55f), fontSize = 11.sp)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = TextStyle(color = contentColor, fontSize = 14.sp),
            modifier = Modifier.fillMaxWidth()
        )
    }
}
