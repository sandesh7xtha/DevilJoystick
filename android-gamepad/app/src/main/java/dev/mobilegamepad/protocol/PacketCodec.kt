package dev.mobilegamepad.protocol

import dev.mobilegamepad.input.MutableGamepadState
import java.nio.ByteBuffer
import java.nio.ByteOrder

const val PACKET_SIZE = 16

class PacketCodec {
    private val packet = ByteBuffer.allocate(PACKET_SIZE).order(ByteOrder.LITTLE_ENDIAN)
    val bytes: ByteArray = packet.array()

    fun pack(snapshot: MutableGamepadState, sequence: Int, flags: Int = 0) {
        packet.clear()
        packet.putShort(sequence.toShort())
        packet.putShort(snapshot.lx.toShort())
        packet.putShort(snapshot.ly.toShort())
        packet.putShort(snapshot.rx.toShort())
        packet.putShort(snapshot.ry.toShort())
        packet.put(snapshot.lt.toByte())
        packet.put(snapshot.rt.toByte())
        packet.putShort(snapshot.buttons.toShort())
        packet.putShort(flags.toShort())
    }
}
