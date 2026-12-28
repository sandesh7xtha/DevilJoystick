package dev.mobilegamepad.transport

import dev.mobilegamepad.input.InputStateHolder
import dev.mobilegamepad.input.MutableGamepadState
import dev.mobilegamepad.protocol.PACKET_SIZE
import dev.mobilegamepad.protocol.PacketCodec
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class GamepadSender(private val input: InputStateHolder) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val requested = MutableStateFlow<TransportConfig?>(null)
    private val mutableStatus = MutableStateFlow(ConnectionStatus())
    val status: StateFlow<ConnectionStatus> = mutableStatus.asStateFlow()
    private val codec = PacketCodec()
    private val packetState = MutableGamepadState()
    private var sequence = 0

    init {
        scope.launch {
            requested.collectLatest { config ->
                if (config == null) {
                    mutableStatus.value = ConnectionStatus()
                } else {
                    runTransport(config)
                }
            }
        }
    }

    fun select(config: TransportConfig) {
        requested.value = config
    }

    private suspend fun runTransport(config: TransportConfig) {
        var backoffMs = 100L
        while (true) {
            val transport = senderFor(config)
            try {
                transport.connect()
                mutableStatus.value = ConnectionStatus(
                    mode = config.mode.label,
                    target = targetFor(config),
                    connected = true
                )
                sendLoop(transport, config)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: IOException) {
                mutableStatus.value = ConnectionStatus(
                    mode = config.mode.label,
                    target = targetFor(config),
                    lastError = error.message ?: error.javaClass.simpleName
                )
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(3_000L)
            } finally {
                transport.close()
            }
        }
    }

    private suspend fun sendLoop(transport: TransportSender, config: TransportConfig) {
        var lastHeartbeat = 0L
        var rateWindowStart = System.nanoTime()
        var packetsInWindow = 0
        var firstPacket = true
        while (true) {
            val changed = if (firstPacket) {
                true
            } else {
                withTimeoutOrNull(50) {
                    input.changes.receive()
                    true
                } ?: false
            }
            val now = System.nanoTime()
            if (firstPacket || changed || now - lastHeartbeat >= 50_000_000L) {
                input.copyTo(packetState)
                codec.pack(packetState, sequence++, packetState.flags)
                transport.send(codec.bytes, PACKET_SIZE)
                firstPacket = false
                lastHeartbeat = now
                packetsInWindow++
            }
            if (now - rateWindowStart >= 1_000_000_000L) {
                mutableStatus.value = ConnectionStatus(
                    mode = config.mode.label,
                    target = targetFor(config),
                    txHz = packetsInWindow,
                    connected = true
                )
                packetsInWindow = 0
                rateWindowStart = now
            }
        }
    }

    private fun targetFor(config: TransportConfig): String {
        val host = if (config.mode == TransportMode.USB_ADB_TCP) "127.0.0.1" else config.host
        return "$host:5005"
    }

    override fun close() {
        scope.cancel()
    }
}
