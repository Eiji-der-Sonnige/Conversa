package io.github.eiji_der_sonnige.conversa.core

import android.content.Context
import io.github.eiji_der_sonnige.conversa.crypto.Identity
import io.github.eiji_der_sonnige.conversa.crypto.Vault
import io.github.eiji_der_sonnige.conversa.crypto.VaultLockedException
import io.github.eiji_der_sonnige.conversa.crypto.hexToBytes
import io.github.eiji_der_sonnige.conversa.data.AppSettings
import io.github.eiji_der_sonnige.conversa.data.Inbox
import io.github.eiji_der_sonnige.conversa.data.SecureFiles
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Hält den laufenden Messenger app-weit (nicht in der Activity). So kann der Hintergrunddienst die
 * Verbindung offen halten, auch wenn die Oberfläche geschlossen wurde, und beim erneuten Öffnen wird
 * dieselbe Verbindung weiterverwendet.
 */
object Session {
    const val FILE = "session.json"

    private val _messenger = MutableStateFlow<Messenger?>(null)
    val messenger: StateFlow<Messenger?> = _messenger

    /** Ist gerade eine Activity sichtbar? Wird auf neu gestartete Messenger übertragen. */
    @Volatile private var foreground = false

    fun current(): Messenger? = _messenger.value

    @Synchronized
    fun start(ctx: Context, identity: Identity, settings: AppSettings): Messenger {
        _messenger.value?.stop()
        val m = Messenger(ctx.applicationContext, identity, settings)
        m.inForeground = foreground
        m.start()
        _messenger.value = m
        return m
    }

    /**
     * Eine gespeicherte Sitzung existiert, ist aber erst nach dem Entsperren lesbar (Sicherheitsfund M6).
     * Der Hintergrunddienst wartet dann, statt sich zu beenden; [onUnlocked] holt den Start nach.
     */
    @Volatile var waitingForUnlock = false
        private set

    /** Startet aus der gespeicherten Sitzung, falls noch kein Messenger läuft (z. B. nach Neustart des Handys). */
    @Synchronized
    fun restore(ctx: Context): Messenger? {
        _messenger.value?.let { return it }
        return try {
            val s = SecureFiles.readJson(ctx, FILE) ?: return null
            start(ctx, Identity(s.getString("priv").hexToBytes(), s.getString("user")), AppSettings.load(ctx))
                .also { waitingForUnlock = false }
        } catch (e: VaultLockedException) {
            waitingForUnlock = true
            null
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Gerät wurde entsperrt bzw. die App geöffnet: wartende Schreibvorgänge nachholen, alte Dateien umschlüsseln,
     * den Eingangspuffer leeren und eine wartende Sitzung starten. Läuft im Hintergrund-Thread.
     */
    fun onUnlocked(ctx: Context) {
        val app = ctx.applicationContext
        thread(name = "conversa-unlock") {
            synchronized(this) {
                if (Vault.isLocked()) return@thread
                current()?.store?.flush()
                val allWritten = SecureFiles.onUnlocked(app)
                val m = current()
                if (m != null) {
                    if (allWritten) Inbox.clear(app)
                } else if (waitingForUnlock) {
                    restore(app) // übernimmt den Eingangspuffer selbst (Messenger.start)
                }
            }
        }
    }

    @Synchronized
    fun stop() {
        _messenger.value?.stop()
        _messenger.value = null
    }

    fun setForeground(fg: Boolean) {
        foreground = fg
        _messenger.value?.inForeground = fg
    }
}
