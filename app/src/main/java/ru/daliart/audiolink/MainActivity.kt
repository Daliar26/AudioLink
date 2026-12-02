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
import android.net.wifi.WifiManager

class MainActivity : Activity() {
    private lateinit var host: EditText
    private lateinit var status: TextView
    private val projectionRequest = 1001
    private val permissionRequest = 1002
    private var waitingForCapture = false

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
            setPadding(0,8,0,24)
        })
        root.addView(TextView(this).apply {
            text = "IP телефона-приёмника:"
            textSize = 16f
        })
        host = EditText(this).apply {
            hint = "Например: 192.168.1.105"
            setSingleLine()
            setText("192.168.1.100")
        }
        root.addView(host)
        root.addView(button("ПРИЁМНИК — ожидать звук") {
            startService(Intent(this, AudioLinkService::class.java).setAction(AudioLinkService.RX))
            show("Приёмник запущен. Порт 47821. Узнай IP этого телефона в настройках Wi‑Fi.")
        })
        root.addView(button("ПЕРЕДАТЧИК — транслировать звук") {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                waitingForCapture = true
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), permissionRequest)
            } else requestCapture()
        })
        root.addView(button("ОСТАНОВИТЬ") {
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
            text = "Оба телефона должны быть в одной Wi‑Fi сети или подключены к точке доступа. На передатчике подтвердите системный запрос захвата звука."
            textSize = 13f
            setPadding(0,18,0,0)
        })
        setContentView(root)
        createChannel()
    }

    private fun button(label: String, action: () -> Unit) =
        Button(this).apply {
            text = label
            textSize = 14f
            setOnClickListener { action() }
        }

    private fun show(s: String) { status.text = s }

    private fun requestCapture() {
        val ip = host.text.toString().trim()
        if (ip.isBlank()) { show("Укажите IP приёмника"); return }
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
            show("Подключение к приёмнику…")
        } else if (requestCode == projectionRequest) show("Захват звука отменён")
    }

    override fun onRequestPermissionsResult(r: Int, p: Array<out String>, g: IntArray) {
        super.onRequestPermissionsResult(r,p,g)
        if (r == permissionRequest && g.isNotEmpty() && g[0] == PackageManager.PERMISSION_GRANTED) requestCapture()
        else show("Необходимо разрешение на запись звука")
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel("audiolink", "AudioLink", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }
}
