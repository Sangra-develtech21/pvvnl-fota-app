package io.kimbal.pvvnlfota.dlms

import gurux.dlms.enums.Authentication
import gurux.dlms.enums.Security
import io.kimbal.pvvnlfota.BuildConfig

/**
 * Connection settings for one utility project, matching the GXDLMS Director device profile.
 * Secrets (password and keys) come from BuildConfig, which is filled from the git-ignored
 * pvvnl.properties file at build time.
 */
data class MeterProfile(
    val name: String,
    val baudRate: Int,
    val clientAddress: Int,
    val logicalServer: Int,
    val physicalServer: Int,
    val authentication: Authentication,
    val security: Security,
    val password: String,
    val systemTitle: String,
    val blockCipherKey: String,
    val authenticationKey: String,
    /** Logical name of the invocation (frame) counter read by the public client. */
    val frameCounterLn: String,
    val publicClientAddress: Int,
    val conformance: Int,
    val maxPduSize: Int,
    val waitTimeMs: Int,
    val resendCount: Int,
    val imageTransferLn: String,
    val firmwareVersionLn: String,
    val serialNumberLn: String,
) {
    val hasKeys: Boolean
        get() = listOf(password, systemTitle, blockCipherKey, authenticationKey)
            .none { it.isBlank() || it == "CHANGE_ME" }

    companion object {
        /** PVVNL profile, copied from the GXDLMS Director "PVVNL" device (Crystal Power meters). */
        val PVVNL = MeterProfile(
            name = "PVVNL",
            baudRate = 9600,
            clientAddress = 0x30,
            logicalServer = 0,
            physicalServer = 1,
            authentication = Authentication.HIGH,
            security = Security.AUTHENTICATION_ENCRYPTION,
            password = BuildConfig.PVVNL_PASSWORD,
            systemTitle = BuildConfig.PVVNL_SYSTEM_TITLE,
            blockCipherKey = BuildConfig.PVVNL_BLOCK_CIPHER_KEY,
            authenticationKey = BuildConfig.PVVNL_AUTHENTICATION_KEY,
            frameCounterLn = "0.0.43.1.3.255",
            publicClientAddress = 0x10,
            conformance = 12220486,
            maxPduSize = 0xFFFF,
            waitTimeMs = 15_000,
            resendCount = 3,
            imageTransferLn = "0.0.44.0.0.255",
            firmwareVersionLn = "1.0.0.2.0.255",
            serialNumberLn = "0.0.96.1.0.255",
        )
    }
}
