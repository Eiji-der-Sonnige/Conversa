package io.github.eiji_der_sonnige.conversa

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import io.github.eiji_der_sonnige.conversa.core.Notifier
import io.github.eiji_der_sonnige.conversa.core.Session
import io.github.eiji_der_sonnige.conversa.crypto.Vault

class ConversaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Vault.init(this)
        Notifier.createChannel(this)
        // Sicherheitsfund M6: Beim Ausschalten des Bildschirms den Datenschlüssel vergessen, beim Entsperren
        // Wartendes nachholen. Diese System-Broadcasts gibt es nur für zur Laufzeit registrierte Empfänger.
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> Vault.onScreenOff()
                    Intent.ACTION_USER_PRESENT -> Session.onUnlocked(ctx)
                }
            }
        }
        registerReceiver(
            receiver,
            IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT) },
            RECEIVER_NOT_EXPORTED
        )
        // Beim Start im entsperrten Zustand: Dateien im alten Format (bis 1.4) umschlüsseln.
        Session.onUnlocked(this)
    }
}
