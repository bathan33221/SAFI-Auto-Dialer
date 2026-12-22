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
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    AccessGateScreen()
                }
            }
        }
    }
}

@Composable
fun AccessGateScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val accessManager = remember { AccessManager(context) }

    var name by remember { mutableStateOf(accessManager.getSavedName()) }
    var username by remember { mutableStateOf(accessManager.getSavedUsername()) }
    var accessState by remember { mutableStateOf("checking") } // checking, input, pending, rejected, approved
    var statusMessage by remember { mutableStateOf("Verifying access...") }
    var isLoading by remember { mutableStateOf(false) }

    fun verify(u: String, n: String) {
        if (u.isBlank()) {
            accessState = "input"
            statusMessage = "Please enter your username."
            return
        }
        isLoading = true
        scope.launch {
            val res = accessManager.requestOrCheckAccess(u, n)
            isLoading = false
            accessManager.saveUser(u, n)
            accessState = when (res.status) {
                "approved" -> "approved"
                "pending" -> "pending"
                "rejected" -> "rejected"
                else -> "input"
            }
            statusMessage = res.message
        }
    }

    LaunchedEffect(Unit) {
        val savedU = accessManager.getSavedUsername()
        if (savedU.isNotBlank()) {
            verify(savedU, accessManager.getSavedName())
        } else {
            accessState = "input"
            statusMessage = "Enter your full name and username to request access."
        }
    }

    if (accessState == "approved") {
        AutoDialerHomeScreen()
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Safi Business", style = MaterialTheme.typography.headlineMedium)
        Spacer(modifier = Modifier.height(8.dp))
        Text(statusMessage, style = MaterialTheme.typography.bodyMedium)
        Spacer(modifier = Modifier.height(20.dp))

        if (accessState == "checking" || isLoading) {
            CircularProgressIndicator()
            Spacer(modifier = Modifier.height(16.dp))
        } else if (accessState == "pending" || accessState == "rejected") {
            Text("Username: @$username", style = MaterialTheme.typography.titleSmall)
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                modifier = Modifier.fillMaxWidth(),
                onClick = { verify(username, name) }
            ) {
                Text("Check Approval Status")
            }
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    accessManager.clearUser()
                    accessState = "input"
                    statusMessage = "Enter a different username."
                }
            ) {
                Text("Change Username")
            }
        } else {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Full Name") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(
                value = username,
                onValueChange = { username = it.trim().lowercase() },
                label = { Text("Username") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    if (username.isBlank() || name.isBlank()) {
                        Toast.makeText(context, "Please enter both name and username", Toast.LENGTH_SHORT).show()
                    } else {
                        verify(username, name)
                    }
                }
            ) {
                Text("Request Access")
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
    var stepDelay by remember { mutableStateOf(queueManager.loadStepDelay()) }
    var betweenDelay by remember { mutableStateOf(queueManager.loadBetweenDelay()) }
    var jitter by remember { mutableStateOf(queueManager.loadJitter()) }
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
        Text("Safi Business", style = MaterialTheme.typography.headlineSmall)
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
                queueManager.saveStepDelay(stepDelay)
                queueManager.saveBetweenDelay(betweenDelay)
            }) { Text("TikTok") }
            OutlinedButton(onClick = {
                buttonText = "Next"
                stepDelay = "1000"
                betweenDelay = "3500"
                queueManager.saveStepDelay(stepDelay)
                queueManager.saveBetweenDelay(betweenDelay)
            }) { Text("WhatsApp") }
            OutlinedButton(onClick = {
                buttonText = "Continue"
                stepDelay = "1100"
                betweenDelay = "3200"
                queueManager.saveStepDelay(stepDelay)
                queueManager.saveBetweenDelay(betweenDelay)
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
                onValueChange = {
                    val clean = it.filter { ch -> ch.isDigit() }
                    stepDelay = clean
                    queueManager.saveStepDelay(clean)
                },
                label = { Text("Step ms") },
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = betweenDelay,
                onValueChange = {
                    val clean = it.filter { ch -> ch.isDigit() }
                    betweenDelay = clean
                    queueManager.saveBetweenDelay(clean)
                },
                label = { Text("Next ms") },
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = jitter,
                onValueChange = {
                    val clean = it.filter { ch -> ch.isDigit() }
                    jitter = clean
                    queueManager.saveJitter(clean)
                },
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
                Toast.makeText(context, "Please enable 2. Overlay permission first", Toast.LENGTH_LONG).show()
            } else {
                val cfg = buildConfig()
                val list = queueManager.parseNumbers(rawNumbers, cfg)
                if (list.isEmpty()) {
                    Toast.makeText(context, "Please enter at least 1 valid number", Toast.LENGTH_SHORT).show()
                } else {
                    try {
                        val overlayIntent = Intent(context, FloatingOverlayService::class.java)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            context.startForegroundService(overlayIntent)
                        } else {
                            context.startService(overlayIntent)
                        }
                    } catch (_: Exception) {
                        Toast.makeText(context, "Failed to start overlay", Toast.LENGTH_SHORT).show()
                    }
                    AutoDialAccessibilityService.instance?.startQueue(list, startIdx, cfg)
                        ?: Toast.makeText(
                            context,
                            "Please enable Safi Business in 1. Accessibility first",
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
