package io.github.eiji_der_sonnige.conversa.data

import android.content.Context
import io.github.eiji_der_sonnige.conversa.core.AppLog
import io.github.eiji_der_sonnige.conversa.crypto.DoubleRatchet
import io.github.eiji_der_sonnige.conversa.crypto.LocalPreKeys
import org.json.JSONObject

/**
 * Lokale Daten für Forward Secrecy (H2): ein Double-Ratchet-State je Kontakt und die eigenen PreKeys.
 * Liegen über [SecureFiles] im Empfangs-Tier (auch bei gesperrtem Gerät nutzbar) und werden beim Abmelden
 * mit gelöscht.
 */
object RatchetStore {
    private const val TAG = "RatchetStore"
    private val HEX64 = Regex("^[0-9a-f]{64}$")

    private fun fileOf(peer: String): String {
        require(HEX64.matches(peer)) { "Ungültiger Schlüssel" }
        return SecureFiles.RATCHET_PREFIX + peer
    }

    fun load(ctx: Context, peer: String): DoubleRatchet.RatchetState? {
        val data = SecureFiles.read(ctx, fileOf(peer)) ?: return null
        return try {
            DoubleRatchet.RatchetState.fromByteArray(data)
        } catch (e: Exception) {
            // Beschädigt: wie "keine Session" behandeln. Die nächste Session überschreibt die Datei.
            AppLog.w(TAG, "Ratchet-State unlesbar: ${e.javaClass.simpleName}")
            null
        }
    }

    fun save(ctx: Context, peer: String, state: DoubleRatchet.RatchetState) =
        SecureFiles.write(ctx, fileOf(peer), state.toByteArray())

    fun delete(ctx: Context, peer: String) = SecureFiles.delete(ctx, fileOf(peer))

    /** Alle Kontakte mit gespeicherter Session. */
    fun peers(ctx: Context): List<String> =
        SecureFiles.list(ctx, SecureFiles.RATCHET_PREFIX).map { it.removePrefix(SecureFiles.RATCHET_PREFIX) }
            .filter { HEX64.matches(it) }

    fun loadPreKeys(ctx: Context): LocalPreKeys? =
        SecureFiles.readJson(ctx, SecureFiles.PREKEYS)?.let {
            try { LocalPreKeys.fromJson(it) } catch (e: Exception) { null }
        }

    fun savePreKeys(ctx: Context, keys: LocalPreKeys) = SecureFiles.writeJson(ctx, SecureFiles.PREKEYS, keys.toJson())

    fun deletePreKeys(ctx: Context) = SecureFiles.delete(ctx, SecureFiles.PREKEYS)
}
