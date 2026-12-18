package io.github.eiji_der_sonnige.conversa.crypto

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import io.github.eiji_der_sonnige.conversa.core.AppLog
import java.io.File
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Der geschützte Schlüssel ist nicht nutzbar, weil das Gerät gesperrt ist. Die Daten sind nicht verloren. */
class VaultLockedException : IOException("Gerät gesperrt")

/**
 * Schlüssel im Android Keystore (Sicherheitsfund M6). Es gibt zwei Stufen:
 *
 *  - [Tier.PROTECTED] (Sitzung mit privatem Schlüssel, Verlauf, Kontakte, 2FA): verschlüsselt mit einem zufälligen
 *    Datenschlüssel (DEK, AES-256-GCM). Den DEK verpackt ein Keystore-Schlüssel (KEK), der nur bei entsperrtem
 *    Gerät nutzbar ist (`setUnlockedDeviceRequired`) und, wo vorhanden, im StrongBox-Chip liegt. StrongBox ist für
 *    große Datenmengen zu langsam, deshalb verpackt er nur den DEK (Empfehlung von Android). Der DEK bleibt nur im
 *    Speicher, solange der Bildschirm an und das Gerät entsperrt ist.
 *  - [Tier.RECEIVE] (Einstellungen, Eingangspuffer mit ohnehin Ende-zu-Ende-verschlüsselten Gift Wraps): ein
 *    Keystore-Schlüssel ohne Entsperrpflicht, damit der Hintergrundempfang auch bei gesperrtem Gerät arbeitet.
 *
 * Dateiformat: "CV" + Stufe (1 Byte) + IV (12 Byte) + Chiffrat mit Tag. Dateien von Version 1.4 und älter beginnen
 * mit der IV-Länge (12) und gehören zum alten Schlüssel; sie bleiben lesbar, bis [SecureFiles] sie umgeschlüsselt hat.
 */
object Vault {
    enum class Tier(val id: Byte) { PROTECTED(1), RECEIVE(2) }

    private const val TAG = "Vault"
    private const val KEYSTORE = "AndroidKeyStore"
    private const val LEGACY_ALIAS = "conversa_vault_v1"
    private const val KEK_ALIAS = "conversa_kek_v2"
    private const val RECEIVE_ALIAS = "conversa_receive_v2"
    private const val DEK_FILE = "dek.bin"
    private val MAGIC = byteArrayOf('C'.code.toByte(), 'V'.code.toByte())
    private const val IV_LEN = 12

