package com.audiolink.app
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
class CommandReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_OPEN = "com.audiolink.OPEN"
        const val ACTION_STOP_TX = "com.audiolink.STOP_TX"
        const val ACTION_STOP_RX = "com.audiolink.STOP_RX"
    }
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_STOP_TX -> SenderService.instance?.let { it.stopSelf() }
            ACTION_STOP_RX -> ReceiverService.instance?.let { it.stopSelf() }
            ACTION_OPEN -> { val i = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP); try { context.startActivity(i) } catch (_: Exception) {} }
        }
    }
}
