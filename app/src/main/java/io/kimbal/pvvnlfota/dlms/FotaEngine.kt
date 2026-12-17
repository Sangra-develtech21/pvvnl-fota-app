package io.kimbal.pvvnlfota.dlms

import gurux.dlms.enums.DataType
import gurux.dlms.objects.GXDLMSData
import gurux.dlms.objects.GXDLMSImageTransfer
import gurux.dlms.objects.enums.ImageTransferStatus

data class MeterInfo(
    val serialNumber: String,
    val firmwareVersion: String,
    val imageTransferEnabled: Boolean,
    val imageBlockSize: Long,
    val status: ImageTransferStatus?,
    val firstNotTransferredBlock: Long,
)

/**
 * Image transfer (IC 18) steps, in the order GXDLMS Director runs them:
 * initiate -> block transfer -> verify -> activate.
 */
class FotaEngine(
    private val conn: DlmsConnection,
    private val profile: MeterProfile,
    private val log: (String) -> Unit,
) {
    private val image = GXDLMSImageTransfer(profile.imageTransferLn)

    fun readMeterInfo(): MeterInfo {
        val serial = readText(profile.serialNumberLn)
        val fw = readText(profile.firmwareVersionLn)
        val enabled = conn.read(image, 5) as? Boolean ?: false
        conn.read(image, 2)
        conn.read(image, 6)
        conn.read(image, 4)
        val info = MeterInfo(
            serialNumber = serial,
            firmwareVersion = fw,
            imageTransferEnabled = enabled,
            imageBlockSize = image.imageBlockSize,
            status = image.imageTransferStatus,
            firstNotTransferredBlock = image.imageFirstNotTransferredBlockNumber,
        )
        log("Meter ${info.serialNumber}, firmware ${info.firmwareVersion}")
        log("Image transfer enabled=${info.imageTransferEnabled}, block size=${info.imageBlockSize}, status=${info.status}")
        return info
    }

    fun readFirmwareVersion(): String = readText(profile.firmwareVersionLn)

    private fun readText(ln: String): String {
        return try {
            val d = GXDLMSData(ln)
            formatValue(conn.read(d, 2))
        } catch (e: Exception) {
            log("Could not read $ln: ${e.message}")
            "?"
        }
    }

    /**
     * Sends the image and verifies it. Resumes from the meter's
     * "first not transferred block" when the same image was already initiated.
     */
    fun transferAndVerify(
        data: ByteArray,
        identifier: String,
        resumeAllowed: Boolean,
        onProgress: (sent: Int, total: Int) -> Unit,
        isCancelled: () -> Boolean,
    ) {
        val enabled = conn.read(image, 5) as? Boolean ?: false
        if (!enabled) throw IllegalStateException("Image transfer is disabled in this meter (attribute 5).")
        conn.read(image, 2)
        if (image.imageBlockSize <= 0) throw IllegalStateException("Meter reported image block size 0.")
        val blocks = image.getImageBlocks(data)
        val total = blocks.size
        log("Image ${data.size} bytes, identifier \"$identifier\", ${total} blocks of ${image.imageBlockSize} bytes")

        conn.read(image, 6)
        var start = 0
        if (resumeAllowed && image.imageTransferStatus == ImageTransferStatus.IMAGE_TRANSFER_INITIATED) {
            conn.read(image, 4)
            val first = image.imageFirstNotTransferredBlockNumber.toInt()
            if (first in 1 until total) {
                start = first
                log("Resuming from block $start (meter already has $start blocks)")
            }
        }
        if (start == 0) {
            log("Initiating image transfer")
            conn.method(image.imageTransferInitiate(conn.client, identifier, data.size.toLong()))
        }

        onProgress(start, total)
        for (i in start until total) {
            if (isCancelled()) throw InterruptedException("Stopped by user at block $i of $total")
            conn.method(conn.client.method(image, 2, blocks[i], DataType.ARRAY))
            onProgress(i + 1, total)
        }
        log("All $total blocks sent")

        resendMissingBlocks(blocks, onProgress, isCancelled)
        verify()
    }

    private fun resendMissingBlocks(
        blocks: List<ByteArray>,
        onProgress: (Int, Int) -> Unit,
        isCancelled: () -> Boolean,
    ) {
        val status = try {
            conn.read(image, 3)
            image.imageTransferredBlocksStatus
        } catch (e: Exception) {
            log("Block status not readable (${e.message}); skipping gap check")
            return
        } ?: return
        val missing = blocks.indices.filter { it < status.length && status[it] != '1' }
        if (missing.isEmpty()) {
            log("Meter confirms every block received")
            return
        }
        log("Meter is missing ${missing.size} block(s); resending")
        for ((n, i) in missing.withIndex()) {
            if (isCancelled()) throw InterruptedException("Stopped by user while resending")
            conn.method(conn.client.method(image, 2, blocks[i], DataType.ARRAY))
            onProgress(blocks.size - missing.size + n + 1, blocks.size)
        }
    }

    private fun verify() {
        log("Verifying image")
        try {
            conn.method(image.imageVerify(conn.client))
        } catch (e: Exception) {
            // Meters often answer "temporary failure" while they check the image; poll the status.
            log("Verify answered: ${e.message}. Polling status")
        }
        val status = pollStatus(
            done = setOf(ImageTransferStatus.IMAGE_VERIFICATION_SUCCESSFUL),
            failed = setOf(ImageTransferStatus.IMAGE_VERIFICATION_FAILED),
            timeoutMs = 120_000,
        )
        log("Verification result: $status")
        try {
            conn.read(image, 7)
            image.imageActivateInfo?.forEach {
                log("Image to activate: size ${it.size}, id ${formatValue(it.identification)}")
            }
        } catch (_: Exception) {
        }
    }

    /** Activates the verified image. The meter usually restarts, so a lost link afterwards is expected. */
    fun activate(): Boolean {
        log("Activating image")
        try {
            conn.method(image.imageActivate(conn.client))
        } catch (e: MeterTimeoutException) {
            log("Meter stopped answering after activate (normal if it restarts)")
            return true
        } catch (e: Exception) {
            log("Activate answered: ${e.message}. Polling status")
        }
        return try {
            val s = pollStatus(
                done = setOf(ImageTransferStatus.IMAGE_ACTIVATION_SUCCESSFUL),
                failed = setOf(ImageTransferStatus.IMAGE_ACTIVATION_FAILED),
                timeoutMs = 60_000,
            )
            log("Activation result: $s")
            true
        } catch (e: MeterTimeoutException) {
            log("Meter stopped answering (normal if it restarts)")
            true
        }
    }

    private fun pollStatus(
        done: Set<ImageTransferStatus>,
        failed: Set<ImageTransferStatus>,
        timeoutMs: Long,
    ): ImageTransferStatus {
        val end = System.currentTimeMillis() + timeoutMs
        while (true) {
            conn.read(image, 6)
            val s = image.imageTransferStatus
            if (s in done) return s
            if (s in failed) throw IllegalStateException("Meter reported $s")
            if (System.currentTimeMillis() > end) throw IllegalStateException("Timed out waiting, last status $s")
            Thread.sleep(3000)
        }
    }

    companion object {
        fun formatValue(v: Any?): String = when (v) {
            null -> "-"
            is ByteArray -> if (v.all { it in 0x20..0x7E }) String(v, Charsets.US_ASCII)
                else v.joinToString(" ") { "%02X".format(it) }
            else -> v.toString()
        }
    }
}
