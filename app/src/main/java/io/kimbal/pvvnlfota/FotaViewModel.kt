package io.kimbal.pvvnlfota

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import gurux.io.BaudRate
import gurux.io.Parity
import gurux.io.StopBits
import gurux.serial.GXPort
import gurux.serial.GXSerial
import gurux.serial.IGXSerialListener
import io.kimbal.pvvnlfota.dlms.DlmsConnection
import io.kimbal.pvvnlfota.dlms.FotaEngine
import io.kimbal.pvvnlfota.dlms.MeterInfo
import io.kimbal.pvvnlfota.dlms.MeterProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

enum class Phase { IDLE, BUSY, TRANSFERRING, VERIFIED, ACTIVATING, DONE, FAILED }

data class FirmwareFile(val name: String, val bytes: ByteArray, val sha256: String)

data class UiState(
    val profile: MeterProfile = MeterProfile.PVVNL,
    val ports: List<GXPort> = emptyList(),
    val selectedPort: GXPort? = null,
    val maxPayload: Int = 128,
    val firmware: FirmwareFile? = null,
    val identifier: String = "",
    val activationDelaySec: Int = 10,
    val meter: MeterInfo? = null,
    val phase: Phase = Phase.IDLE,
    val busyLabel: String = "",
    val sentBlocks: Int = 0,
    val totalBlocks: Int = 0,
    val newFirmwareVersion: String? = null,
    val log: List<String> = emptyList(),
)

class FotaViewModel(app: Application) : AndroidViewModel(app) {
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    private val serial = GXSerial(app as Context)
    private val cancel = AtomicBoolean(false)
    private val prefs = app.getSharedPreferences("fota", Context.MODE_PRIVATE)
    private val time = SimpleDateFormat("HH:mm:ss", Locale.US)

    init {
        serial.addListener(object : IGXSerialListener {
            override fun onPortAdded(port: GXPort) = refreshPorts()
            override fun onPortRemoved(port: GXPort, index: Int) = refreshPorts()
        })
        _state.update { it.copy(maxPayload = prefs.getInt("maxPayload", 128)) }
        refreshPorts()
        if (!MeterProfile.PVVNL.hasKeys) {
            log("PVVNL keys are missing from this build. See README (pvvnl.properties).")
        }
    }

    fun refreshPorts() {
        val ports = try { serial.ports.toList() } catch (e: Exception) { emptyList() }
        _state.update { s ->
            val keep = ports.firstOrNull { it.port == s.selectedPort?.port }
            s.copy(ports = ports, selectedPort = keep ?: ports.firstOrNull())
        }
    }

    fun selectPort(p: GXPort) = _state.update { it.copy(selectedPort = p) }

    fun setMaxPayload(v: Int) {
        prefs.edit().putInt("maxPayload", v).apply()
        _state.update { it.copy(maxPayload = v) }
    }

    fun setIdentifier(v: String) = _state.update { it.copy(identifier = v) }

    fun setActivationDelay(v: Int) = _state.update { it.copy(activationDelaySec = v.coerceIn(0, 300)) }

