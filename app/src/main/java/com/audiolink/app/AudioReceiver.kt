package com.audiolink.app
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.AudioTimestamp
import android.os.Build
import android.os.SystemClock
import java.net.*
import java.nio.ByteBuffer
import java.util.ArrayDeque
import java.util.Comparator
import java.util.TreeMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
class AudioReceiver(private val port: Int) {
    data class Fmt(val rate: Int, val channels: Int, val frameBytes: Int)
    private data class ScheduledAudio(val bytes: ByteArray, val dueNs: Long)
    @Volatile var targetLatencyMs: Int = 350
    @Volatile var adaptive: Boolean = false
    @Volatile private var running = false
    private var socket: DatagramSocket? = null
    private var netThread: Thread? = null
    private var playThread: Thread? = null
    private var pingThread: Thread? = null
    @Volatile private var peer: InetSocketAddress? = null
    @Volatile private var fmt: Fmt? = null
    private val pending = TreeMap<Int, ScheduledAudio>(Comparator { a, c -> Proto.seqDiff(a, c) })
    private val queue = ArrayDeque<ScheduledAudio>()
    private val qLock = Any()
    private var nextSeq = 0
    private var seqStarted = false
    private var gapSinceUs = 0L
    private var lastArrivalUs = 0L
    private var jitterUs = 0.0
    private var smoothRttUs = 0.0
    private var smoothOffsetUs = 0.0
    private var bestRttUs = Long.MAX_VALUE
    private var smoothNetMs = 0.0
    private var trackLatencyMs = 30
    private var writtenFrames = 0L
    private var pingSeq = 0
    private var silence: ByteArray = ByteArray(0)
    fun start(): String? {
        running = true; Bus.resetRx(); Bus.rxTargetMs = targetLatencyMs
        val s = try { DatagramSocket(null).apply { reuseAddress=true; broadcast=true; bind(InetSocketAddress(Proto.safePort(port))); receiveBufferSize=1 shl 21; sendBufferSize=1 shl 18; soTimeout=0 } }
        catch (e: Exception) { running=false; return "Не удалось открыть UDP-порт $port: ${e.message}" }
        socket = s
        val manual = Prefs.senderHost.trim()
        if (manual.isNotEmpty()) { try { peer = InetSocketAddress(InetAddress.getByName(manual), port) } catch (_: Exception) {} }
        netThread = Thread({ netLoop() }, "rx-net").apply { isDaemon=true; start() }
        playThread = Thread({ playLoop() }, "rx-play").apply { isDaemon=true; start() }
        pingThread = Thread({ pingLoop() }, "rx-ping").apply { isDaemon=true; start() }
        Bus.receiverOn = true; return null
    }
    fun stop() {
        running=false; Bus.receiverOn=false
        try { socket?.close() } catch (_: Exception) {}
        netThread?.interrupt(); playThread?.interrupt(); pingThread?.interrupt()
        netThread=null; playThread=null; pingThread=null; socket=null
        synchronized(pending){pending.clear()}; synchronized(qLock){queue.clear()}
        fmt=null; seqStarted=false
    }
    fun setManualPeer(host: String) {
        if (host.isBlank()) { peer = null; return }
        try { peer = InetSocketAddress(InetAddress.getByName(host.trim()), port); Bus.rxPeer = "${peer!!.address.hostAddress}:$port" }
        catch (e: Exception) { Bus.rxError = "Неверный IP: ${e.message}" }
    }
    fun setPeerAddress(addr: InetSocketAddress) { peer = addr; Bus.rxPeer = "${addr.address.hostAddress}:${addr.port}" }
    fun probeNow() { Thread({ repeat(4){ sendProbe(); try{Thread.sleep(250)}catch(_:Exception){} } }, "rx-probe").apply { isDaemon=true }.start() }
    private fun netLoop() {
        val s = socket ?: return
        val buf = ByteArray(2048)
        val dp = DatagramPacket(buf, buf.size)
        val head = Proto.Head()
        val bb = ByteBuffer.wrap(buf)
        while (running) {
            try { s.receive(dp) } catch (e: Exception) { if (running) Bus.rxError="Приём прерван: ${e.message}"; break }
            if (!Proto.readHead(bb, dp.length, head)) continue
            when (head.type) {
                Proto.T_AUDIO -> handleAudio(head, buf, dp)
                Proto.T_PONG -> handlePong(bb, head)
                Proto.T_INFO -> handleInfo(bb, head, dp)
                Proto.T_PROBE -> replyInfo(s, dp)
            }
        }
    }
    private fun handleAudio(h: Proto.Head, buf: ByteArray, dp: DatagramPacket) {
        if (h.enc != Proto.ENC_PCM16) { Bus.rxError="Неизвестный кодек ${h.enc}"; return }
        if (h.rate <= 0 || h.len <= 0) return
        if (peer == null) { peer = InetSocketAddress(dp.address, dp.port); Bus.rxPeer = "${dp.address.hostAddress}:${dp.port}" }
        val f = Fmt(h.rate, h.channels, h.len)
        if (fmt != f) { fmt=f; seqStarted=false; gapSinceUs=0L; synchronized(qLock){queue.clear()}; synchronized(pending){pending.clear()} }
        Bus.rxRate = h.rate; Bus.rxChannels = h.channels
        Bus.rxPackets++; Bus.rxBytes += dp.length
        val nowUs = Proto.wallMicros()
        if (lastArrivalUs != 0L) {
            val arrival = nowUs - lastArrivalUs
            val expected = (h.len.toLong()*1_000_000L)/(h.rate.toLong()*h.channels*2L)
            val d = abs(arrival - expected).toDouble()
            jitterUs += (d - jitterUs)/16.0
            Bus.rxJitterMs = (jitterUs/1000.0).toFloat()
        }
        lastArrivalUs = nowUs
        if (Bus.rxSynced && smoothOffsetUs != 0.0) {
            val netMs = (nowUs - h.wallUs - smoothOffsetUs)/1000.0
            if (netMs in 0.0..5000.0) { smoothNetMs = if (smoothNetMs==0.0) netMs else smoothNetMs*0.9 + netMs*0.1; Bus.rxNetMs = smoothNetMs.toInt() }
        } else if (smoothRttUs > 0.0) Bus.rxNetMs = (smoothRttUs/2000.0).toInt()
        val payload = buf.copyOfRange(Proto.HEADER, Proto.HEADER + h.len)
        // Все приёмники планируют воспроизведение по часам передатчика.
        val localMonoNs = System.nanoTime()
        val scheduled = if (Bus.rxSynced) {
            val localWallUs = Proto.wallMicros()
            val dueDeltaUs = h.wallUs - smoothOffsetUs - localWallUs + targetLatencyMs * 1000.0
            ScheduledAudio(payload, localMonoNs + (dueDeltaUs * 1000.0).toLong())
        } else {
            ScheduledAudio(payload, localMonoNs + targetLatencyMs * 1_000_000L)
        }
        var late = false
        synchronized(pending) { if (seqStarted && Proto.seqDiff(h.seq, nextSeq) < 0) late = true else if (pending.size < 4000) pending[h.seq] = scheduled }
        if (late) Bus.rxLate++
        if (adaptive) adaptTarget()
    }
    private fun adaptTarget() {
        val need = ((jitterUs/1000.0)*3.0 + 250.0).toInt().coerceIn(250, 500)
        if (abs(need - targetLatencyMs) > 25) { targetLatencyMs = need; Bus.rxTargetMs = need }
    }
    private fun handlePong(bb: ByteBuffer, h: Proto.Head) {
        if (h.len < 24) return
        val t0 = bb.getLong(Proto.HEADER); val t1 = bb.getLong(Proto.HEADER+8); val t2 = bb.getLong(Proto.HEADER+16)
        val t3 = Proto.wallMicros()
        if (t0 <= 0) return
        val rttUs = (t3 - t0) - (t2 - t1)
        val offUs = ((t1 - t0) + (t2 - t3))/2.0
        if (rttUs <= 0 || rttUs > 20_000_000L) return
        if (rttUs < bestRttUs) bestRttUs = rttUs
        val allowedRtt = bestRttUs + max(5_000L, bestRttUs / 2L)
        if (rttUs > allowedRtt) return
        smoothRttUs = if (smoothRttUs==0.0) rttUs.toDouble() else smoothRttUs*0.85 + rttUs*0.15
        smoothOffsetUs = if (smoothOffsetUs==0.0) offUs else smoothOffsetUs*0.90 + offUs*0.10
        Bus.rxRttMs = (smoothRttUs/1000.0).toInt(); Bus.rxOffsetMs = smoothOffsetUs/1000.0; Bus.rxSynced = true
    }
    private fun handleInfo(bb: ByteBuffer, h: Proto.Head, dp: DatagramPacket) {
        if (h.len < 4) return
        val sport = bb.getInt(Proto.HEADER)
        val out = ByteArray(h.len - 4); bb.position(Proto.HEADER + 4); bb.get(out, 0, out.size); bb.position(0)
        val name = if (h.len > 4) String(out, Charsets.UTF_8) else "?"
        val ip = dp.address.hostAddress ?: return
        val p = if (sport in 1..65535) sport else dp.port
        val entry = "$name — $ip:$p"
        synchronized(Bus.discovered) { Bus.discovered.removeAll { it.endsWith("$ip:$p") }; Bus.discovered.add(0, entry); while (Bus.discovered.size > 20) Bus.discovered.removeAt(Bus.discovered.size-1) }
        if (peer == null) { peer = InetSocketAddress(dp.address, p); Bus.rxPeer = "$ip:$p" }
    }

