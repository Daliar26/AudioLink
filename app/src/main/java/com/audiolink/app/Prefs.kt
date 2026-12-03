package com.audiolink.app
import android.content.Context
import android.content.SharedPreferences
object Prefs {
    private const val NAME = "audiolink"
    private lateinit var sp: SharedPreferences
    fun init(ctx: Context) {
        if (!::sp.isInitialized) {
            sp = ctx.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            if (!sp.getBoolean("sync_playout_v2", false)) {
                sp.edit().putInt("latency", 350).putBoolean("sync_playout_v2", true).apply()
            }
        }
    }
    var peerHost: String get() = sp.getString("peerHost","auto")?:"auto"
        set(v)=sp.edit().putString("peerHost",v).apply()
    var senderHost: String get() = sp.getString("senderHost","")?:""
        set(v)=sp.edit().putString("senderHost",v).apply()
    var port: Int get() = sp.getInt("port",Proto.DEFAULT_PORT)
        set(v)=sp.edit().putInt("port",v).apply()
    var rate: Int get() = sp.getInt("rate",Proto.DEFAULT_RATE)
        set(v)=sp.edit().putInt("rate",v).apply()
    var channels: Int get() = sp.getInt("channels",1)
        set(v)=sp.edit().putInt("channels",v).apply()
    var frameMs: Int get() = sp.getInt("frameMs",10)
        set(v)=sp.edit().putInt("frameMs",v).apply()
    var source: Int get() = sp.getInt("source",Proto.SRC_MIC)
        set(v)=sp.edit().putInt("source",v).apply()
    var latencyMs: Int get() = sp.getInt("latency",350)
        set(v)=sp.edit().putInt("latency",v).apply()
    var adaptive: Boolean get() = sp.getBoolean("adaptive",false)
        set(v)=sp.edit().putBoolean("adaptive",v).apply()
}
