package io.kimbal.pvvnlfota.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import com.github.takahirom.roborazzi.captureRoboImage
import gurux.dlms.objects.enums.ImageTransferStatus
import gurux.serial.GXPort
import io.kimbal.pvvnlfota.FirmwareFile
import io.kimbal.pvvnlfota.Phase
import io.kimbal.pvvnlfota.UiState
import io.kimbal.pvvnlfota.dlms.MeterInfo
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Renders the main screen in a few states to PNGs under app/screenshots/. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h1600dp-xxhdpi")
class FotaScreenshotTest {

    private val port = GXPort().apply { port = "/dev/bus/usb/001/002"; manufacturer = "FTDI: FT232R USB UART" }
    private val meter = MeterInfo(
        serialNumber = "CPL12345678", firmwareVersion = "V1.02.07",
        imageTransferEnabled = true, imageBlockSize = 192,
        status = ImageTransferStatus.IMAGE_TRANSFER_NOT_INITIATED, firstNotTransferredBlock = 0,
    )
    private val fw = FirmwareFile("PVVNL_3PH_V1.03.00.bin", ByteArray(245_760), "9f2c4e1a7b3d5e60aa11bb22cc33dd44")
    private val baseLog = listOf(
        "12:01:02  == Reading meter ==",
        "12:01:02  Opened FTDI: FT232R USB UART at 9600 8N1",
        "12:01:03  Invocation counter read: 1843",
        "12:01:03  Connecting as client 0x30 (HIGH, AUTHENTICATION_ENCRYPTION)",
        "12:01:04  HDLC link up (max payload TX 128, RX 128)",
        "12:01:05  Association established",
        "12:01:06  Meter CPL12345678, firmware V1.02.07",
    )

    private fun shot(name: String, s: UiState) {
        captureRoboImage("screenshots/$name.png") {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF0B5CAD))) {
                FotaContent(s, FotaActions())
            }
        }
    }

    @Test
    fun noProbe() = shot("1_no_probe", UiState(log = listOf("12:00:01  Waiting for optical probe")))

    @Test
    fun meterRead() = shot("2_meter_read", UiState(
        ports = listOf(port), selectedPort = port, meter = meter, firmware = fw,
        identifier = "PVVNL_3PH_V1.03.00", log = baseLog,
    ))

    @Test
    fun transferring() = shot("3_transferring", UiState(
        ports = listOf(port), selectedPort = port, meter = meter.copy(status = ImageTransferStatus.IMAGE_TRANSFER_INITIATED),
        firmware = fw, identifier = "PVVNL_3PH_V1.03.00", phase = Phase.TRANSFERRING, busyLabel = "Transferring image",
        sentBlocks = 768, totalBlocks = 1280,
        log = baseLog + listOf("12:01:07  Initiating image transfer", "12:01:07  Image 245760 bytes, 1280 blocks of 192 bytes"),
    ))

    @Test
    fun verified() = shot("4_verified", UiState(
        ports = listOf(port), selectedPort = port, meter = meter.copy(status = ImageTransferStatus.IMAGE_VERIFICATION_SUCCESSFUL),
        firmware = fw, identifier = "PVVNL_3PH_V1.03.00", phase = Phase.VERIFIED, sentBlocks = 1280, totalBlocks = 1280,
        log = baseLog + listOf("12:19:40  All 1280 blocks sent", "12:19:41  Meter confirms every block received",
            "12:19:52  Verification result: IMAGE_VERIFICATION_SUCCESSFUL"),
    ))

    @Test
    fun done() = shot("5_done", UiState(
        ports = listOf(port), selectedPort = port, meter = meter, firmware = fw, identifier = "PVVNL_3PH_V1.03.00",
        phase = Phase.DONE, sentBlocks = 1280, totalBlocks = 1280, newFirmwareVersion = "V1.03.00",
        log = baseLog + listOf("12:20:30  Activating image", "12:20:45  Firmware now: V1.03.00"),
    ))
}
