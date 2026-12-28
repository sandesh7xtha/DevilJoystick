package dev.mobilegamepad.transport

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

object UdpDiscovery {
    suspend fun discover(): String? {
        DatagramSocket().use { socket ->
            socket.broadcast = true
            socket.soTimeout = 700
            val message = "VGPD?".toByteArray(Charsets.UTF_8)
            val target = DatagramPacket(
                message,
                message.size,
                InetAddress.getByName("255.255.255.255"),
                5006
            )
            socket.send(target)
            val response = ByteArray(256)
            val packet = DatagramPacket(response, response.size)
            return try {
                socket.receive(packet)
                val payload = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                if (payload.startsWith("VGPD:")) packet.address.hostAddress else null
            } catch (_: SocketTimeoutException) {
                null
            }
        }
    }
}
