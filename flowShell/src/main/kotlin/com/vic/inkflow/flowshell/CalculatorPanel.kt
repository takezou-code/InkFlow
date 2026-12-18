package com.vic.inkflow.flowshell

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 工程計算機（Android CalcPanel / CalcEngine 的 Windows 對等）。 */
@Composable
fun CalculatorPanel(onBack: () -> Unit, initialExpr: String = "", autoEval: Boolean = false) {
    var expr by remember { mutableStateOf(initialExpr) }
    var result by remember { mutableStateOf("0") }
    var degrees by remember { mutableStateOf(true) }
    var notation by remember { mutableStateOf(CalcNotation.AUTO) }
    var history by remember { mutableStateOf(listOf<String>()) }

    fun evaluateNow() {
        val r = CalcEngine.evaluate(expr, degrees)
        result = when (r) {
            is CalcResult.Ok -> CalcEngine.format(r.value, notation)
            is CalcResult.Err -> r.message
        }
        if (r is CalcResult.Ok) {
            history = (listOf("${CalcEngine.normalise(expr)} = $result") + history).take(12)
        }
    }

    LaunchedEffect(autoEval) { if (autoEval) evaluateNow() }

    val keys = listOf(
        listOf("7", "8", "9", "(", ")", "sin", "cos"),
        listOf("4", "5", "6", "^", "!", "%", "tan"),
        listOf("1", "2", "3", "+", "-", "ln", "log"),
        listOf("0", ".", "π", "e", "*", "/", "√"),
    )

    Column(modifier = Modifier.fillMaxSize().padding(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
            Text("工程計算機", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = { degrees = !degrees }) {
                Text(if (degrees) "DEG" else "RAD")
            }
            Spacer(Modifier.padding(4.dp))
            OutlinedButton(onClick = {
                notation = when (notation) {
                    CalcNotation.AUTO -> CalcNotation.SCI
                    CalcNotation.SCI -> CalcNotation.ENG
                    else -> CalcNotation.AUTO
                }
                evaluateNow()
            }) { Text(notation.name) }
        }

        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = expr, onValueChange = { expr = it },
            label = { Text("算式（例：2sin(30)+√9）") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        Spacer(Modifier.height(12.dp))
        Text(result, style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(12.dp))

        for (row in keys) {
            Row(modifier = Modifier.fillMaxWidth()) {
                for (key in row) {
                    // 函式名（sin/cos/tan/log/ln）比單字元長：縮字級並禁止折行，
                    // 否則 7 欄寬度下會變成「s / in」兩行。
                    OutlinedButton(
                        onClick = { expr += key },
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(34.dp)
                            .padding(end = 4.dp)
                    ) {
                        Text(
                            key,
                            maxLines = 1,
                            softWrap = false,
                            fontSize = if (key.length > 1) 10.sp else 14.sp
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }

        Row(modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { expr = ""; result = "0" },
                modifier = Modifier.weight(1f).height(34.dp).padding(end = 4.dp)
            ) { Text("AC") }
            OutlinedButton(
                onClick = { expr = expr.dropLast(1) },
                modifier = Modifier.weight(1f).height(34.dp).padding(end = 4.dp)
            ) { Text("⌫") }
            Button(
                onClick = ::evaluateNow,
                modifier = Modifier.weight(2f).height(34.dp)
            ) { Text("=") }
        }

        Spacer(Modifier.height(16.dp))
        Text("歷史", style = MaterialTheme.typography.titleSmall)
        Column(modifier = Modifier.fillMaxSize().horizontalScroll(rememberScrollState())) {
            for (item in history) Text(item, style = MaterialTheme.typography.bodySmall)
        }
    }
}
