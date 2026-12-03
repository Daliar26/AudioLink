package com.audiolink.app
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.util.Timer
import java.util.TimerTask
class SenderService : Service() {
    companion object {
        const val EXTRA_STOP="stop"; const val EXTRA_HOST="host"; const val EXTRA_PORT="port"
        const val EXTRA_RATE="rate"; const val EXTRA_CHANNELS="channels"; const val EXTRA_FRAME="frameMs"
        const val EXTRA_SOURCE="source"; const val EXTRA_PROJ="proj"; const val EXTRA_PROJ_CODE="projCode"
        private const val CH_ID="tx_channel"; private const val NOTIF_ID=1001
        @Volatile var instance: SenderService? = null; private set
    }
    private var sender: AudioSender? = null
    private var projection: MediaProjection? = null
    private var timer: Timer? = null
    private var lastBytes = 0L
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() { super.onCreate(); instance = this; ensureChannel() }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) { shutdown(); return START_NOT_STICKY }
        if (intent.getBooleanExtra(EXTRA_STOP, false)) { shutdown(); return START_NOT_STICKY }
        ensureChannel()
        val source = intent.getIntExtra(EXTRA_SOURCE, Proto.SRC_MIC)
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) (if (source == Proto.SRC_CAPTURE) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else 0
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotif("Запуск…"), fgsType)
        var proj: MediaProjection? = null
        if (source == Proto.SRC_CAPTURE && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_PROJ, Intent::class.java) else @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_PROJ)
            if (data == null) { Bus.txError="Не получено разрешение на захват звука"; shutdown(); return START_NOT_STICKY }
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            proj = try { mpm.getMediaProjection(intent.getIntExtra(EXTRA_PROJ_CODE, Activity.RESULT_OK), data) } catch (e: Exception) { Bus.txError="MediaProjection: ${e.message}"; null }
            proj?.registerCallback(object : MediaProjection.Callback() { override fun onStop() { shutdown() } }, Handler(Looper.getMainLooper()))
            projection = proj
        }
        val snd = AudioSender(intent.getStringExtra(EXTRA_HOST) ?: "auto", Proto.safePort(Proto.safePort(intent.getIntExtra(EXTRA_PORT, Proto.DEFAULT_PORT))), intent.getIntExtra(EXTRA_RATE, Proto.DEFAULT_RATE), intent.getIntExtra(EXTRA_CHANNELS, 1), intent.getIntExtra(EXTRA_FRAME, 10), source == Proto.SRC_MIC, proj, NetInfo.deviceName())
        sender = snd
        val err = snd.start()
        if (err != null) { Bus.txError = err; Bus.senderOn = false; shutdown(); return START_NOT_STICKY }
        startTicker()
        return START_STICKY
    }
    fun scan() { sender?.probeNow() }
    fun selectPeer(host: String, port: Int) { sender?.setPeerAddress(host, port) }
    private fun startTicker() {
        timer?.cancel(); lastBytes = Bus.txBytes
        timer = Timer("tx-stats", true).also { t -> t.scheduleAtFixedRate(object : TimerTask() { override fun run() {
            val bytes = Bus.txBytes; Bus.txBitrate = ((bytes - lastBytes)*8/1000).toInt(); lastBytes = bytes
            Bus.txPeers = sender?.peerCount ?: 0
            val txt = when { Bus.txError != null -> "Ошибка: ${Bus.txError}"; Bus.txPeers == 0 && Bus.txTarget.startsWith("ожидание") -> "Ожидание приёмника… (${Bus.txBitrate} кбит/с)"; else -> "${Bus.txRate/1000} кГц · ${if (Bus.txChannels==2) "стерео" else "моно"} · ${Bus.txBitrate} кбит/с · приёмников: ${Bus.txPeers}" }
            updateNotif(txt)
        } }, 1000, 1000) }
    }
    private fun shutdown() {
        timer?.cancel(); timer = null
        sender?.stop(); sender = null
        try { if (Build.VERSION.SDK_INT >= 21) projection?.stop() } catch (_: Exception) {}
        projection = null; Bus.senderOn = false; instance = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE); stopSelf()
    }
    override fun onDestroy() { shutdown(); super.onDestroy() }
    private fun ensureChannel() { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) { val nm = getSystemService(NotificationManager::class.java) ?: return; if (nm.getNotificationChannel(CH_ID) == null) nm.createNotificationChannel(NotificationChannel(CH_ID, "Передатчик", NotificationManager.IMPORTANCE_LOW)) } }
    private fun pi(action: String, code: Int): PendingIntent = PendingIntent.getBroadcast(this, code, Intent(action).setPackage(packageName), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    private fun buildNotif(text: String): Notification = NotificationCompat.Builder(this, CH_ID).setSmallIcon(R.drawable.ic_stat).setContentTitle("AudioLink · передатчик").setContentText(text).setOngoing(true).setOnlyAlertOnce(true).setPriority(NotificationCompat.PRIORITY_LOW).setContentIntent(pi(CommandReceiver.ACTION_OPEN, 10)).addAction(0, "Стоп", pi(CommandReceiver.ACTION_STOP_TX, 11)).build()
    private fun updateNotif(text: String) { val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager; nm.notify(NOTIF_ID, buildNotif(text)) }
}
