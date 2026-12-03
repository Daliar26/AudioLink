package ru.daliart.audiolink

import android.app.*
import android.os.*
import android.content.*
import android.media.projection.MediaProjectionManager
import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.view.Gravity
import android.widget.*

class MainActivity : Activity() {
    private lateinit var host: EditText
    private lateinit var status: TextView
    private lateinit var ownIp: TextView

    private val projectionRequest = 1001
    private val permissionRequest = 1002
    private var waitingForCapture = false
    private var pendingTransmit = false
    private var currentRole = "IDLE"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 35, 24, 24)
            setBackgroundColor(Color.rgb(245,247,250))
        }

        root.addView(TextView(this).apply {
            text = "AudioLink"
            textSize = 30f
            setTextColor(Color.rgb(25,75,145))
            gravity = Gravity.CENTER
        })

        root.addView(TextView(this).apply {
            text = "Передача звука между Android-устройствами"
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(0,8,0,20)
        })

        ownIp = TextView(this).apply {
            textSize = 16f
            setTextColor(Color.rgb(25,75,145))
            setPadding(0,8,0,12)
        }
        root.addView(ownIp)
        updateOwnIp()

        root.addView(TextView(this).apply {
            text = "IP телефона-приёмника:"
            textSize = 16f
        })

        host = EditText(this).apply {
            hint = "IP будет найден автоматически"
            setSingleLine()
        }
        root.addView(host)

        val delayLabel = TextView(this).apply {
            textSize = 16f
            setPadding(0,14,0,4)
        }
        root.addView(delayLabel)
        val delay = SeekBar(this).apply {
            max = 200
            progress = getSharedPreferences(AudioLinkService.PREFS, MODE_PRIVATE)
                .getInt(AudioLinkService.DELAY, 250) / 10
        }
        val lockDelay = CheckBox(this).apply {
            text = "Зафиксировать задержку"
            isChecked = getSharedPreferences(AudioLinkService.PREFS, MODE_PRIVATE)
                .getBoolean(AudioLinkService.LOCK, false)
        }
        fun updateDelay() {
            val ms = delay.progress * 10
            delayLabel.text = "Задержка воспроизведения: ${ms} мс"
            getSharedPreferences(AudioLinkService.PREFS, MODE_PRIVATE).edit()
                .putInt(AudioLinkService.DELAY, ms)
                .putBoolean(AudioLinkService.LOCK, lockDelay.isChecked).apply()
        }
        delay.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, value: Int, fromUser: Boolean) { updateDelay() }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        lockDelay.setOnCheckedChangeListener { _, checked ->
            delay.isEnabled = !checked
            updateDelay()
        }
        delay.isEnabled = !lockDelay.isChecked
        root.addView(delayLabel)
        root.addView(delay)
        root.addView(lockDelay)
        updateDelay()

        root.addView(button("ПРИЁМНИК — я тут, ожидать звук") {
            currentRole = "RX"
            pendingTransmit = false
            LanDiscovery.setRole("RX")
            startForegroundService(
                Intent(this, AudioLinkService::class.java).setAction(AudioLinkService.RX)
            )
            show("Я тут. Приёмник ожидает передатчик. Порт 47821.")
        })

        root.addView(button("ПЕРЕДАТЧИК — найти приёмник и передать звук") {
            currentRole = "TX"
            LanDiscovery.setRole("TX")
            val ip = host.text.toString().trim()
            if (ip.isNotBlank()) {
                startCaptureFlow()
            } else {
                pendingTransmit = true
                LanDiscovery.askNow()
                show("Отправляю «Где вы?». Ищу приёмник в локальной сети…")
            }
        })

        root.addView(button("ОБНОВИТЬ МОЙ IP") {
            updateOwnIp()
            LanDiscovery.askNow()
            show("IP обновлён. Поиск устройств выполняется.")
        })

        root.addView(button("ОСТАНОВИТЬ") {
            pendingTransmit = false
            currentRole = "IDLE"
            LanDiscovery.setRole("IDLE")
            stopService(Intent(this, AudioLinkService::class.java))
            show("Передача остановлена")
        })

        status = TextView(this).apply {
            text = "Готов к работе"
            textSize = 16f
            setPadding(0,25,0,10)
        }
        root.addView(status)

        root.addView(TextView(this).apply {
            text = "Оба телефона должны быть в одной Wi‑Fi сети или точке доступа. На передатчике подтвердите системный запрос захвата звука."
            textSize = 13f
            setPadding(0,18,0,0)
        })

        setContentView(root)
        createChannel()

        LanDiscovery.start { peer ->
            runOnUiThread {
                if (peer.role == "RX" && currentRole == "TX") {
                    host.setText(peer.ip)
                    show("Приёмник найден: ${peer.ip}")
                    if (pendingTransmit) {
                        pendingTransmit = false
                        startCaptureFlow()
                    }
                } else if (peer.role == "TX" && currentRole == "RX") {
                    show("Передатчик найден: ${peer.ip}. Приёмник ожидает звук.")
                }
            }
        }
    }

    private fun updateOwnIp() {
        ownIp.text = "Мой IP в сети: ${LanDiscovery.localIp()}"
    }

    private fun button(label: String, action: () -> Unit) =
        Button(this).apply {
            text = label
            textSize = 14f
            setOnClickListener { action() }
        }

    private fun show(s: String) {
        status.text = s
    }

    private fun startCaptureFlow() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            waitingForCapture = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), permissionRequest)
        } else {
            requestCapture()
        }
    }

    private fun requestCapture() {
        val ip = host.text.toString().trim()
        if (ip.isBlank()) {
            show("Приёмник ещё не найден. Повторите поиск.")
            pendingTransmit = true
            LanDiscovery.setRole("TX")
            return
        }
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), projectionRequest)
    }

    @Deprecated("Legacy activity result callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == projectionRequest && resultCode == RESULT_OK && data != null) {
            val service = Intent(this, AudioLinkService::class.java).apply {
                action = AudioLinkService.TX
                putExtra("resultCode", resultCode)
                putExtra("projectionData", data)
                putExtra("host", host.text.toString().trim())
            }
            startForegroundService(service)
            show("Подключение к приёмнику ${host.text}…")
        } else if (requestCode == projectionRequest) {
            show("Захват звука отменён")
        }
    }

    override fun onRequestPermissionsResult(r: Int, p: Array<out String>, g: IntArray) {
        super.onRequestPermissionsResult(r,p,g)
        if (r == permissionRequest && g.isNotEmpty() &&
            g[0] == PackageManager.PERMISSION_GRANTED) {
            if (waitingForCapture) {
                waitingForCapture = false
                requestCapture()
            }
        } else {
            waitingForCapture = false
            show("Необходимо разрешение на запись звука")
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                "audiolink", "AudioLink", NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    override fun onResume() {
        super.onResume()
        if (::ownIp.isInitialized) updateOwnIp()
    }

    override fun onDestroy() {
        super.onDestroy()
    }
}
