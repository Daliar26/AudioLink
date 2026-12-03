package com.audiolink.app
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.net.InetSocketAddress
import java.util.Timer
import java.util.TimerTask
class ReceiverService : Service() {
    companion object {
        const val EXTRA_STOP="stop"; const val EXTRA_PORT="port"; const val EXTRA_LATENCY="latency"
        const val EXTRA_ADAPTIVE="adaptive"; const val EXTRA_PEER="peer"
        private const val CH_ID="rx_channel"; private const val NOTIF_ID=1002
        @Volatile var instance: ReceiverService? = null; private set
    }
    private var rx: AudioReceiver? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var timer: Timer? = null
    private var lastBytes = 0L
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() { super.onCreate(); instance = this; ensureChannel() }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) { shutdown(); return START_NOT_STICKY }
        if (intent.getBooleanExtra(EXTRA_STOP, false)) { shutdown(); return START_NOT_STICKY }
        ensureChannel()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotif("Запуск…"), fgsType)
        acquireWake()
        val r = AudioReceiver(Proto.safePort(Proto.safePort(intent.getIntExtra(EXTRA_PORT, Proto.DEFAULT_PORT))))
        r.targetLatencyMs = intent.getIntExtra(EXTRA_LATENCY, 120)
        r.adaptive = intent.getBooleanExtra(EXTRA_ADAPTIVE, false)
        val peerHost = intent.getStringExtra(EXTRA_PEER) ?: ""
        if (peerHost.isNotBlank()) r.setManualPeer(peerHost)
        rx = r
        val err = r.start()
        if (err != null) { Bus.rxError = err; Bus.receiverOn = false; shutdown(); return START_NOT_STICKY }
        startTicker()
        return START_STICKY
    }
    fun setLatency(ms: Int) { rx?.targetLatencyMs = ms }
    fun setAdaptive(v: Boolean) { rx?.adaptive = v }
    fun setPeer(host: String) { rx?.setManualPeer(host); Prefs.senderHost = host }
    fun setPeerAddress(a: InetSocketAddress) { rx?.setPeerAddress(a) }
    fun probe() { rx?.probeNow() }
    private fun startTicker() {
        timer?.cancel(); lastBytes = Bus.rxBytes
        timer = Timer("rx-stats", true).also { t -> t.scheduleAtFixedRate(object : TimerTask() { override fun run() {
            val bytes = Bus.rxBytes; Bus.rxBitrate = ((bytes - lastBytes)*8/1000).toInt(); lastBytes = bytes
            val txt = when { Bus.rxError != null -> "Ошибка: ${Bus.rxError}"; Bus.rxPackets == 0L -> "Ожидание потока…"; else -> "≈${Bus.rxE2eMs} мс · буфер ${Bus.rxBufMs}/${Bus.rxTargetMs} мс · ${Bus.rxBitrate} кбит/с" }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager; nm.notify(NOTIF_ID, buildNotif(txt))
        } }, 1000, 1000) }
    }
    private fun acquireWake() { try { val pm = getSystemService(Context.POWER_SERVICE) as PowerManager; wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AudioLink::rx").apply { setReferenceCounted(false); acquire(6*60*60*1000L) } } catch (_: Exception) {} }
    private fun shutdown() {
        timer?.cancel(); timer = null
        rx?.stop(); rx = null
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        wakeLock = null; Bus.receiverOn = false; instance = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE); stopSelf()
    }
    override fun onDestroy() { shutdown(); super.onDestroy() }
    private fun ensureChannel() { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) { val nm = getSystemService(NotificationManager::class.java) ?: return; if (nm.getNotificationChannel(CH_ID) == null) nm.createNotificationChannel(NotificationChannel(CH_ID, "Приёмник", NotificationManager.IMPORTANCE_LOW)) } }
    private fun pi(action: String, code: Int): PendingIntent = PendingIntent.getBroadcast(this, code, Intent(action).setPackage(packageName), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    private fun buildNotif(text: String): Notification = NotificationCompat.Builder(this, CH_ID).setSmallIcon(R.drawable.ic_stat).setContentTitle("AudioLink · приёмник").setContentText(text).setOngoing(true).setOnlyAlertOnce(true).setPriority(NotificationCompat.PRIORITY_LOW).setContentIntent(pi(CommandReceiver.ACTION_OPEN, 20)).addAction(0, "Стоп", pi(CommandReceiver.ACTION_STOP_RX, 21)).build()
}
