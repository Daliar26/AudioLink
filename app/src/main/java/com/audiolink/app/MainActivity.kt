package com.audiolink.app
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.audiolink.app.databinding.ActivityMainBinding
import java.net.InetSocketAddress
import java.util.Locale
class MainActivity : AppCompatActivity() {
    private lateinit var b: ActivityMainBinding
    private val ui = Handler(Looper.getMainLooper())
    private val rates = intArrayOf(48000, 44100, 32000, 22050, 16000)
    private val frames = intArrayOf(5, 10, 20, 40)
    private var projCode = 0
    private var projData: Intent? = null
    private var afterPermission: (() -> Unit)? = null
    private var shownTxError: String? = null
    private var shownRxError: String? = null
    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        val denied = res.filterValues { !it }.keys
        val action = afterPermission; afterPermission = null
        if (denied.isEmpty()) action?.invoke() else toast("Без разрешений не заработает")
    }
    private val projLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK && r.data != null) { projCode = r.resultCode; projData = r.data; startSenderService(Proto.SRC_CAPTURE) }
        else { toast("Разрешение на захват не получено — переключаюсь на микрофон"); b.rbMic.isChecked = true; startSenderService(Proto.SRC_MIC) }
    }
    private val ticker = object : Runnable { override fun run() { refresh(); ui.postDelayed(this, 180) } }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        setupModeSwitch(); setupTxPanel(); setupRxPanel(); restorePrefs()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) { b.rbCapture.isEnabled = false; b.tvSrcHint.text = "Захват звука приложений доступен только на Android 10+. Используйте микрофон."; b.rbMic.isChecked = true }
    }
    override fun onStart() { super.onStart(); ui.post(ticker) }
    override fun onStop() { ui.removeCallbacks(ticker); super.onStop() }
    private fun setupModeSwitch() {
        b.modeGroup.addOnButtonCheckedListener { _, id, checked -> if (!checked) return@addOnButtonCheckedListener; val tx = id == R.id.btnModeTx; b.panelTx.visibility = if (tx) android.view.View.VISIBLE else android.view.View.GONE; b.panelRx.visibility = if (tx) android.view.View.GONE else android.view.View.VISIBLE }
        b.modeGroup.check(if (Bus.senderOn) R.id.btnModeTx else R.id.btnModeRx)
    }
    private fun setupTxPanel() {
        b.spRate.adapter = simpleAdapter(rates.map { "${it/1000}.${(it%1000)/100} кГц" })
        b.spChannels.adapter = simpleAdapter(listOf("Моно", "Стерео"))
        b.spFrame.adapter = simpleAdapter(frames.map { "$it мс" })
        b.btnMyIp.setOnClickListener { val ips = NetInfo.localIps(); val msg = if (ips.isEmpty()) "Нет активных IPv4-интерфейсов" else ips.joinToString("\n") { "${it.first}:  ${it.second}" }; AlertDialog.Builder(this).setTitle("Мои IP-адреса").setMessage("$msg\n\nЭтот адрес введите на втором телефоне (или оставьте «auto»).").setPositiveButton("OK", null).show() }
        b.btnTx.setOnClickListener { if (Bus.senderOn) { SenderService.instance?.stopSelf(); toast("Передатчик остановлен") } else onTxStart() }
    }
    private fun simpleAdapter(items: List<String>) = ArrayAdapter(this, android.R.layout.simple_spinner_item, items).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
    private fun onTxStart() {
        val capture = b.rbCapture.isChecked && b.rbCapture.isEnabled
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        val missing = perms.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) { afterPermission = { onTxStart() }; permLauncher.launch(missing.toTypedArray()); return }
        savePrefs()
        if (capture) { val mpm = getSystemService(android.media.projection.MediaProjectionManager::class.java); projLauncher.launch(mpm.createScreenCaptureIntent()) }
        else startSenderService(Proto.SRC_MIC)
    }
    private fun startSenderService(source: Int) {
        val i = Intent(this, SenderService::class.java)
            .putExtra(SenderService.EXTRA_HOST, b.etHost.text.toString().trim().ifEmpty { "auto" })
            .putExtra(SenderService.EXTRA_PORT, b.etPortTx.text.toString().toIntOrNull() ?: Proto.DEFAULT_PORT)
            .putExtra(SenderService.EXTRA_RATE, rates[b.spRate.selectedItemPosition])
            .putExtra(SenderService.EXTRA_CHANNELS, if (b.spChannels.selectedItemPosition == 1) 2 else 1)
            .putExtra(SenderService.EXTRA_FRAME, frames[b.spFrame.selectedItemPosition])
            .putExtra(SenderService.EXTRA_SOURCE, source)
        if (source == Proto.SRC_CAPTURE) { i.putExtra(SenderService.EXTRA_PROJ_CODE, projCode); i.putExtra(SenderService.EXTRA_PROJ, projData) }
        Bus.txError = null; shownTxError = null
        ContextCompat.startForegroundService(this, i)
        toast(if (source == Proto.SRC_CAPTURE) "Трансляция звука приложений запущена" else "Трансляция с микрофона запущена")
    }
    private fun setupRxPanel() {
        b.sliderLatency.addOnChangeListener { _, value, fromUser -> if (fromUser) applyLatency(value.toInt()) }
        b.btnM50.setOnClickListener { nudge(-50) }; b.btnM10.setOnClickListener { nudge(-10) }; b.btnM1.setOnClickListener { nudge(-1) }
        b.btnP1.setOnClickListener { nudge(1) }; b.btnP10.setOnClickListener { nudge(10) }; b.btnP50.setOnClickListener { nudge(50) }
        b.btnLatMin.setOnClickListener { applyLatency(25) }; b.btnLatMid.setOnClickListener { applyLatency(120) }; b.btnLatMax.setOnClickListener { applyLatency(350) }
        b.swAdaptive.setOnCheckedChangeListener { _, checked -> Prefs.adaptive = checked; ReceiverService.instance?.setAdaptive(checked); b.sliderLatency.isEnabled = !checked; b.latencyRow.isEnabled = !checked; updateLatencyHint() }
        b.btnScan.setOnClickListener { val svc = ReceiverService.instance; if (svc == null) { toast("Сначала нажмите «Слушать»"); return@setOnClickListener }; Bus.discovered.clear(); b.tvRxPeer.text = "Поиск передатчиков в сети…"; svc.probe(); ui.postDelayed({ showDevices() }, 2000) }
        b.btnRx.setOnClickListener { if (Bus.receiverOn) { ReceiverService.instance?.stopSelf(); toast("Приём остановлен") } else startReceiver() }
    }
    private fun nudge(delta: Int) { applyLatency((Bus.rxTargetMs + delta).coerceIn(0, 1000)) }
    private fun applyLatency(ms: Int) { val v = ms.coerceIn(0, 1000); Bus.rxTargetMs = v; Prefs.latencyMs = v; ReceiverService.instance?.setLatency(v); b.sliderLatency.value = v.toFloat(); b.tvLatency.text = String.format(Locale.US, "%d мс", v); updateLatencyHint() }
    private fun updateLatencyHint() {
        b.tvLatHint.text = if (b.swAdaptive.isChecked) "Адаптивный режим: буфер подбирается автоматически по джиттеру сети (сейчас ${Bus.rxTargetMs} мс)."
        else "Задержка = сеть (${Bus.rxNetMs} мс) + буфер (${Bus.rxTargetMs} мс) + вывод. Увеличивайте при заиканиях, уменьшайте для минимальной задержки."
    }
    private fun startReceiver() {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        val missing = perms.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) { afterPermission = { startReceiver() }; permLauncher.launch(missing.toTypedArray()); return }
        savePrefs()
        val i = Intent(this, ReceiverService::class.java)
            .putExtra(ReceiverService.EXTRA_PORT, b.etPortRx.text.toString().toIntOrNull() ?: Proto.DEFAULT_PORT)
            .putExtra(ReceiverService.EXTRA_LATENCY, Bus.rxTargetMs)
            .putExtra(ReceiverService.EXTRA_ADAPTIVE, b.swAdaptive.isChecked)
            .putExtra(ReceiverService.EXTRA_PEER, b.etPeer.text.toString().trim())
        Bus.rxError = null; shownRxError = null; Bus.discovered.clear()
        ContextCompat.startForegroundService(this, i)
        toast("Приём запущен. Идёт поиск передатчика…")
        ui.postDelayed({ if (Bus.rxPackets == 0L) showDevices() }, 2500)
    }
    private fun showDevices() {
        val items = synchronized(Bus.discovered) { Bus.discovered.toTypedArray() }
        if (items.isEmpty()) { b.tvRxPeer.text = if (Bus.rxPeer == "—") "Передатчик не найден" else Bus.rxPeer; if (Bus.rxPackets == 0L) toast("Передатчики не найдены. Проверьте одну сеть/Wi-Fi и запущенный передатчик."); return }
        b.tvRxPeer.text = "Найдено: ${items.size}"
        AlertDialog.Builder(this).setTitle("Найденные передатчики").setItems(items) { _, which -> selectDevice(items[which]) }.setNegativeButton("Закрыть", null).show()
    }
    private fun selectDevice(entry: String) {
        val m = Regex("(\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}):(\\d+)").find(entry) ?: return
        val ip = m.groupValues[1]; val port = m.groupValues[2].toIntOrNull() ?: Proto.DEFAULT_PORT
        b.etPeer.setText(ip); Prefs.senderHost = ip
        ReceiverService.instance?.setPeerAddress(InetSocketAddress(ip, port))
        ReceiverService.instance?.probe()
        toast("Передатчик выбран: $ip:$port")
    }
    private fun restorePrefs() {
        b.etHost.setText(Prefs.peerHost); b.etPeer.setText(Prefs.senderHost)
        b.etPortTx.setText(Prefs.port.toString()); b.etPortRx.setText(Prefs.port.toString())
        b.spRate.setSelection(rates.indexOf(Prefs.rate).coerceAtLeast(0))
        b.spChannels.setSelection(if (Prefs.channels == 2) 1 else 0)
        b.spFrame.setSelection(frames.indexOf(Prefs.frameMs).coerceAtLeast(1))
        if (Prefs.source == Proto.SRC_CAPTURE && b.rbCapture.isEnabled) b.rbCapture.isChecked = true else b.rbMic.isChecked = true
        Bus.rxTargetMs = Prefs.latencyMs
        b.sliderLatency.value = Prefs.latencyMs.toFloat().coerceIn(0f, 1000f)
        b.tvLatency.text = String.format(Locale.US, "%d мс", Prefs.latencyMs)
        b.swAdaptive.isChecked = Prefs.adaptive
        b.sliderLatency.isEnabled = !Prefs.adaptive; b.latencyRow.isEnabled = !Prefs.adaptive
        updateLatencyHint()
    }
    private fun savePrefs() {
        Prefs.peerHost = b.etHost.text.toString().trim().ifEmpty { "auto" }
        Prefs.senderHost = b.etPeer.text.toString().trim()
        Prefs.port = b.etPortTx.text.toString().toIntOrNull() ?: Proto.DEFAULT_PORT
        Prefs.rate = rates[b.spRate.selectedItemPosition]
        Prefs.channels = if (b.spChannels.selectedItemPosition == 1) 2 else 1
        Prefs.frameMs = frames[b.spFrame.selectedItemPosition]
        Prefs.source = if (b.rbCapture.isChecked) Proto.SRC_CAPTURE else Proto.SRC_MIC
        Prefs.latencyMs = Bus.rxTargetMs
        Prefs.adaptive = b.swAdaptive.isChecked
    }
    private fun refresh() {
        val ips = NetInfo.localIps().map { it.second }.distinct()
        b.tvLocalIp.text = if (ips.isEmpty()) "IP телефона: нет подключения к Wi-Fi" else "IP этого телефона: " + ips.joinToString(" · ")

        b.meterTx.setLevel(if (Bus.senderOn) Bus.txLevel else 0f)
        b.btnTx.text = if (Bus.senderOn) "■  Остановить трансляцию" else "▶  Запустить трансляцию"
        b.tvTxStats.text = buildString {
            append(if (Bus.senderOn) "● В ЭФИРЕ" else "○ ОСТАНОВЛЕНО")
            append("\nИсточник: ").append(if (Bus.txSource == Proto.SRC_CAPTURE) "звук приложений (Musico)" else "микрофон")
            append("\nФормат: ").append("${Bus.txRate/1000} кГц, ").append(if (Bus.txChannels == 2) "стерео" else "моно").append(", кадр ${Bus.txFrameMs} мс")
            append("\nАдресат: ").append(Bus.txTarget)
            append("\nПакетов: ").append(Bus.txPackets).append("   Битрейт: ").append(Bus.txBitrate).append(" кбит/с")
            append("\nПриёмников онлайн: ").append(Bus.txPeers)
            Bus.txError?.let { append("\n⚠ ").append(it) }
        }
        b.meterRx.setLevel(if (Bus.receiverOn) Bus.rxLevel else 0f)
        b.btnRx.text = if (Bus.receiverOn) "■  Остановить приём" else "▶  Слушать"
        b.tvE2e.text = if (Bus.rxPackets > 0) String.format(Locale.US, "≈ %d мс", Bus.rxE2eMs) else "— мс"
        b.tvRxStats.text = buildString {
            append(if (Bus.receiverOn) "● СЛУШАЕМ" else "○ ОСТАНОВЛЕНО")
            append("\nИсточник: ").append(Bus.rxPeer)
            append("\nПоток: ").append(if (Bus.rxRate > 0) "${Bus.rxRate/1000} кГц, " else "").append(if (Bus.rxChannels == 2) "стерео" else if (Bus.rxChannels == 1) "моно" else "—").append("   ").append(Bus.rxBitrate).append(" кбит/с")
            append("\nБуфер: ").append(Bus.rxBufMs).append(" / цель ").append(Bus.rxTargetMs).append(" мс")
            append("\nСеть: ").append(Bus.rxNetMs).append(" мс   RTT: ").append(Bus.rxRttMs).append(" мс   джиттер: ").append(String.format(Locale.US, "%.1f", Bus.rxJitterMs)).append(" мс")
            append("\nЧасы: ").append(if (Bus.rxSynced) String.format(Locale.US, "синхр. (offset %.1f мс)", Bus.rxOffsetMs) else "не синхронизированы")
            append("\nПакетов: ").append(Bus.rxPackets).append("   потеряно: ").append(Bus.rxLost).append("   опоздало: ").append(Bus.rxLate)
            append("\nДропов (коррекция): ").append(Bus.rxDrops).append("   тишина (недобор): ").append(Bus.rxUnderruns)
            Bus.rxError?.let { append("\n⚠ ").append(it) }
        }
        if (!b.sliderLatency.isPressed) { val v = Bus.rxTargetMs.toFloat().coerceIn(0f, 1000f); if (kotlin.math.abs(b.sliderLatency.value - v) > 0.5f) b.sliderLatency.value = v; b.tvLatency.text = String.format(Locale.US, "%d мс", Bus.rxTargetMs) }
        updateLatencyHint()
        Bus.txError?.let { if (it != shownTxError) { shownTxError = it; toast("Передатчик: $it") } }
        Bus.rxError?.let { if (it != shownRxError) { shownRxError = it; toast("Приёмник: $it") } }
    }
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