    private lateinit var appCtx: Context
    @Volatile private var dekCache: ByteArray? = null

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
    }

    private fun keyStore() = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    /** Gesperrt mit sicherer Displaysperre (PIN, Muster, Passwort). Ohne sichere Sperre nie gesperrt. */
    fun isLocked(): Boolean = appCtx.getSystemService(KeyguardManager::class.java).isDeviceLocked

    private fun mayCacheDek(): Boolean =
        appCtx.getSystemService(PowerManager::class.java).isInteractive && !isLocked()

    /** Beim Ausschalten des Bildschirms: Datenschlüssel aus dem Speicher entfernen. */
    fun onScreenOff() {
        dekCache?.fill(0)
        dekCache = null
    }

    // ------------------------------------------------------------------ Keystore-Schlüssel

    private fun generate(alias: String, unlockedOnly: Boolean, strongBox: Boolean): SecretKey {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .apply {
                if (unlockedOnly) setUnlockedDeviceRequired(true)
                if (strongBox) setIsStrongBoxBacked(true)
            }
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()
    }

    @Synchronized
    private fun receiveKey(): SecretKey =
        (keyStore().getKey(RECEIVE_ALIAS, null) as? SecretKey) ?: generate(RECEIVE_ALIAS, unlockedOnly = false, strongBox = false)

    /** KEK: zuerst StrongBox, sonst TEE. Ohne Entsperrpflicht nur, falls das Gerät sie gar nicht unterstützt. */
    private fun newKek(): SecretKey {
        for ((unlocked, strong) in listOf(true to true, true to false, false to false)) {
            try {
                return generate(KEK_ALIAS, unlocked, strong)
            } catch (e: Exception) {
                AppLog.i(TAG, "KEK (entsperrt=$unlocked, StrongBox=$strong) nicht möglich: ${e.javaClass.simpleName}")
            }
        }
        throw IOException("Kein Keystore-Schlüssel möglich")
    }

    private fun dekFile() = AtomicFile(File(File(appCtx.filesDir, "vault").apply { mkdirs() }, DEK_FILE))

    /** Liefert den Datenschlüssel; legt KEK und DEK beim ersten Mal an. */
    @Synchronized
    private fun dek(): ByteArray {
        dekCache?.let { return it }
        val file = dekFile()
        val kek = keyStore().getKey(KEK_ALIAS, null) as? SecretKey
        val dek: ByteArray = try {
            if (kek != null && file.baseFile.exists()) {
                val blob = file.readFully()
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.DECRYPT_MODE, kek, GCMParameterSpec(128, blob, 0, IV_LEN))
                c.doFinal(blob, IV_LEN, blob.size - IV_LEN)
            } else {
                // Noch nichts verschlüsselt (bzw. Schlüssel unvollständig angelegt): neu erzeugen.
                if (isLocked()) throw VaultLockedException()
                val fresh = randomBytes(32)
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.ENCRYPT_MODE, kek ?: newKek())
                val out = file.startWrite()
                try {
                    out.write(c.iv + c.doFinal(fresh))
                    file.finishWrite(out)
                } catch (e: Exception) {
                    file.failWrite(out)
                    throw e
                }
                fresh
            }
        } catch (e: VaultLockedException) {
            throw e
        } catch (e: Exception) {
            if (isLocked()) throw VaultLockedException()
            if (e is android.security.keystore.KeyPermanentlyInvalidatedException || e is javax.crypto.AEADBadTagException) {
                // Endgültig unbrauchbar (z. B. Keystore zurückgesetzt): Die geschützten Daten sind verloren und
                // werden wie beschädigte Dateien behandelt (neue Anmeldung, Verlauf kommt von den Relays).
                AppLog.w(TAG, "Datenschlüssel unbrauchbar, wird neu angelegt: ${e.javaClass.simpleName}")
                try { keyStore().deleteEntry(KEK_ALIAS) } catch (_: Exception) {}
                file.delete()
            }
            throw e
        }
        if (mayCacheDek()) dekCache = dek
        return dek
    }

    // ------------------------------------------------------------------ Ver- und Entschlüsseln

    fun encrypt(plain: ByteArray, tier: Tier): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        when (tier) {
            Tier.PROTECTED -> c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(dek(), "AES"), GCMParameterSpec(128, randomBytes(IV_LEN)))
            Tier.RECEIVE -> c.init(Cipher.ENCRYPT_MODE, receiveKey())
        }
        val iv = c.iv
        check(iv.size == IV_LEN)
        return MAGIC + byteArrayOf(tier.id) + iv + c.doFinal(plain)
    }

    /** Datei im alten Format (bis 1.4), verschlüsselt mit dem alten Schlüssel ohne Entsperrpflicht. */
    fun isLegacy(blob: ByteArray): Boolean = blob.isNotEmpty() && blob[0].toInt() == IV_LEN

    fun tierOf(blob: ByteArray): Tier? =
        if (blob.size > 3 && blob[0] == MAGIC[0] && blob[1] == MAGIC[1]) Tier.entries.firstOrNull { it.id == blob[2] } else null

    fun decrypt(blob: ByteArray): ByteArray {
        if (isLegacy(blob)) {
            val key = keyStore().getKey(LEGACY_ALIAS, null) as? SecretKey ?: throw IOException("Alter Schlüssel fehlt")
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob, 1, IV_LEN))
            return c.doFinal(blob, 1 + IV_LEN, blob.size - 1 - IV_LEN)
        }
        val tier = tierOf(blob) ?: throw IOException("Unbekanntes Format")
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        val spec = GCMParameterSpec(128, blob, 3, IV_LEN)
        when (tier) {
            Tier.PROTECTED -> c.init(Cipher.DECRYPT_MODE, SecretKeySpec(dek(), "AES"), spec)
            Tier.RECEIVE -> c.init(Cipher.DECRYPT_MODE, receiveKey(), spec)
        }
        return c.doFinal(blob, 3 + IV_LEN, blob.size - 3 - IV_LEN)
    }

    /** Nach vollständiger Umschlüsselung: alten Schlüssel entfernen. */
    fun deleteLegacyKey() {
        try {
            keyStore().deleteEntry(LEGACY_ALIAS)
        } catch (_: Exception) {
        }
    }

    fun hasLegacyKey(): Boolean = try { keyStore().containsAlias(LEGACY_ALIAS) } catch (_: Exception) { false }

    /** Abmelden: alle Schlüssel und den verpackten Datenschlüssel löschen. */
    @Synchronized
    fun deleteKeys() {
        onScreenOff()
        dekFile().delete()
        try {
            val ks = keyStore()
            listOf(LEGACY_ALIAS, KEK_ALIAS, RECEIVE_ALIAS).forEach { ks.deleteEntry(it) }
        } catch (_: Exception) {
        }
    }
}
