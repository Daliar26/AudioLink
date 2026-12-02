package ru.daliart.audiolink

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.media.*
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import java.net.*
import java.io.*
import kotlin.concurrent.thread

class AudioLinkService : Service() {
    companion object {
        const val RX = "RX"
        const val TX = "TX"
        const val PORT = 47821
        const val RATE = 48000
        const val CHANNELS = AudioFormat.CHANNEL_IN_STEREO
        const val OUT_CHANNELS = AudioFormat.CHANNEL_OUT_STEREO
    }

    @Volatile private var running = false
    private var projection: MediaProjection? = null
    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var server: ServerSocket? = null
    private var socket: Socket? = null

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == RX) {
            startForeground(1, notification("Ожидание подключения"), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            running = true
            thread { receiveLoop() }
        } else if (intent?.action == TX) {
            startForeground(1, notification("Передача звука"), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            running = true
            thread { transmit(intent) }
        }
        return START_NOT_STICKY
    }

    private fun notification(text: String): Notification {
        val channel = "audiolink"
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(channel, "AudioLink", NotificationManager.IMPORTANCE_LOW))
        }
        return Notification.Builder(this, channel)
            .setContentTitle("AudioLink").setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play).build()
    }

    private fun receiveLoop() {
        try {
            server = ServerSocket(PORT)
            while (running) {
                val client = server!!.accept()
                socket = client
                client.tcpNoDelay = true
                val min = AudioTrack.getMinBufferSize(RATE, OUT_CHANNELS, AudioFormat.ENCODING_PCM_16BIT)
                val track = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(OUT_CHANNELS).build())
                    .setBufferSizeInBytes(maxOf(min, 19200))
                    .setTransferMode(AudioTrack.MODE_STREAM).build()
                audioTrack = track
                track.play()
                val input = BufferedInputStream(client.getInputStream())
                val buffer = ByteArray(3840)
                while (running) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    track.write(buffer, 0, count)
                }
                track.stop()
                track.release()
                audioTrack = null
                client.close()
            }
        } catch (_: Exception) { }
        finally { stopSelf() }
    }

    private fun transmit(intent: Intent) {
        try {
            val data = if (Build.VERSION.SDK_INT >= 33)
                intent.getParcelableExtra("projectionData", Intent::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra("projectionData")
            val result = intent.getIntExtra("resultCode", Activity.RESULT_CANCELED)
            if (data == null) { stopSelf(); return }
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(result, data)
            val config = AudioPlaybackCaptureConfiguration.Builder(projection!!)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .build()
            val min = AudioRecord.getMinBufferSize(RATE, CHANNELS, AudioFormat.ENCODING_PCM_16BIT)
            val record = AudioRecord.Builder()
                .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(CHANNELS).build())
                .setBufferSizeInBytes(maxOf(min, 19200))
                .setAudioPlaybackCaptureConfig(config).build()
            audioRecord = record
            val target = intent.getStringExtra("host") ?: throw IOException("Не указан IP")
            val connection = Socket()
            connection.connect(InetSocketAddress(target, PORT), 8000)
            connection.tcpNoDelay = true
            socket = connection
            val output = BufferedOutputStream(connection.getOutputStream())
            val buffer = ByteArray(3840)
            record.startRecording()
            while (running) {
                val count = record.read(buffer, 0, buffer.size)
                if (count > 0) {
                    output.write(buffer, 0, count)
                    output.flush()
                } else if (count < 0) throw IOException("Ошибка захвата звука: $count")
            }
        } catch (_: Exception) { }
        finally { stopSelf() }
    }

    override fun onDestroy() {
        running = false
        try { socket?.close() } catch (_: Exception) {}
        try { server?.close() } catch (_: Exception) {}
        try { audioRecord?.stop(); audioRecord?.release() } catch (_: Exception) {}
        try { audioTrack?.stop(); audioTrack?.release() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        super.onDestroy()
    }
}
