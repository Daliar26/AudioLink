package com.audiolink.app
import java.net.Inet4Address
import java.net.NetworkInterface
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
    fun deviceName(): String = ((android.os.Build.MANUFACTURER?:"") + " " + (android.os.Build.MODEL?:"Android")).trim()
}
