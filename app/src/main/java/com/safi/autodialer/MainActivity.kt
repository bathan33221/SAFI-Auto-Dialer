package com.safi.autodialer

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    AutoDialerHomeScreen()
                }
            }
        }
    }
}

@Composable
fun AutoDialerHomeScreen() {
    val context = LocalContext.current
    val queueManager = remember { NumberQueueManager(context) }
    val status by AutoDialAccessibilityService.status.collectAsState()

    var rawNumbers by remember { mutableStateOf(queueManager.loadNumbers().joinToString("\n")) }
    var countryCode by remember { mutableStateOf("+92") }
    var stripCode by remember { mutableStateOf(false) }
    var prependCode by remember { mutableStateOf(false) }
    var buttonText by remember { mutableStateOf("Send") }
    var inputHint by remember { mutableStateOf("") }
    var stepDelay by remember { mutableStateOf("1200") }
    var betweenDelay by remember { mutableStateOf("3500") }
    var jitter by remember { mutableStateOf("600") }
    var savedIndex by remember { mutableIntStateOf(queueManager.loadLastIndex()) }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let {
            try {
                context.contentResolver.openInputStream(it)?.bufferedReader()?.use { reader ->
                    rawNumbers = reader.readText()
                }
            } catch (_: Exception) {
                Toast.makeText(context, "Could not read file", Toast.LENGTH_SHORT).show()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("SAFI Auto Dialer", style = MaterialTheme.typography.headlineSmall)
        Text("Status: ${status.state} | ${status.lastLog}", style = MaterialTheme.typography.bodySmall)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                modifier = Modifier.weight(1f),
                onClick = {
                    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
            ) {
                Text("1. Accessibility")
            }
            Button(
                modifier = Modifier.weight(1f),
                onClick = {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    )
                    context.startActivity(intent)
                }
            ) {
                Text("2. Overlay")
            }
        }

        Text("1-Tap Presets", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                buttonText = "Send code"
                stepDelay = "1300"
                betweenDelay = "4000"
            }) { Text("TikTok") }
            OutlinedButton(onClick = {
                buttonText = "Next"
                stepDelay = "1000"
                betweenDelay = "3500"
            }) { Text("WhatsApp") }
            OutlinedButton(onClick = {
                buttonText = "Continue"
                stepDelay = "1100"
                betweenDelay = "3200"
            }) { Text("Telegram") }
        }

        OutlinedTextField(
            value = buttonText,
            onValueChange = { buttonText = it },
            label = { Text("Target Button Text (Send / Next / Continue)") },
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = inputHint,
            onValueChange = { inputHint = it },
            label = { Text("Phone Input Hint (Optional)") },
            modifier = Modifier.fillMaxWidth()
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = stepDelay,
                onValueChange = { stepDelay = it.filter { ch -> ch.isDigit() } },
                label = { Text("Step ms") },
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = betweenDelay,
                onValueChange = { betweenDelay = it.filter { ch -> ch.isDigit() } },
                label = { Text("Next ms") },
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = jitter,
                onValueChange = { jitter = it.filter { ch -> ch.isDigit() } },
                label = { Text("Jitter ms") },
                modifier = Modifier.weight(1f)
            )
        }

        OutlinedTextField(
            value = countryCode,
            onValueChange = { countryCode = it },
            label = { Text("Country Code (e.g. +92)") },
            modifier = Modifier.fillMaxWidth()
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = stripCode, onCheckedChange = { stripCode = it })
            Text("Strip Code")
            Spacer(modifier = Modifier.width(16.dp))
            Checkbox(checked = prependCode, onCheckedChange = { prependCode = it })
            Text("Prepend Code")
        }

        OutlinedTextField(
            value = rawNumbers,
            onValueChange = { rawNumbers = it },
            label = { Text("Paste Numbers (one per line or comma separated)") },
            modifier = Modifier
                .fillMaxWidth()
                .height(140.dp)
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                modifier = Modifier.weight(1f),
                onClick = { filePicker.launch("text/plain") }
            ) {
                Text("Load .txt File")
            }
            OutlinedButton(
                modifier = Modifier.weight(1f),
                onClick = {
                    queueManager.clearSession()
                    rawNumbers = ""
                    savedIndex = 0
                }
            ) {
                Text("Clear")
            }
        }

        val buildConfig = {
            DialConfig(
                countryCode = countryCode,
                stripCountryCode = stripCode,
                prependCountryCode = prependCode,
                targetButtonText = buttonText,
                phoneInputHint = inputHint,
                stepDelayMs = stepDelay.toLongOrNull() ?: 1200L,
                betweenNumbersDelayMs = betweenDelay.toLongOrNull() ?: 3500L,
                jitterMs = jitter.toLongOrNull() ?: 600L
            )
        }

        val startOverlayAndQueue = { startIdx: Int ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(context)) {
                Toast.makeText(context, "Pehle 2. Overlay permission ON karein", Toast.LENGTH_LONG).show()
            } else {
                val cfg = buildConfig()
                val list = queueManager.parseNumbers(rawNumbers, cfg)
                if (list.isEmpty()) {
                    Toast.makeText(context, "Kam az kam 1 valid number daalein", Toast.LENGTH_SHORT).show()
                } else {
                    try {
                        val overlayIntent = Intent(context, FloatingOverlayService::class.java)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            context.startForegroundService(overlayIntent)
                        } else {
                            context.startService(overlayIntent)
                        }
                    } catch (_: Exception) {
                        Toast.makeText(context, "Overlay start nahi hua", Toast.LENGTH_SHORT).show()
                    }
                    AutoDialAccessibilityService.instance?.startQueue(list, startIdx, cfg)
                        ?: Toast.makeText(
                            context,
                            "Pehle 1. Accessibility mein SAFI Auto Dialer ON karein",
                            Toast.LENGTH_LONG
                        ).show()
                }
            }
        }

        Button(
            modifier = Modifier.fillMaxWidth(),
            onClick = { startOverlayAndQueue(0) }
        ) {
            Text("Start Queue (with Floating Box)")
        }

        if (savedIndex > 0) {
            OutlinedButton(
                modifier = Modifier.fillMaxWidth(),
                onClick = { startOverlayAndQueue(savedIndex) }
            ) {
                Text("Resume from #$savedIndex")
            }
        }
    }
}
