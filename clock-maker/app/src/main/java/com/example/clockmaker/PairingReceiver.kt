package com.example.clockmaker

import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Receives the pairing code typed into the notification and pairs with the phone's adbd. */
class PairingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(AdbInstaller.KEY_CODE)?.toString().orEmpty()
        val port = intent.getIntExtra(AdbInstaller.EXTRA_PORT, 0)
        val app = context.applicationContext
        val pending = goAsync()
        Thread {
            try {
                AdbInstaller.pair(app, port, code)
                AdbInstaller.stopPairingDiscovery()
                AdbInstaller.status(app, "Paired. Go back to Clock Maker and choose \"Install with adb\" again.")
            } catch (e: Throwable) {
                AdbInstaller.status(app, "Pairing failed: ${e.message}. Tap \"Pair device with pairing code\" again for a new code.")
            } finally {
                pending.finish()
            }
        }.start()
    }
}
