package io.github.eiji_der_sonnige.conversa.data

import android.content.Context
import android.util.AtomicFile
import io.github.eiji_der_sonnige.conversa.core.AppLog
import io.github.eiji_der_sonnige.conversa.crypto.Vault
import io.github.eiji_der_sonnige.conversa.crypto.VaultLockedException
import org.json.JSONObject
import java.io.File

/**
 * Alle lokalen Dateien werden mit Keystore-Schlüsseln verschlüsselt geschrieben (siehe [Vault]).
 *
 * Bei gesperrtem Gerät ist der geschützte Schlüssel nicht nutzbar. Schreibvorgänge warten dann im Speicher und
 * werden beim Entsperren nachgeholt ([onUnlocked]); Lesevorgänge werfen [VaultLockedException], damit niemand eine
 * nicht lesbare Datei für leer hält und überschreibt.
 */
object SecureFiles {
    private const val TAG = "SecureFiles"
    const val INBOX = "inbox.json"
    /** Bei gesperrtem Gerät per Double Ratchet entschlüsselte Rumors (der Ratchet ist danach weitergeschaltet). */
    const val INBOX_DR = "inbox_dr.json"
    /** Forward Secrecy (H2): eigene PreKeys und ein Ratchet-State je Kontakt ([RATCHET_PREFIX] + pubkey). */
    const val PREKEYS = "prekeys.json"
    const val RATCHET_PREFIX = "dr_"
    /** Fehlversuchszähler für Anmeldung und 2FA (siehe AuthLimits). */
    const val LIMITS = "limits.json"

    /**
     * Diese Dateien müssen auch bei gesperrtem Gerät les- und schreibbar sein (Hintergrundempfang). Ratchet-States
     * gehören dazu: Jede empfangene Nachricht schaltet den Ratchet weiter, und ein nicht gespeicherter State
     * würde die Session zerstören. Forward Secrecy für bereits empfangene Nachrichten bleibt davon unberührt.
     */
    private val RECEIVE_FILES = setOf(AppSettings.FILE, INBOX, INBOX_DR, PREKEYS, LIMITS)

    private fun tierFor(name: String) =
        if (name in RECEIVE_FILES || name.startsWith(RATCHET_PREFIX)) Vault.Tier.RECEIVE else Vault.Tier.PROTECTED

    /** Namen aller Dateien mit diesem Präfix (z. B. alle Ratchet-States). */
    @Synchronized
    fun list(ctx: Context, prefix: String): List<String> =
        (dir(ctx).listFiles()?.map { it.name }.orEmpty() + pending.keys)
            .filter { it.startsWith(prefix) && !it.endsWith(".new") && !it.endsWith(".bak") }
            .distinct()

    private fun dir(ctx: Context) = File(ctx.filesDir, "secure").apply { mkdirs() }

    /** Noch nicht geschriebene Inhalte, solange das Gerät gesperrt ist (Klartext liegt ohnehin im Speicher der App). */
    private val pending = LinkedHashMap<String, ByteArray>()

    private fun writeNow(ctx: Context, name: String, data: ByteArray) {
        val blob = Vault.encrypt(data, tierFor(name))
        val f = AtomicFile(File(dir(ctx), name))
        val out = f.startWrite()
        try {
            out.write(blob)
            f.finishWrite(out)
        } catch (e: Exception) {
            f.failWrite(out)
            throw e
        }
    }

    @Synchronized
    fun write(ctx: Context, name: String, data: ByteArray) {
        try {
            writeNow(ctx, name, data)
            pending.remove(name)
        } catch (e: VaultLockedException) {
            // Kopie: Aufrufer dürfen ihren Puffer nach dem Schreiben überschreiben (N1).
            pending[name] = data.copyOf()
        }
    }

    /**
     * Liest und entschlüsselt. `null`, wenn die Datei fehlt oder beschädigt ist.
     * @throws VaultLockedException wenn die Datei existiert, aber erst nach dem Entsperren lesbar ist.
     */
    @Synchronized
    fun read(ctx: Context, name: String): ByteArray? {
        pending[name]?.let { return it.copyOf() }
        val file = File(dir(ctx), name)
        if (!file.exists()) return null
        val blob = AtomicFile(file).readFully()
        return try {
            Vault.decrypt(blob).also { plain ->
                // Altes Format (bis 1.4): gleich mit dem neuen Schlüssel neu schreiben, falls möglich.
                if (Vault.isLegacy(blob) && !Vault.isLocked()) {
                    try { writeNow(ctx, name, plain) } catch (e: Exception) { AppLog.w(TAG, "Umschlüsseln später: ${e.javaClass.simpleName}") }
                }
            }
        } catch (e: VaultLockedException) {
            throw e
        } catch (e: Exception) {
            if (Vault.isLocked() && Vault.tierOf(blob) == Vault.Tier.PROTECTED) throw VaultLockedException()
            null
        }
    }

    @Synchronized
    fun exists(ctx: Context, name: String): Boolean = name in pending || File(dir(ctx), name).exists()

    fun writeJson(ctx: Context, name: String, o: JSONObject) = write(ctx, name, o.toString().toByteArray())

    fun readJson(ctx: Context, name: String): JSONObject? =
        read(ctx, name)?.let { try { JSONObject(String(it)) } catch (e: Exception) { null } }

    @Synchronized
    fun delete(ctx: Context, name: String) {
        pending.remove(name)
        AtomicFile(File(dir(ctx), name)).delete()
    }

    /** Wartet diese Datei noch auf das Entsperren? */
    @Synchronized
    fun isPending(name: String): Boolean = name in pending

    /** Wartet noch etwas auf das Entsperren? */
    @Synchronized
    fun hasPending(): Boolean = pending.isNotEmpty()

    /**
     * Nach dem Entsperren (bzw. beim Start im entsperrten Zustand): wartende Schreibvorgänge nachholen und Dateien
     * im alten Format umschlüsseln. Ist alles umgestellt, wird der alte Schlüssel gelöscht. Gibt `true` zurück, wenn
     * nichts mehr wartet.
     */
    @Synchronized
    fun onUnlocked(ctx: Context): Boolean {
        if (Vault.isLocked()) return false
        for ((name, data) in pending.entries.toList()) {
            try {
                writeNow(ctx, name, data)
                pending.remove(name)
            } catch (e: Exception) {
                AppLog.w(TAG, "Nachholen fehlgeschlagen: ${e.javaClass.simpleName}")
            }
        }
        if (Vault.hasLegacyKey()) {
            var allMigrated = true
            dir(ctx).listFiles()?.forEach { f ->
                if (!f.isFile || f.name.endsWith(".new") || f.name.endsWith(".bak")) return@forEach
                val blob = try { AtomicFile(f).readFully() } catch (e: Exception) { return@forEach }
                if (!Vault.isLegacy(blob)) return@forEach
                try {
                    writeNow(ctx, f.name, Vault.decrypt(blob))
                } catch (e: Exception) {
                    allMigrated = false
                    AppLog.w(TAG, "Umschlüsseln fehlgeschlagen: ${e.javaClass.simpleName}")
                }
            }
            if (allMigrated) Vault.deleteLegacyKey()
        }
        return pending.isEmpty()
    }

    /** Löscht sämtliche lokalen Daten (Abmelden). */
    @Synchronized
    fun wipeAll(ctx: Context) {
        pending.clear()
        dir(ctx).deleteRecursively()
        ctx.cacheDir.deleteRecursively()
        Vault.deleteKeys()
    }
}
