package dev.mobilegamepad.transport

import java.io.Closeable

interface TransportSender : Closeable {
    suspend fun connect()
    fun send(bytes: ByteArray, length: Int)
}

enum class TransportMode(val label: String) {
    USB_ADB_TCP("USB / ADB TCP"),
    ROUTER_UDP("Router UDP"),
    DIRECT_UDP("Direct UDP")
}

data class TransportConfig(val mode: TransportMode, val host: String)

data class ConnectionStatus(
    val mode: String = "Disconnected",
    val target: String = "--",
    val txHz: Int = 0,
    val lastError: String? = null,
    val connected: Boolean = false
)
