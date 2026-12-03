package com.audiolink.app
import java.util.Collections
object Bus {
    @Volatile var senderOn = false
    @Volatile var receiverOn = false
    @Volatile var txPackets = 0L
    @Volatile var txBytes = 0L
    @Volatile var txBitrate = 0
    @Volatile var txLevel = 0f
    @Volatile var txError: String? = null
    @Volatile var txPeers = 0
    @Volatile var txTarget = "—"
    @Volatile var txRate = 0
    @Volatile var txChannels = 1
    @Volatile var txFrameMs = 10
    @Volatile var txSource = Proto.SRC_MIC
    @Volatile var rxPackets = 0L
    @Volatile var rxBytes = 0L
    @Volatile var rxBitrate = 0
    @Volatile var rxLost = 0L
    @Volatile var rxLate = 0L
    @Volatile var rxUnderruns = 0L
    @Volatile var rxDrops = 0L
    @Volatile var rxLevel = 0f
    @Volatile var rxBufMs = 0
    @Volatile var rxTargetMs = 120
    @Volatile var rxNetMs = 0
    @Volatile var rxE2eMs = 0
    @Volatile var rxRttMs = 0
    @Volatile var rxJitterMs = 0f
    @Volatile var rxRate = 0
    @Volatile var rxChannels = 0
    @Volatile var rxSynced = false
    @Volatile var rxOffsetMs = 0.0
    @Volatile var rxError: String? = null
    @Volatile var rxPeer = "—"
    val discovered: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val discoveredTx: MutableList<String> = Collections.synchronizedList(mutableListOf())
    fun resetTx() { txPackets=0; txBytes=0; txBitrate=0; txLevel=0f; txError=null; txPeers=0; txTarget="—" }
    fun resetRx() { rxPackets=0; rxBytes=0; rxBitrate=0; rxLost=0; rxLate=0; rxUnderruns=0; rxDrops=0; rxLevel=0f; rxBufMs=0; rxNetMs=0; rxE2eMs=0; rxRttMs=0; rxJitterMs=0f; rxRate=0; rxChannels=0; rxSynced=false; rxOffsetMs=0.0; rxError=null; rxPeer="—" }
}
