package io.kimbal.pvvnlfota.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.kimbal.pvvnlfota.FotaViewModel
import io.kimbal.pvvnlfota.Phase
import io.kimbal.pvvnlfota.UiState
import gurux.serial.GXPort

class FotaActions(
    val refreshPorts: () -> Unit = {},
    val selectPort: (GXPort) -> Unit = {},
    val setMaxPayload: (Int) -> Unit = {},
    val readMeter: () -> Unit = {},
    val loadFirmware: (Uri) -> Unit = {},
    val setIdentifier: (String) -> Unit = {},
    val startTransfer: () -> Unit = {},
    val stop: () -> Unit = {},
    val activate: () -> Unit = {},
    val setActivationDelay: (Int) -> Unit = {},
    val logText: () -> String = { "" },
)

@Composable
fun FotaScreen(vm: FotaViewModel, keepScreenOn: (Boolean) -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    val actions = remember(vm) {
        FotaActions(
            refreshPorts = vm::refreshPorts, selectPort = vm::selectPort, setMaxPayload = vm::setMaxPayload,
            readMeter = vm::readMeter, loadFirmware = vm::loadFirmware, setIdentifier = vm::setIdentifier,
            startTransfer = vm::startTransfer, stop = vm::stop, activate = vm::activate,
            setActivationDelay = vm::setActivationDelay, logText = vm::logText,
        )
    }
    FotaContent(s, actions, keepScreenOn)
}

@Composable
fun FotaContent(s: UiState, vm: FotaActions, keepScreenOn: (Boolean) -> Unit = {}) {
    val ctx = LocalContext.current
    val busy = s.phase in setOf(Phase.BUSY, Phase.TRANSFERRING, Phase.ACTIVATING)
    var confirmActivate by remember { mutableStateOf(false) }

    LaunchedEffect(busy) { keepScreenOn(busy) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) vm.loadFirmware(uri)
    }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().padding(12.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("PVVNL FOTA", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text("Profile ${s.profile.name} · HDLC ${s.profile.baudRate} 8N1 · client 0x%02X".format(s.profile.clientAddress),
                style = MaterialTheme.typography.bodySmall)

            // 1. Probe and link settings
            Section("1. Optical probe") {
                if (s.ports.isEmpty()) {
                    Text("No USB probe detected. Plug in the OTG optical probe and allow USB access.")
                } else {
                    s.ports.forEach { p ->
                        FilterChip(
                            selected = p.port == s.selectedPort?.port,
                            onClick = { vm.selectPort(p) },
                            label = { Text(p.manufacturer ?: p.port) },
                            enabled = !busy,
                        )
                    }
                }
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    OutlinedButton(onClick = vm.refreshPorts, enabled = !busy) { Text("Refresh") }
                    Spacer(Modifier.width(12.dp))
                    Text("Max payload:")
                    listOf(128, 512).forEach { v ->
                        Spacer(Modifier.width(6.dp))
                        FilterChip(selected = s.maxPayload == v, onClick = { vm.setMaxPayload(v) },
                            label = { Text("$v") }, enabled = !busy)
                    }
                }
            }

            // 2. Meter
            Section("2. Meter") {
                Button(onClick = vm.readMeter, enabled = !busy && s.selectedPort != null) { Text("Connect & read meter") }
                s.meter?.let { m ->
                    InfoRow("Serial no.", m.serialNumber)
                    InfoRow("Firmware", m.firmwareVersion)
                    InfoRow("Image transfer", if (m.imageTransferEnabled) "Enabled" else "Disabled")
                    InfoRow("Block size", "${m.imageBlockSize} bytes")
                    InfoRow("Status", m.status?.toString() ?: "-")
                }
            }

            // 3. Firmware
            Section("3. Firmware image") {
                OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !busy) { Text("Choose .bin file") }
                s.firmware?.let {
                    InfoRow("File", it.name)
                    InfoRow("Size", "${it.bytes.size} bytes")
                    InfoRow("SHA-256", it.sha256.take(16) + "…")
                }
                OutlinedTextField(
                    value = s.identifier, onValueChange = vm.setIdentifier, enabled = !busy,
                    label = { Text("Image identifier") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
            }

            // 4. Transfer / verify / activate
            Section("4. Update") {
                if (s.totalBlocks > 0) {
                    LinearProgressIndicator(
                        progress = { s.sentBlocks.toFloat() / s.totalBlocks },
                        modifier = Modifier.fillMaxWidth().height(8.dp),
                    )
                    Text("Block ${s.sentBlocks} / ${s.totalBlocks}")
                }
                if (busy) Text(s.busyLabel + "…", fontWeight = FontWeight.SemiBold)
                Row {
                    Button(
                        onClick = vm.startTransfer,
                        enabled = !busy && s.firmware != null && s.selectedPort != null,
                    ) { Text("Transfer + verify") }
                    Spacer(Modifier.width(8.dp))
                    if (busy && s.phase == Phase.TRANSFERRING) {
                        OutlinedButton(onClick = vm.stop) { Text("Stop") }
                    }
                }
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Button(
                        onClick = { confirmActivate = true },
                        enabled = !busy && s.phase == Phase.VERIFIED,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB3261E)),
                    ) { Text("Activate") }
                    Spacer(Modifier.width(12.dp))
                    OutlinedTextField(
                        value = s.activationDelaySec.toString(),
                        onValueChange = { v -> v.toIntOrNull()?.let(vm.setActivationDelay) },
                        label = { Text("Restart wait (s)") }, singleLine = true, enabled = !busy,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(150.dp),
                    )
                }
                when (s.phase) {
                    Phase.VERIFIED -> Text("Image verified. Ready to activate.", color = Color(0xFF1B6E20))
                    Phase.DONE -> Text("Done. Firmware now ${s.newFirmwareVersion}", color = Color(0xFF1B6E20), fontWeight = FontWeight.Bold)
                    Phase.FAILED -> Text("Failed. See log. Tap Transfer + verify again to resume.", color = Color(0xFFB3261E))
                    else -> {}
                }
            }

            // Log
            Section("Log") {
                Row {
                    TextButton(onClick = {
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("FOTA log", vm.logText()))
                    }) { Text("Copy log") }
                }
                val listState = rememberLazyListState()
                LaunchedEffect(s.log.size) { if (s.log.isNotEmpty()) listState.scrollToItem(s.log.size - 1) }
                LazyColumn(Modifier.fillMaxWidth().height(260.dp), state = listState) {
                    items(s.log) { line ->
                        Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    }
                }
            }
        }
    }

    if (confirmActivate) {
        AlertDialog(
            onDismissRequest = { confirmActivate = false },
            title = { Text("Activate new firmware?") },
            text = { Text("Meter ${s.meter?.serialNumber ?: ""} will switch to \"${s.identifier}\" and restart. This cannot be undone from the app.") },
            confirmButton = {
                TextButton(onClick = { confirmActivate = false; vm.activate() }) { Text("Activate") }
            },
            dismissButton = { TextButton(onClick = { confirmActivate = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row {
        Text(label, Modifier.width(110.dp), style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}