    fun loadFirmware(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val ctx = getApplication<Application>()
                var name = "firmware.bin"
                ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                    val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (i >= 0 && c.moveToFirst()) name = c.getString(i)
                }
                val bytes = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                val sha = MessageDigest.getInstance("SHA-256").digest(bytes)
                    .joinToString("") { "%02x".format(it) }
                _state.update {
                    it.copy(
                        firmware = FirmwareFile(name, bytes, sha),
                        identifier = name.substringBeforeLast('.'),
                        phase = if (it.phase == Phase.DONE || it.phase == Phase.FAILED) Phase.IDLE else it.phase,
                    )
                }
                log("Loaded $name (${bytes.size} bytes, sha256 ${sha.take(16)}…)")
            } catch (e: Exception) {
                log("Could not open file: ${e.message}")
            }
        }
    }

    fun stop() {
        cancel.set(true)
        log("Stop requested")
    }

    /** Connect, read serial number / firmware / image transfer state, disconnect. */
    fun readMeter() = runJob("Reading meter") { conn, engine ->
        val info = engine.readMeterInfo()
        _state.update { it.copy(meter = info) }
        conn.disconnectQuietly()
        Phase.IDLE
    }

    /** Initiate (or resume), send all blocks and verify. Activation is a separate, confirmed step. */
    fun startTransfer() {
        val s = _state.value
        val fw = s.firmware ?: return log("Pick a firmware .bin first")
        if (s.identifier.isBlank()) return log("Enter the image identifier")
        runJob("Transferring image") { conn, engine ->
            val info = engine.readMeterInfo()
            _state.update { it.copy(meter = info) }
            val key = "${info.serialNumber}|${s.identifier}|${fw.bytes.size}|${fw.sha256}"
            val resume = prefs.getString("lastInitiated", null) == key
            prefs.edit().putString("lastInitiated", key).apply()
            _state.update { it.copy(phase = Phase.TRANSFERRING) }
            engine.transferAndVerify(
                data = fw.bytes,
                identifier = s.identifier,
                resumeAllowed = resume,
                onProgress = { sent, total -> _state.update { it.copy(sentBlocks = sent, totalBlocks = total) } },
                isCancelled = { cancel.get() },
            )
            conn.disconnectQuietly()
            log("Image verified. Tap Activate to switch the meter to the new firmware.")
            Phase.VERIFIED
        }
    }

    /** Fresh association, activate, wait for restart, reconnect and read the firmware version. */
    fun activate() = runJob("Activating", Phase.ACTIVATING) { conn, engine ->
        engine.activate()
        conn.disconnectQuietly()
        serial.close()
        val delaySec = _state.value.activationDelaySec
        log("Waiting $delaySec s for the meter to restart")
        delay(delaySec * 1000L)
        var version: String? = null
        for (attempt in 1..3) {
            try {
                openSerial()
                val c2 = newConnection()
                c2.connect()
                version = FotaEngine(c2, _state.value.profile, ::log).readFirmwareVersion()
                c2.disconnectQuietly()
                break
            } catch (e: Exception) {
                log("Reconnect attempt $attempt failed: ${e.message}")
                serial.close()
                delay(5000)
            }
        }
        prefs.edit().remove("lastInitiated").apply()
        _state.update { it.copy(newFirmwareVersion = version) }
        if (version != null) {
            log("Firmware now: $version")
            Phase.DONE
        } else {
            log("Could not read the meter after activation. Check it manually with Read meter.")
            Phase.FAILED
        }
    }

    private fun newConnection() =
        DlmsConnection(serial, _state.value.profile, _state.value.maxPayload, ::log)

    private fun openSerial() {
        val port = _state.value.selectedPort ?: throw IllegalStateException("No optical probe found. Plug it in and allow USB access.")
        serial.close()
        serial.port = port
        serial.baudRate = BaudRate.forValue(_state.value.profile.baudRate)
        serial.dataBits = 8
        serial.parity = Parity.NONE
        serial.stopBits = StopBits.ONE
        serial.open()
        log("Opened ${port.manufacturer ?: port.port} at ${_state.value.profile.baudRate} 8N1")
    }

    private fun runJob(
        label: String,
        busyPhase: Phase = Phase.BUSY,
        block: suspend (DlmsConnection, FotaEngine) -> Phase,
    ) {
        if (_state.value.phase in setOf(Phase.BUSY, Phase.TRANSFERRING, Phase.ACTIVATING)) return
        if (!_state.value.profile.hasKeys) {
            log("Cannot connect: PVVNL keys are missing from this build.")
            return
        }
        cancel.set(false)
        _state.update { it.copy(phase = busyPhase, busyLabel = label) }
        viewModelScope.launch(Dispatchers.IO) {
            val start = System.currentTimeMillis()
            log("== $label ==")
            var conn: DlmsConnection? = null
            val result = try {
                openSerial()
                conn = newConnection()
                conn.connect()
                block(conn, FotaEngine(conn, _state.value.profile, ::log))
            } catch (e: Exception) {
                log("ERROR: ${e.message ?: e.javaClass.simpleName}")
                conn?.disconnectQuietly()
                if (e is InterruptedException) Phase.IDLE else Phase.FAILED
            } finally {
                try { serial.close() } catch (_: Exception) {}
            }
            log("Finished in ${(System.currentTimeMillis() - start) / 1000} s")
            _state.update { it.copy(phase = result, busyLabel = "") }
            saveLog()
        }
    }

    fun log(msg: String) {
        val line = "${time.format(Date())}  $msg"
        _state.update { it.copy(log = (it.log + line).takeLast(2000)) }
    }

    /** Keeps a per-job log file in the app's files folder (Android/data/.../files/logs). */
    private fun saveLog() {
        try {
            val dir = File(getApplication<Application>().getExternalFilesDir(null), "logs").apply { mkdirs() }
            val serialNo = _state.value.meter?.serialNumber ?: "unknown"
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            File(dir, "fota_${serialNo}_$stamp.txt").writeText(_state.value.log.joinToString("\n"))
        } catch (_: Exception) {
        }
    }

    fun logText(): String = _state.value.log.joinToString("\n")

    override fun onCleared() {
        try { serial.close() } catch (_: Exception) {}
        super.onCleared()
    }
}
