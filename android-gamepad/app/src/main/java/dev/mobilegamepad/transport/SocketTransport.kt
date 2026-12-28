package dev.mobilegamepad.transport

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

private const val GAMEPAD_PORT = 5005

class TcpTransport : TransportSender {
    private var socket: Socket? = null
    private var output: java.io.OutputStream? = null

    override suspend fun connect() {
        val connectedSocket = Socket()
        try {
            connectedSocket.tcpNoDelay = true
            connectedSocket.connect(InetSocketAddress("127.0.0.1", GAMEPAD_PORT), 2_000)
            output = connectedSocket.getOutputStream()
            socket = connectedSocket
        } catch (error: IOException) {
            connectedSocket.close()
            throw error
        }
    }

    override fun send(bytes: ByteArray, length: Int) {
        val stream = output ?: throw IOException("TCP socket is not connected")
        stream.write(bytes, 0, length)
        stream.flush()
    }

    override fun close() {
        output = null
        socket?.close()
        socket = null
    }
}

class UdpTransport(private val host: String) : TransportSender {
    private var socket: DatagramSocket? = null
    private var packet: DatagramPacket? = null

    override suspend fun connect() {
        val address = InetAddress.getByName(host)
        val datagramSocket = DatagramSocket()
        try {
            datagramSocket.connect(address, GAMEPAD_PORT)
            socket = datagramSocket
        } catch (error: IOException) {
            datagramSocket.close()
            throw error
        }
    }

    override fun send(bytes: ByteArray, length: Int) {
        val datagramSocket = socket ?: throw IOException("UDP socket is not connected")
        var reusablePacket = packet
        if (reusablePacket == null || reusablePacket.data !== bytes) {
            reusablePacket = DatagramPacket(bytes, length)
            packet = reusablePacket
        }
        reusablePacket.setData(bytes, 0, length)
        datagramSocket.send(reusablePacket)
    }

    override fun close() {
        packet = null
        socket?.close()
        socket = null
    }
}

fun senderFor(config: TransportConfig): TransportSender = when (config.mode) {
    TransportMode.USB_ADB_TCP -> TcpTransport()
    TransportMode.ROUTER_UDP, TransportMode.DIRECT_UDP -> UdpTransport(config.host)
}
