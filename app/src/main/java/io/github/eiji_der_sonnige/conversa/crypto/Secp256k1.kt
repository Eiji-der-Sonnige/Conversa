package io.github.eiji_der_sonnige.conversa.crypto

import fr.acinq.secp256k1.Secp256k1 as Native

/**
 * secp256k1 mit BIP-340 Schnorr-Signaturen (Nostr-kompatibel) und ECDH.
 *
 * Rechnet mit libsecp256k1 (Bitcoin Core) über ACINQ secp256k1-kmp (JNI). Alles, was den privaten Schlüssel
 * berührt (Schlüsselerzeugung, Signatur, ECDH), läuft dort konstantzeitig. Vorher BigInteger-Arithmetik aus
 * Bouncy Castle, die Timing-Seitenkanäle zulässt (SECURITY_REPORT N2).
 */
object Secp256k1 {
    private val lib: Native by lazy { Native.get() }

    fun isValidPrivKey(key: ByteArray): Boolean =
        key.size == 32 && runCatching { lib.secKeyVerify(key) }.getOrDefault(false)

    fun generatePrivKey(): ByteArray {
        while (true) {
            val k = randomBytes(32)
            if (isValidPrivKey(k)) return k
        }
    }

    fun pubKeyXOnly(priv: ByteArray): ByteArray {
        require(isValidPrivKey(priv))
        // 65 Byte unkomprimiert: 0x04 || x || y
        return lib.pubkeyCreate(priv).copyOfRange(1, 33)
    }

    fun sign(msg: ByteArray, priv: ByteArray, aux: ByteArray = randomBytes(32)): ByteArray {
        require(msg.size == 32 && aux.size == 32 && isValidPrivKey(priv))
        return lib.signSchnorr(msg, priv, aux)
    }

    fun verify(sig: ByteArray, msg: ByteArray, pubX: ByteArray): Boolean {
        if (sig.size != 64 || msg.size != 32 || pubX.size != 32) return false
        // Ungültige Punkte oder Werte außerhalb des Felds: libsecp256k1 meldet Fehler, hier einfach "ungültig".
        return runCatching { lib.verifySchnorr(sig, msg, pubX) }.getOrDefault(false)
    }

    /** ECDH: x-Koordinate von priv * pub (unhashed, wie von NIP-44 gefordert). */
    fun ecdhX(priv: ByteArray, pubX: ByteArray): ByteArray {
        require(pubX.size == 32) { "Ungültiger öffentlicher Schlüssel" }
        require(isValidPrivKey(priv)) { "Ungültiger privater Schlüssel" }
        // x-only-Schlüssel nach BIP-340 stehen für den Punkt mit geradem y (0x02 || x).
        return try {
            lib.ecdhRaw(priv, byteArrayOf(0x02) + pubX)
        } catch (e: Exception) {
            throw IllegalArgumentException("Ungültiger öffentlicher Schlüssel", e)
        }
    }

    /** Alias für BIP-340 Schnorr Signatur (Nostr-kompatibel). */
    fun schnorrSign(msg: ByteArray, priv: ByteArray, aux: ByteArray = randomBytes(32)): ByteArray =
        sign(msg, priv, aux)

    /** Alias für BIP-340 Schnorr Verifikation (Nostr-kompatibel). */
    fun schnorrVerify(pubX: ByteArray, sig: ByteArray, msg: ByteArray): Boolean =
        verify(sig, msg, pubX)
}