    private fun replyInfo(sock: DatagramSocket, dp: DatagramPacket) {
        val name = NetInfo.deviceName().toByteArray(Charsets.UTF_8)
        val payload = ByteArray(4 + name.size)
        val bb = ByteBuffer.wrap(payload)
        bb.putInt(0, port)
        System.arraycopy(name, 0, payload, 4, name.size)
        val out = ByteArray(Proto.HEADER + payload.size)
        val ob = ByteBuffer.wrap(out)
        Proto.putHeader(ob, Proto.T_INFO, 0, 1, 0, 0L, Proto.wallMicros(), payload.size)
        System.arraycopy(payload, 0, out, Proto.HEADER, payload.size)
        try { sock.send(DatagramPacket(out, out.size, dp.address, dp.port)) }
        catch (_: Exception) {}
    }

    private fun sendProbe() {
        val s = socket ?: return
        val pkt = ByteArray(Proto.HEADER)
        val bb = ByteBuffer.wrap(pkt)
        Proto.putHeader(bb, Proto.T_PROBE, 0, 1, 0, 0L, Proto.wallMicros(), 0)
        for (addr in NetInfo.broadcastAddresses()) {
            try { s.send(DatagramPacket(pkt, pkt.size, addr, port)) } catch (_: Exception) {}
        }
    }
    private fun pingLoop() {
        val pkt = ByteArray(Proto.HEADER + 8)
        val bb = ByteBuffer.wrap(pkt)
        var lastProbe = 0L
        while (running) {
            try {
                val p = peer
                val now = SystemClock.elapsedRealtime()
                if (p != null) { val t0 = Proto.wallMicros(); Proto.putHeader(bb, Proto.T_PING, pingSeq++, 1, 0, 0L, t0, 8); bb.putLong(Proto.HEADER, t0); socket?.send(DatagramPacket(pkt, pkt.size, p.address, p.port)) }
                else if (now - lastProbe > 1500) { lastProbe = now; sendProbe() }
                Thread.sleep(400)
            } catch (e: InterruptedException) { break } catch (_: Exception) { try { Thread.sleep(400) } catch (_: Exception) {} }
        }
    }
    private fun drainPending() {
        val nowUs = Proto.wallMicros()
        synchronized(pending) {
            if (pending.isEmpty()) return
            if (!seqStarted) { nextSeq = pending.firstKey(); seqStarted = true; gapSinceUs = 0L }
            var guard = 0
            while (guard++ < 512) {
                val v = pending.remove(nextSeq)
                if (v != null) { gapSinceUs=0L; synchronized(qLock){ queue.addLast(v); while(queue.size>4000){queue.removeFirst();Bus.rxDrops++} }; nextSeq++; continue }
                val higher = pending.higherKey(nextSeq) ?: break
                val missing = Proto.seqDiff(higher, nextSeq)
                if (missing <= 0) break
                if (missing > 24) { Bus.rxLost += missing; nextSeq = higher; gapSinceUs = 0L; continue }
                if (gapSinceUs == 0L) { gapSinceUs = nowUs; break }
                if (nowUs - gapSinceUs > 25_000L) { Bus.rxLost += missing; nextSeq = higher; gapSinceUs = 0L; continue }
                break
            }
        }
    }
    private fun playLoop() {
        var track: AudioTrack? = null
        var curFmt: Fmt? = null
        var frameBytes = 0
        var frameMs = 10
        var playbackStarted = false
        try {
            while (running) {
                val f = fmt
                if (f == null || f.frameBytes <= 0 || f.rate <= 0) { Thread.sleep(20); continue }
                if (f != curFmt) {
                    track?.let { t -> try { t.stop() } catch (_: Exception) {}; t.release() }
                    track = buildTrack(f)
                    if (track == null) { Thread.sleep(80); continue }
                    curFmt = f; frameBytes = f.frameBytes
                    frameMs = max(1, (frameBytes*1000)/(f.rate*f.channels*2))
                    trackLatencyMs = 30
                    writtenFrames = 0L
                    playbackStarted = false
                    silence = ByteArray(frameBytes)
                }
                drainPending()
                val t = track ?: continue
                val timestamp = AudioTimestamp()
                if (t.getTimestamp(timestamp) && timestamp.nanoTime > 0L) {
                    val queuedFrames = (writtenFrames - timestamp.framePosition).coerceAtLeast(0L)
                    val outputNs = timestamp.nanoTime +
                        queuedFrames * 1_000_000_000L / f.rate
                    trackLatencyMs = ((outputNs - System.nanoTime()) / 1_000_000L)
                        .toInt().coerceIn(5, 500)
                }
                val targetFrames = max(1, targetLatencyMs/frameMs)
                val slack = max(1, targetFrames/4)
                var data: ScheduledAudio? = null
                var waitingForTimestamp = false
                synchronized(qLock) {
                    while (queue.size > targetFrames + slack) { queue.removeFirst(); Bus.rxDrops++ }
                    Bus.rxBufMs = queue.size*frameMs
                    val first = queue.peekFirst()
                    if (first != null) {
                        val writeAtNs = first.dueNs - trackLatencyMs * 1_000_000L
                        if (writeAtNs <= System.nanoTime()) data = queue.removeFirst()
                        else waitingForTimestamp = true
                    }
                }
                val d = data
                if (d == null && waitingForTimestamp) {
                    Thread.sleep(1)
                } else if (d == null && !playbackStarted) {
                    Thread.sleep(2)
                } else if (d == null) {
                    val n = t.write(silence, 0, silence.size)
                    if (n > 0) writtenFrames += n.toLong() / (f.channels * 2L)
                    Bus.rxUnderruns++
                    Bus.rxLevel *= 0.75f
                } else {
                    val n = t.write(d.bytes, 0, d.bytes.size)
                    if (n > 0) writtenFrames += n.toLong() / (f.channels * 2L)
                    playbackStarted = true
                    Bus.rxLevel = peak(d.bytes)
                }
                Bus.rxE2eMs = Bus.rxNetMs + Bus.rxBufMs + trackLatencyMs
            }
        } catch (_: InterruptedException) {} catch (e: Exception) { Bus.rxError = "Плеер: ${e.message}" }
        finally { track?.let { t -> try { t.stop() } catch (_: Exception) {}; t.release() }; Bus.rxLevel = 0f }
    }
    private fun buildTrack(f: Fmt): AudioTrack? {
        val chMask = if (f.channels >= 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val minBuf = AudioTrack.getMinBufferSize(f.rate, chMask, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) { Bus.rxError = "AudioTrack: не поддерживается ${f.rate} Гц"; return null }
        val bufSize = max(minBuf, f.frameBytes*6)
        val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        val afmt = AudioFormat.Builder().setSampleRate(f.rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(chMask).build()
        val builder = AudioTrack.Builder().setAudioAttributes(attrs).setAudioFormat(afmt).setBufferSizeInBytes(bufSize).setTransferMode(AudioTrack.MODE_STREAM)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        val t = try { builder.build() } catch (e: Exception) { Bus.rxError="AudioTrack: ${e.message}"; return null }
        if (t.state != AudioTrack.STATE_INITIALIZED) { t.release(); Bus.rxError="AudioTrack не инициализирован"; return null }
        try { t.play() } catch (e: Exception) { t.release(); Bus.rxError="play(): ${e.message}"; return null }
        return t
    }
    private fun peak(b: ByteArray): Float {
        var p = 0; var i = 0
        while (i + 1 < b.size) { val s = (b[i].toInt() and 0xFF) or (b[i+1].toInt() shl 8); val a = if (s<0)-s else s; if (a>p)p=a; i+=2 }
        return min(1f, p/32768f)
    }
}
