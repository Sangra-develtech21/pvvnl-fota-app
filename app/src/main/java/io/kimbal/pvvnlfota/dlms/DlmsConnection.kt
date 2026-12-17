package io.kimbal.pvvnlfota.dlms

import gurux.common.IGXMedia
import gurux.common.ReceiveParameters
import gurux.dlms.GXByteBuffer
import gurux.dlms.GXDLMSClient
import gurux.dlms.GXDLMSException
import gurux.dlms.GXReplyData
import gurux.dlms.enums.Authentication
import gurux.dlms.enums.Conformance
import gurux.dlms.enums.DataType
import gurux.dlms.enums.InterfaceType
import gurux.dlms.enums.Security
import gurux.dlms.objects.GXDLMSData
import gurux.dlms.objects.GXDLMSObject
import gurux.dlms.secure.GXDLMSSecureClient

/**
 * One HDLC + DLMS association with a meter over an already opened serial media
 * (the USB optical probe). Mirrors what GXDLMS Director does when it connects.
 *
 * All calls block, so run them off the main thread.
 */
class DlmsConnection(
    private val media: IGXMedia,
    private val profile: MeterProfile,
    maxPayload: Int,
    private val log: (String) -> Unit,
) {
    val client = GXDLMSSecureClient(true).apply {
        interfaceType = InterfaceType.HDLC
        clientAddress = profile.clientAddress
        serverAddress = GXDLMSClient.getServerAddress(profile.logicalServer, profile.physicalServer)
        authentication = profile.authentication
        setPassword(profile.password.toByteArray(Charsets.US_ASCII))
        maxReceivePDUSize = profile.maxPduSize
        gbtWindowSize = 1
        proposedConformance = Conformance.forValue(profile.conformance)
        hdlcSettings.maxInfoTX = maxPayload
        hdlcSettings.maxInfoRX = maxPayload
        hdlcSettings.windowSizeTX = 1
        hdlcSettings.windowSizeRX = 1
        ciphering.security = profile.security
        ciphering.systemTitle = profile.systemTitle.toByteArray(Charsets.US_ASCII)
        ciphering.blockCipherKey = profile.blockCipherKey.toByteArray(Charsets.US_ASCII)
        ciphering.authenticationKey = profile.authenticationKey.toByteArray(Charsets.US_ASCII)
    }

    var isAssociated = false
        private set

    /** Reads the invocation counter with the public client, then opens the secured association. */
    fun connect() {
        if (profile.security != Security.NONE) {
            readInvocationCounter()
        }
        log("Connecting as client 0x%02X (%s, %s)".format(
            profile.clientAddress, profile.authentication, profile.security))
        associate()
        isAssociated = true
        log("Association established")
    }

    private fun associate() {
        val reply = GXReplyData()
        val snrm = client.snrmRequest()
        if (snrm.isNotEmpty()) {
            readDlmsPacket(snrm, reply)
            client.parseUAResponse(reply.data)
            log("HDLC link up (max payload TX ${client.hdlcSettings.maxInfoTX}, RX ${client.hdlcSettings.maxInfoRX})")
        }
        reply.clear()
        readDataBlock(client.aarqRequest(), reply)
        client.parseAareResponse(reply.data)
        reply.clear()
        if (client.authentication.value > Authentication.LOW.value) {
            for (it in client.applicationAssociationRequest) {
                readDlmsPacket(it, reply)
            }
            client.parseApplicationAssociationResponse(reply.data)
        }
    }

    private fun readInvocationCounter() {
        val add = client.clientAddress
        val auth = client.authentication
        val security = client.ciphering.security
        val challenge = client.ctoSChallenge
        try {
            client.clientAddress = profile.publicClientAddress
            client.authentication = Authentication.NONE
            client.ciphering.security = Security.NONE
            val reply = GXReplyData()
            val snrm = client.snrmRequest()
            if (snrm.isNotEmpty()) {
                readDlmsPacket(snrm, reply)
                client.parseUAResponse(reply.data)
            }
            reply.clear()
            readDataBlock(client.aarqRequest(), reply)
            client.parseAareResponse(reply.data)
            val counter = GXDLMSData(profile.frameCounterLn)
            val value = read(counter, 2)
            val next = (value as Number).toLong() + 1
            log("Invocation counter read: $next")
            disconnectQuietly()
            client.ciphering.invocationCounter = next
        } finally {
            client.clientAddress = add
            client.authentication = auth
            client.ciphering.security = security
            client.ctoSChallenge = challenge
        }
    }

    fun read(obj: GXDLMSObject, attributeIndex: Int): Any? {
        val reply = GXReplyData()
        readDataBlock(client.read(obj, attributeIndex), reply)
        if (obj.getDataType(attributeIndex) == DataType.NONE) {
            obj.setDataType(attributeIndex, reply.valueType)
        }
        return client.updateValue(obj, attributeIndex, reply.value)
    }

    fun method(frames: Array<ByteArray>): GXReplyData {
        val reply = GXReplyData()
        readDataBlock(frames, reply)
        return reply
    }

    fun disconnectQuietly() {
        try {
            val reply = GXReplyData()
            if (isAssociated) {
                try {
                    readDataBlock(client.releaseRequest(), reply)
                } catch (_: Exception) {
                }
            }
            reply.clear()
            readDlmsPacket(client.disconnectRequest(), reply)
        } catch (_: Exception) {
        } finally {
            isAssociated = false
        }
    }

    private fun readDataBlock(frames: Array<ByteArray>, reply: GXReplyData) {
        for (it in frames) {
            reply.clear()
            readDataBlock(it, reply)
        }
    }

    private fun readDataBlock(frame: ByteArray?, reply: GXReplyData) {
        if (frame == null || frame.isEmpty()) return
        readDlmsPacket(frame, reply)
        while (reply.isMoreData) {
            val next = if (reply.isStreaming) null else client.receiverReady(reply)
            readDlmsPacket(next, reply)
        }
    }

    private fun readDlmsPacket(data: ByteArray?, reply: GXReplyData) {
        if (data == null || data.isEmpty()) return
        val notify = GXReplyData()
        reply.error = 0
        val p = ReceiveParameters<ByteArray>(ByteArray::class.java).apply {
            eop = 0x7E.toByte()
            count = 5
            waitTime = profile.waitTimeMs
        }
        val rd = GXByteBuffer()
        synchronized(media.synchronous) {
            var attempts = 0
            while (true) {
                media.send(data, null)
                if (media.receive(p)) break
                if (++attempts > profile.resendCount) {
                    throw MeterTimeoutException("No reply from meter (${profile.waitTimeMs / 1000} s x ${attempts})")
                }
                log("No reply, resending ($attempts/${profile.resendCount})")
                p.setReply(null)
            }
            rd.set(p.reply)
            while (!client.getData(rd, reply, notify)) {
                p.setReply(null)
                if (notify.data.size() != 0) {
                    // Unsolicited push data: ignore and keep reading.
                    notify.clear()
                    continue
                }
                if (!media.receive(p)) {
                    throw MeterTimeoutException("Meter stopped answering mid-frame")
                }
                rd.set(p.reply)
            }
        }
        if (reply.error != 0) {
            throw GXDLMSException(reply.error)
        }
    }
}

class MeterTimeoutException(message: String) : Exception(message)
