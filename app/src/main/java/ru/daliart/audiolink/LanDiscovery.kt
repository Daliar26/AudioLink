package ru.daliart.audiolink

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import kotlin.concurrent.thread

object LanDiscovery {
    private const val PORT = 47822
    data class Peer(val role: String, val ip: String)

    @Volatile private var running = false
    @Volatile private var role = "IDLE"
    @Volatile private var listener: ((Peer) -> Unit)? = null
    @Volatile private var socket: DatagramSocket? = null

    fun start(onPeer: (Peer) -> Unit) {
        listener = onPeer
        if (running) return
        running = true

        thread(name = "AudioLink-discovery", isDaemon = true) {
            var lastHello = 0L
            var lastWho = 0L
            try {
                val s = DatagramSocket(null)
                socket = s
                s.reuseAddress = true
                s.broadcast = true
                s.soTimeout = 500
                s.bind(InetSocketAddress(PORT))

                val buffer = ByteArray(512)
                while (running) {
                    val now = System.currentTimeMillis()

                    if (now - lastHello >= 2000) {
                        send(s, "AUDIOLINK1|HELLO|$role",
                            java.net.InetAddress.getByName("255.255.255.255"), PORT)
                        lastHello = now
                    }

                    if (role == "TX" && now - lastWho >= 2500) {
                        send(s, "AUDIOLINK1|WHO",
                            java.net.InetAddress.getByName("255.255.255.255"), PORT)
                        lastWho = now
                    }

                    try {
                        val packet = DatagramPacket(buffer, buffer.size)
                        s.receive(packet)
                        val message = String(packet.data, 0, packet.length).trim()
                        val parts = message.split("|")
                        if (parts.size < 2 || parts[0] != "AUDIOLINK1") continue

                        val senderIp = packet.address.hostAddress ?: continue
                        if (senderIp == localIp()) continue

                        when (parts[1]) {
                            "WHO" -> {
                                if (role == "RX") {
                                    send(s, "AUDIOLINK1|HERE|RX", packet.address, PORT)
                                }
                            }
                            "HELLO", "HERE" -> {
                                if (parts.size >= 3) {
                                    val peerRole = parts[2]
                                    if (peerRole == "RX" || peerRole == "TX") {
                                        listener?.invoke(Peer(peerRole, senderIp))
                                    }
                                }
                            }
                        }
                    } catch (_: java.net.SocketTimeoutException) {
                    }
                }
            } catch (_: Exception) {
            } finally {
                try { socket?.close() } catch (_: Exception) {}
                socket = null
                running = false
            }
        }
    }

    private fun send(
        s: DatagramSocket,
        message: String,
        address: java.net.InetAddress,
        port: Int
    ) {
        val bytes = message.toByteArray(Charsets.UTF_8)
        s.send(DatagramPacket(bytes, bytes.size, address, port))
    }

    fun setRole(value: String) {
        role = value
        askNow()
    }

    fun askNow() {
        // Следующий цикл отправит WHO при роли TX.
    }

    fun stop() {
        running = false
        try { socket?.close() } catch (_: Exception) {}
        listener = null
    }

    fun localIp(): String {
        return try {
            val interfaces = java.util.Collections.list(NetworkInterface.getNetworkInterfaces())
            interfaces.asSequence()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { java.util.Collections.list(it.inetAddresses).asSequence() }
                .filterIsInstance<Inet4Address>()
                .mapNotNull { it.hostAddress }
                .firstOrNull { !it.startsWith("127.") && !it.startsWith("169.254.") }
                ?: "IP не определён"
        } catch (_: Exception) {
            "IP не определён"
        }
    }
}
