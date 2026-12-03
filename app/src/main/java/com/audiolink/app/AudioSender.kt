package com.audiolink.app
import android.annotation.SuppressLint
import android.media.*
import android.media.projection.MediaProjection
import android.os.Build
import android.os.SystemClock
import java.net.*
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min
class AudioSender(
    private val manualHost: String, private val port: Int, private val rate: Int,
    private val channels: Int, private val frameMs: Int, private val useMic: Boolean,
    private val projection: MediaProjection?, private val deviceName: String
) {
    private class Peer(val addr: InetSocketAddress, @Volatile var lastSeen: Long)
    @Volatile private var running = false
    private var socket: DatagramSocket? = null
    private var capThread: Thread? = null
    private var rxThread: Thread? = null
    private val peers = ConcurrentHashMap<String, Peer>()
    private var manualAddr: InetSocketAddress? = null
    val peerCount: Int get() = peers.size
    fun setPeerAddress(host: String, peerPort: Int) {
        try {
            manualAddr = InetSocketAddress(InetAddress.getByName(host), peerPort)
            Bus.txTarget = "Выбран приёмник: $host:$peerPort"
        } catch (e: Exception) { Bus.txError = "Неверный IP приёмника: ${e.message}" }
    }
    fun probeNow() {
        val sock = socket ?: return
        Thread({ repeat(8) {
            if (!running) return@Thread
            sendReceiverProbe(sock)
            try { Thread.sleep(250) } catch (_: Exception) { return@Thread }
        } }, "tx-discovery").apply { isDaemon = true; start() }
    }
    fun start(): String? {
        running = true; Bus.resetTx()
        Bus.txRate = rate; Bus.txChannels = channels; Bus.txFrameMs = frameMs
        Bus.txSource = if (useMic) Proto.SRC_MIC else Proto.SRC_CAPTURE
        val s = try { DatagramSocket(null).apply { reuseAddress=true; broadcast=true; bind(InetSocketAddress(Proto.safePort(port))); sendBufferSize=1 shl 20; receiveBufferSize=1 shl 18; soTimeout=500 } }
        catch (e: Exception) { running=false; return "Не удалось открыть UDP-порт $port: ${e.message}" }
        socket = s
        val host = manualHost.trim()
        if (host.isNotEmpty() && !host.equals("auto", true) && host != "0.0.0.0") {
            manualAddr = try { InetSocketAddress(InetAddress.getByName(host), port) }
            catch (e: Exception) { running=false; s.close(); return "Неверный адрес приёмника: ${e.message}" }
        }
        capThread = Thread({ captureLoop() }, "tx-capture").apply { isDaemon=true; start() }
        rxThread = Thread({ rxLoop() }, "tx-rx").apply { isDaemon=true; start() }
        Bus.senderOn = true; return null
    }
    fun stop() {
        running=false; Bus.senderOn=false
        try { socket?.close() } catch (_: Exception) {}
        capThread?.interrupt(); rxThread?.interrupt()
        capThread=null; rxThread=null; socket=null; peers.clear()
    }
    private fun targets(): List<InetSocketAddress> {
        manualAddr?.let { return listOf(it) }
        val now = SystemClock.elapsedRealtime()
        val out = ArrayList<InetSocketAddress>(peers.size)
        val it = peers.values.iterator()
        while (it.hasNext()) { val p = it.next(); if (now - p.lastSeen > 8000) it.remove() else out += p.addr }
        return out
    }
    @SuppressLint("MissingPermission")
    private fun captureLoop() {
        val s = socket ?: return
        val channelMask = if (channels == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val minBuf = AudioRecord.getMinBufferSize(rate, channelMask, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) { Bus.txError="Устройство не поддерживает формат"; running=false; return }
        val nominalFrame = max(1, rate/1000*frameMs)*channels*2
        val sf = channels*2
        var chunk = min(nominalFrame, Proto.MAX_CHUNK); chunk = (chunk/sf)*sf; if (chunk<=0) chunk=sf
        val chunksPerBlock = (nominalFrame + chunk - 1)/chunk
        val blockBytes = chunk*chunksPerBlock
        val recBufBytes = max(minBuf, blockBytes*8)
        val fmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(channelMask).build()
        val rec: AudioRecord = try {
            if (!useMic && projection != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val cap = AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME).build()
                AudioRecord.Builder().setAudioFormat(fmt).setBufferSizeInBytes(recBufBytes).setAudioPlaybackCaptureConfig(cap).build()
            } else AudioRecord.Builder().setAudioFormat(fmt).setBufferSizeInBytes(recBufBytes).setAudioSource(MediaRecorder.AudioSource.MIC).build()
        } catch (e: Exception) { Bus.txError="Инициализация захвата: ${e.message}"; running=false; return }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); Bus.txError="AudioRecord не инициализирован"; running=false; return }
        val pkt = ByteArray(Proto.HEADER + chunk)
        val bb = ByteBuffer.wrap(pkt)
        var seq = 0
        val t0 = System.nanoTime()
        try { rec.startRecording() } catch (e: Exception) { rec.release(); Bus.txError="startRecording: ${e.message}"; running=false; return }
        if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) { rec.release(); Bus.txError="Запись не стартовала"; running=false; return }
        val block = ByteArray(blockBytes)
        while (running) {
            var read = 0
            while (read < blockBytes && running) {
                val n = rec.read(block, read, blockBytes-read)
                if (n < 0) { Bus.txError="Ошибка чтения аудио: $n"; running=false; break }
                if (n == 0) break
                read += n
            }
            if (!running || read <= 0) continue
            val list = targets(); Bus.txPeers = list.size
            Bus.txTarget = when { manualAddr!=null -> manualAddr.toString(); list.isEmpty() -> "ожидание приёмника…"; else -> list.joinToString(", ") { "${it.address.hostAddress}:${it.port}" } }
            var peak = 0
            var i = 0
            while (i + 1 < read) { val sm=(block[i].toInt() and 0xFF) or (block[i+1].toInt() shl 8); val a=if(sm<0)-sm else sm; if(a>peak)peak=a; i+=2 }
            Bus.txLevel = peak/32768f
            if (list.isEmpty()) { seq += chunksPerBlock; continue }
            // Временная метка относится к началу захваченного аудиоблока.
            val blockDurationUs = (read.toLong() * 1_000_000L) / (rate.toLong() * channels * 2L)
            val wall = Proto.wallMicros() - blockDurationUs
            val mono = (System.nanoTime()-t0)/1000L - blockDurationUs
            var off = 0; var idx = 0
            while (off < read && idx < chunksPerBlock) {
                val len = min(chunk, read-off); if (len<=0) break
                val chunkOffsetUs = (off.toLong() * 1_000_000L) / (rate.toLong() * channels * 2L)
                Proto.putHeader(bb, Proto.T_AUDIO, seq+idx, channels, rate, mono + chunkOffsetUs, wall + chunkOffsetUs, len)
                System.arraycopy(block, off, pkt, Proto.HEADER, len)
                val dp = DatagramPacket(pkt, Proto.HEADER+len)
                for (a in list) { try { dp.setSocketAddress(a); s.send(dp); Bus.txPackets++; Bus.txBytes += (Proto.HEADER+len) } catch (e: Exception) { Bus.txError="Отправка: ${e.message}" } }
                off += len; idx++
            }
            seq += chunksPerBlock
        }
        try { rec.stop() } catch (_: Exception) {}; rec.release(); Bus.txLevel = 0f
    }

    private fun rxLoop() {
        val sock = socket ?: return
        val buf = ByteArray(2048)
        val dp = DatagramPacket(buf, buf.size)
        val head = Proto.Head()
        val bb = ByteBuffer.wrap(buf)
        var lastProbe = 0L
        while (running) {
            try {
                dp.length = buf.size
                sock.receive(dp)
            } catch (_: SocketTimeoutException) {
                val now = SystemClock.elapsedRealtime()
                if (manualAddr == null && now - lastProbe >= 1000) {
                    lastProbe = now
                    sendReceiverProbe(sock)
                }
                continue
            } catch (e: Exception) {
                if (running) Bus.txError = "Сокет поиска: ${e.message}"
                break
            }
            if (!Proto.readHead(bb, dp.length, head)) continue
            val now = SystemClock.elapsedRealtime()
            val key = "${dp.address.hostAddress}:${dp.port}"
            when (head.type) {
                Proto.T_PING -> {
                    val old = peers[key]
                    if (old != null) old.lastSeen = now
                    replyPong(sock, dp, buf, head)
                }
                Proto.T_PROBE -> replyInfo(sock, dp)
                Proto.T_INFO -> {
                    var discoveredPort = dp.port
                    if (head.len >= 4) {
                        val announced = bb.getInt(Proto.HEADER)
                        if (announced in 1..65535) discoveredPort = announced
                    }
                    val addr = InetSocketAddress(dp.address, discoveredPort)
                    val name = if (head.len > 4) String(buf, Proto.HEADER + 4, head.len - 4, Charsets.UTF_8) else "Приёмник"
                    val entry = "$name — ${dp.address.hostAddress}:$discoveredPort"
                    peers["${dp.address.hostAddress}:$discoveredPort"] = Peer(addr, now)
                    synchronized(Bus.discoveredTx) {
                        Bus.discoveredTx.removeAll { it.endsWith("${dp.address.hostAddress}:$discoveredPort") }
                        Bus.discoveredTx.add(0, entry)
                        while (Bus.discoveredTx.size > 20) Bus.discoveredTx.removeAt(Bus.discoveredTx.size - 1)
                    }
                    Bus.txTarget = "Найден приёмник: ${dp.address.hostAddress}:$discoveredPort"
                }
                Proto.T_BYE -> peers.remove(key)
            }
        }
    }

    private fun sendReceiverProbe(sock: DatagramSocket) {
        val pkt = ByteArray(Proto.HEADER)
        val bb = ByteBuffer.wrap(pkt)
        Proto.putHeader(bb, Proto.T_PROBE, 0, 1, 0, 0L, Proto.wallMicros(), 0)
        for (addr in NetInfo.broadcastAddresses()) {
            try { sock.send(DatagramPacket(pkt, pkt.size, addr, port)) } catch (_: Exception) {}
        }
    }
    private fun replyPong(s: DatagramSocket, dp: DatagramPacket, inBuf: ByteArray, head: Proto.Head) {
        val t1 = Proto.wallMicros()
        val out = ByteArray(Proto.HEADER + 24)
        val bb = ByteBuffer.wrap(out)
        Proto.putHeader(bb, Proto.T_PONG, head.seq, channels, rate, 0L, Proto.wallMicros(), 24)
        if (head.len >= 8) System.arraycopy(inBuf, Proto.HEADER, out, Proto.HEADER, 8) else bb.putLong(Proto.HEADER, 0L)
        bb.putLong(Proto.HEADER+8, t1); bb.putLong(Proto.HEADER+16, Proto.wallMicros())
        try { s.send(DatagramPacket(out, out.size, dp.address, dp.port)) } catch (_: Exception) {}
    }
    private fun replyInfo(s: DatagramSocket, dp: DatagramPacket) {
        val nameBytes = deviceName.toByteArray(Charsets.UTF_8)
        val payload = ByteArray(4 + nameBytes.size)
        val bb = ByteBuffer.wrap(payload); bb.putInt(0, port)
        System.arraycopy(nameBytes, 0, payload, 4, nameBytes.size)
        val out = ByteArray(Proto.HEADER + payload.size)
        val ob = ByteBuffer.wrap(out)
        Proto.putHeader(ob, Proto.T_INFO, 0, channels, rate, 0L, Proto.wallMicros(), payload.size)
        System.arraycopy(payload, 0, out, Proto.HEADER, payload.size)
        try { s.send(DatagramPacket(out, out.size, dp.address, dp.port)) } catch (_: Exception) {}
    }
}
