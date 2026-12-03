package ru.daliart.audiolink

import android.content.Context
import android.net.wifi.WifiManager
import java.net.*
import kotlin.concurrent.thread

object LanDiscovery {
    private const val PORT = 47822
    data class Peer(val role: String, val ip: String)

    @Volatile private var running = false
    @Volatile private var role = "IDLE"
    @Volatile private var listener: ((Peer) -> Unit)? = null
    @Volatile private var socket: DatagramSocket? = null
    @Volatile private var forceSearch = false

    fun start(onPeer: (Peer) -> Unit) {
        listener = onPeer
        if (running) return
        running = true
        thread(name="AudioLink-discovery", isDaemon=true) {
            var lastHello=0L
            var lastWho=0L
            try {
                val s=DatagramSocket(null)
                socket=s
                s.reuseAddress=true
                s.broadcast=true
                s.soTimeout=400
                s.bind(InetSocketAddress(PORT))
                val buf=ByteArray(512)
                while(running) {
                    val now=System.currentTimeMillis()
                    if(now-lastHello>1800) {
                        broadcast(s,"AUDIOLINK1|HELLO|$role")
                        lastHello=now
                    }
                    if(role=="TX" && (forceSearch || now-lastWho>1000)) {
                        broadcast(s,"AUDIOLINK1|WHO")
                        forceSearch=false
                        lastWho=now
                    }
                    try {
                        val packet=DatagramPacket(buf,buf.size)
                        s.receive(packet)
                        val parts=String(packet.data,0,packet.length).trim().split("|")
                        if(parts.size<2 || parts[0]!="AUDIOLINK1") continue
                        val ip=packet.address.hostAddress ?: continue
                        if(ip==localIp()) continue
                        when(parts[1]) {
                            "WHO" -> if(role=="RX") send(s,"AUDIOLINK1|HERE|RX",packet.address)
                            "HELLO","HERE" -> if(parts.size>=3 && parts[2] in listOf("RX","TX"))
                                listener?.invoke(Peer(parts[2],ip))
                        }
                    } catch(_:SocketTimeoutException) {}
                }
            } catch(e:Exception) {
                android.util.Log.e("AudioLink","Discovery error",e)
            } finally {
                try { socket?.close() } catch(_:Exception) {}
                socket=null
                running=false
            }
        }
    }

    private fun send(s:DatagramSocket,msg:String,address:InetAddress) {
        val b=msg.toByteArray()
        s.send(DatagramPacket(b,b.size,address,PORT))
    }

    private fun broadcast(s:DatagramSocket,msg:String) {
        val targets=mutableSetOf<InetAddress>()
        try {
            val interfaces=NetworkInterface.getNetworkInterfaces()
            while(interfaces.hasMoreElements()) {
                val ni=interfaces.nextElement()
                if(!ni.isUp || ni.isLoopback) continue
                for(ia in ni.interfaceAddresses) {
                    val b=ia.broadcast
                    if(b!=null) targets.add(b)
                }
            }
        } catch(_:Exception) {}
        try { targets.add(InetAddress.getByName("255.255.255.255")) } catch(_:Exception) {}
        for(address in targets) try { send(s,msg,address) } catch(_:Exception) {}
    }

    fun setRole(value:String) { role=value; askNow() }
    fun askNow() { forceSearch=true }

    fun stop() {
        running=false
        try { socket?.close() } catch(_:Exception) {}
        listener=null
    }

    fun localIp():String {
        return try {
            val all=NetworkInterface.getNetworkInterfaces()
            while(all.hasMoreElements()) {
                val ni=all.nextElement()
                if(!ni.isUp || ni.isLoopback || ni.name.startsWith("tun")) continue
                val addresses=ni.inetAddresses
                while(addresses.hasMoreElements()) {
                    val a=addresses.nextElement()
                    if(a is Inet4Address && !a.isLoopbackAddress && !a.hostAddress.startsWith("169.254."))
                        return a.hostAddress
                }
            }
            "IP не определён"
        } catch(_:Exception) { "IP не определён" }
    }
}
