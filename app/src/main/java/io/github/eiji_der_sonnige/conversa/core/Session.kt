package io.github.eiji_der_sonnige.conversa.core

import android.content.Context
import io.github.eiji_der_sonnige.conversa.crypto.Identity
import io.github.eiji_der_sonnige.conversa.crypto.KdfVersion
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
    /**
     * Gespeicherte Sitzung, binär statt JSON, damit der Schlüssel nie als (nicht überschreibbarer) Hex-String im
     * Speicher liegt (N1). Format 2: Version, Schlüsselableitung (0 = unbekannt, 1 = V1, 2 = V2), Anzahl früherer
     * Schlüssel n, privater Schlüssel (32 Byte), n frühere Schlüssel (je 32 Byte, Kontoumzug), Benutzername (UTF-8).
     * Format 1 (nur Vorabversion): Version, Schlüssel, Benutzername.
     */
    const val FILE = "session.bin"
    /** Format bis 1.4.x: JSON mit dem Schlüssel als Hex-String. Wird beim ersten Lesen umgestellt. */
    private const val LEGACY_FILE = "session.json"
    private const val FORMAT = 2
    private const val TAG = "Session"

    private val _messenger = MutableStateFlow<Messenger?>(null)
    val messenger: StateFlow<Messenger?> = _messenger

    /** Ist gerade eine Activity sichtbar? Wird auf neu gestartete Messenger übertragen. */
    @Volatile private var foreground = false

    fun current(): Messenger? = _messenger.value

    /** Gibt es eine gespeicherte Sitzung (auch im alten Format)? */
    fun hasSaved(ctx: Context): Boolean = SecureFiles.exists(ctx, FILE) || SecureFiles.exists(ctx, LEGACY_FILE)

    /** Speichert die Sitzung nach erfolgreicher Anmeldung. */
    fun save(ctx: Context, identity: Identity) {
        val user = identity.username.toByteArray(Charsets.UTF_8)
        val prev = identity.previousKeys
        val data = ByteArray(3 + 32 * (1 + prev.size) + user.size)
        data[0] = FORMAT.toByte()
        data[1] = (identity.kdf?.ordinal?.plus(1) ?: 0).toByte()
        data[2] = prev.size.toByte()
        identity.privKey.copyInto(data, 3)
        prev.forEachIndexed { i, k -> k.copyInto(data, 35 + 32 * i) }
        user.copyInto(data, 35 + 32 * prev.size)
        try {
            SecureFiles.write(ctx, FILE, data)
        } finally {
            data.fill(0)
        }
    }

    /**
     * Liest die gespeicherte Sitzung, `null` wenn keine da ist.
     * @throws io.github.eiji_der_sonnige.conversa.crypto.VaultLockedException erst nach dem Entsperren lesbar
     */
    private fun load(ctx: Context): Identity? {
        SecureFiles.read(ctx, FILE)?.let { d ->
            try {
                if (d.size > 34 && d[0] == 1.toByte()) {
                    return Identity(d.copyOfRange(1, 33), String(d, 33, d.size - 33, Charsets.UTF_8))
                }
                if (d.size < 36 || d[0] != FORMAT.toByte()) return null
                val kdf = KdfVersion.entries.getOrNull(d[1] - 1)
                val n = d[2].toInt() and 0xff
                val userStart = 35 + 32 * n
                if (d.size <= userStart) return null
                val prev = List(n) { d.copyOfRange(35 + 32 * it, 67 + 32 * it) }
                return Identity(d.copyOfRange(3, 35), String(d, userStart, d.size - userStart, Charsets.UTF_8), kdf, prev)
            } finally {
                d.fill(0)
            }
        }
        val old = SecureFiles.readJson(ctx, LEGACY_FILE) ?: return null
        val identity = Identity(old.getString("priv").hexToBytes(), old.getString("user"))
        save(ctx, identity)
        // Alte Datei erst löschen, wenn die neue wirklich geschrieben ist.
        if (!SecureFiles.isPending(FILE)) SecureFiles.delete(ctx, LEGACY_FILE)
        AppLog.i(TAG, "Sitzung ins Binärformat umgestellt")
        return identity
    }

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
            val identity = load(ctx) ?: return null
            start(ctx, identity, AppSettings.load(ctx))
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

    /** Beendet den Messenger und überschreibt den privaten Schlüssel im Speicher (N1). */
    @Synchronized
    fun stop() {
        _messenger.value?.let {
            it.stop()
            it.identity.wipe()
        }
        _messenger.value = null
    }

    fun setForeground(fg: Boolean) {
        foreground = fg
        _messenger.value?.inForeground = fg
    }
}
