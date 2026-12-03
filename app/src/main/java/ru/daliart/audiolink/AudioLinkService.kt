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
import java.util.concurrent.ArrayBlockingQueue
import kotlin.concurrent.thread

class AudioLinkService : Service() {
    companion object {
        const val RX="RX"
        const val TX="TX"
        const val PORT=47821
        const val RATE=48000
        const val OUT_CHANNELS=AudioFormat.CHANNEL_OUT_STEREO
        const val PREFS="audiolink_settings"
        const val DELAY="playout_delay_ms"
        const val LOCK="delay_locked"
    }

    @Volatile private var running=false
    private var projection:MediaProjection?=null
    private var audioRecord:AudioRecord?=null
    private var audioTrack:AudioTrack?=null
    private var server:ServerSocket?=null
    private var socket:Socket?=null

    override fun onBind(intent:Intent?)=null

    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        when(intent?.action) {
            RX -> {
                if(running) return START_NOT_STICKY
                running=true
                startForeground(1,notification("Ожидание передатчика"),ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
                thread(name="AudioLink-RX") { receiveLoop() }
            }
            TX -> {
                if(running) return START_NOT_STICKY
                running=true
                startForeground(1,notification("Подготовка передачи"),ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
                thread(name="AudioLink-TX") { transmit(intent) }
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(text:String):Notification {
        val channel="audiolink"
        if(Build.VERSION.SDK_INT>=26) {
            val nm=getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(channel,"AudioLink",NotificationManager.IMPORTANCE_LOW))
        }
        return Notification.Builder(this,channel).setContentTitle("AudioLink")
            .setContentText(text).setSmallIcon(android.R.drawable.ic_media_play).build()
    }

    private fun reportError(message:String) {
        android.util.Log.e("AudioLink",message)
        val n=notification("Ошибка: $message")
        try { getSystemService(NotificationManager::class.java).notify(1,n) } catch(_:Exception) {}
    }

    private fun receiveLoop() {
        try {
            server=ServerSocket()
            server!!.reuseAddress=true
            server!!.bind(InetSocketAddress(PORT))
            while(running) {
                val client=server!!.accept()
                socket=client
                client.tcpNoDelay=true
                val min=AudioTrack.getMinBufferSize(RATE,OUT_CHANNELS,AudioFormat.ENCODING_PCM_16BIT)
                val track=AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(OUT_CHANNELS).build())
                    .setBufferSizeInBytes(maxOf(min,38400))
                    .setTransferMode(AudioTrack.MODE_STREAM).build()
                audioTrack=track
                val queue=ArrayBlockingQueue<Pair<ByteArray,Long>>(100)
                val input=BufferedInputStream(client.getInputStream())
                val reader=thread(name="AudioLink-RX-reader") {
                    try {
                        val b=ByteArray(3840)
                        while(running && !client.isClosed) {
                            val count=input.read(b)
                            if(count<0) break
                            if(count>0) {
                                val copy=b.copyOf(count)
                                while(running && !queue.offer(Pair(copy,SystemClock.elapsedRealtime()),200,java.util.concurrent.TimeUnit.MILLISECONDS)) {}
                            }
                        }
                    } catch(e:Exception) {
                        if(running) reportError("Приём: ${e.message}")
                    }
                }
                track.play()
                while(running && !client.isClosed) {
                    val item=queue.poll(500,java.util.concurrent.TimeUnit.MILLISECONDS)
                    if(item==null) {
                        if(!reader.isAlive) break
                        else continue
                    }
                    val delay= getSharedPreferences(PREFS,MODE_PRIVATE).getInt(DELAY,0).coerceIn(0,2000)
                    val due=item.second+delay
                    val wait=due-SystemClock.elapsedRealtime()
                    if(wait>0) Thread.sleep(wait)
                    track.write(item.first,0,item.first.size,AudioTrack.WRITE_BLOCKING)
                    if(!reader.isAlive && queue.isEmpty()) break
                }
                try { track.pause(); track.flush(); track.stop() } catch(_:Exception) {}
                track.release()
                audioTrack=null
                try { client.close() } catch(_:Exception) {}
            }
        } catch(e:Exception) {
            if(running) reportError("Приёмник: ${e.message}")
        } finally {
            running=false
            stopSelf()
        }
    }

    private fun transmit(intent:Intent) {
        try {
            val data=if(Build.VERSION.SDK_INT>=33)
                intent.getParcelableExtra("projectionData",Intent::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra("projectionData")
            val result=intent.getIntExtra("resultCode",Activity.RESULT_CANCELED)
            if(data==null) throw IOException("Нет разрешения на захват звука")
            val manager=getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection=manager.getMediaProjection(result,data)
            val config=AudioPlaybackCaptureConfiguration.Builder(projection!!)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME).build()
            val min=AudioRecord.getMinBufferSize(RATE,AudioFormat.CHANNEL_IN_STEREO,AudioFormat.ENCODING_PCM_16BIT)
            val record=AudioRecord.Builder()
                .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build())
                .setBufferSizeInBytes(maxOf(min,38400)).setAudioPlaybackCaptureConfig(config).build()
            audioRecord=record
            val target=intent.getStringExtra("host") ?: throw IOException("Не указан IP приёмника")
            val connection=Socket()
            connection.connect(InetSocketAddress(target,PORT),10000)
            connection.tcpNoDelay=true
            socket=connection
            val output=BufferedOutputStream(connection.getOutputStream())
            val buffer=ByteArray(3840)
            record.startRecording()
            while(running) {
                val count=record.read(buffer,0,buffer.size)
                if(count>0) {
                    output.write(buffer,0,count)
                    output.flush()
                } else if(count<0) throw IOException("Ошибка захвата звука: $count")
            }
        } catch(e:Exception) {
            if(running) reportError("Передача: ${e.message}")
        } finally {
            running=false
            stopSelf()
        }
    }

    override fun onDestroy() {
        running=false
        try { socket?.close() } catch(_:Exception) {}
        try { server?.close() } catch(_:Exception) {}
        try { audioRecord?.stop(); audioRecord?.release() } catch(_:Exception) {}
        try { audioTrack?.stop(); audioTrack?.release() } catch(_:Exception) {}
        try { projection?.stop() } catch(_:Exception) {}
        super.onDestroy()
    }
}
