package io.github.eiji_der_sonnige.conversa.crypto

/**
 * Kontoumzug auf eine neue ID (H1 für Bestandskonten): Die Meldung an Kontakte trägt eine Signatur des neuen
 * Schlüssels über alten und neuen öffentlichen Schlüssel. Die Zustimmung des alten Schlüssels steckt im Seal der
 * Nachricht (signiert, Autor = Absender). Zusammen belegen beide, dass dieselbe Person beide Schlüssel besitzt.
 */
object AccountMove {
    private val HEX64 = Regex("^[0-9a-f]{64}$")

    private fun digest(oldPub: String, newPub: String): ByteArray =
        sha256("conversa-move:$oldPub:$newPub".toByteArray())

    fun sign(newPriv: ByteArray, oldPub: String): String =
        Secp256k1.sign(digest(oldPub, Secp256k1.pubKeyXOnly(newPriv).toHex()), newPriv).toHex()

    fun verify(oldPub: String, newPub: String, sigHex: String): Boolean {
        if (!HEX64.matches(oldPub) || !HEX64.matches(newPub) || oldPub == newPub) return false
        if (!Regex("^[0-9a-f]{128}$").matches(sigHex)) return false
        return Secp256k1.verify(sigHex.hexToBytes(), digest(oldPub, newPub), newPub.hexToBytes())
    }
}
