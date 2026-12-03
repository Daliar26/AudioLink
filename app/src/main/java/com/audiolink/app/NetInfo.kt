package com.audiolink.app
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.InetAddress
object NetInfo {
    fun localIps(): List<Pair<String,String>> {
        val out = mutableListOf<Pair<String,String>>()
        try {
            val nis = NetworkInterface.getNetworkInterfaces() ?: return out
            for (ni in nis) {
                try {
                    if (!ni.isUp || ni.isLoopback) continue
                    for (ia in ni.inetAddresses) if (ia is Inet4Address && !ia.isLoopbackAddress) out += ni.displayName to (ia.hostAddress ?: continue)
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
        return out
    }
    fun broadcastAddresses(): List<InetAddress> {
        val out = linkedSetOf<InetAddress>()
        try {
            val nis = NetworkInterface.getNetworkInterfaces()
            while (nis != null && nis.hasMoreElements()) {
                val ni = nis.nextElement()
                try {
                    if (!ni.isUp || ni.isLoopback) continue
                    for (ia in ni.interfaceAddresses) {
                        val b = ia.broadcast
                        if (b is Inet4Address) out.add(b)
                    }
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
        try { out.add(InetAddress.getByName("255.255.255.255")) } catch (_: Exception) {}
        return out.toList()
    }
    fun deviceName(): String = ((android.os.Build.MANUFACTURER?:"") + " " + (android.os.Build.MODEL?:"Android")).trim()
}
