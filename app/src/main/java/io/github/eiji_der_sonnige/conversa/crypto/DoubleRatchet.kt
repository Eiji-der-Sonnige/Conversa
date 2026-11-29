package io.github.eiji_der_sonnige.conversa.crypto

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Forward Secrecy (H2): X3DH-Schlüsselaustausch + Double Ratchet nach dem Signal-Protokoll, auf secp256k1.
 *
 * - Root Key: wird bei jedem Richtungswechsel per DH-Ratchet erneuert.
 * - Chain Keys: symmetrische Ratchets für Senden und Empfangen.
 * - Message Keys: je Nachricht neu abgeleitet und danach verworfen.
 *
 * Wer einen Message- oder Chain-Key erbeutet, kann frühere Nachrichten nicht entschlüsseln. Die Speicherung der
 * States übernimmt [io.github.eiji_der_sonnige.conversa.data.RatchetStore].
 */
object DoubleRatchet {

    /** Seal-Version: 1 = NIP-44 (Legacy), 2 = Double Ratchet. */
    const val SEAL_VERSION_NIP44 = 1
    const val SEAL_VERSION_DRATCHET = 2

    /** Höchstzahl übersprungener (noch nicht eingetroffener) Nachrichten, deren Schlüssel gespeichert werden. */
    private const val MAX_SKIP = 1000
    private const val KEY_LEN = 32 // AES-256
    private const val IV_LEN = 12
    private const val TAG_LEN = 16
    private const val STATE_VERSION = 5

    private val AD = "DoubleRatchet".toByteArray()
    private val ROOT_INFO = "root".toByteArray()
    private val CHAIN_INFO = "chain".toByteArray()
    private val MESSAGE_INFO = "message".toByteArray()
    private val X3DH_INFO = "x3dh".toByteArray()

    /** Abgeleitete Schlüssel für eine einzelne Nachricht. */
    class MessageKeys(val aesKey: ByteArray, val iv: ByteArray, val macKey: ByteArray)

    // ==================== KDFs ====================

    private fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, len: Int): ByteArray {
        val gen = HKDFBytesGenerator(SHA256Digest())
        gen.init(HKDFParameters(ikm, salt, info))
        return ByteArray(len).also { gen.generateBytes(it, 0, len) }
    }

    /** (Root Key, DH-Ergebnis) -> (neuer Root Key, Chain Key) */
    private fun kdfRoot(rootKey: ByteArray, dhOutput: ByteArray): Pair<ByteArray, ByteArray> {
        val out = hkdf(rootKey, dhOutput, ROOT_INFO, 64)
        return out.copyOfRange(0, 32) to out.copyOfRange(32, 64)
    }

    /** Chain Key -> (nächster Chain Key, Message Keys) */
    private fun chainStep(chainKey: ByteArray): Pair<ByteArray, MessageKeys> {
        val out = hkdf(chainKey, ByteArray(0), CHAIN_INFO, 64)
        val messageKey = out.copyOfRange(32, 64)
        val m = hkdf(messageKey, ByteArray(0), MESSAGE_INFO, KEY_LEN + IV_LEN)
        val keys = MessageKeys(m.copyOfRange(0, KEY_LEN), m.copyOfRange(KEY_LEN, KEY_LEN + IV_LEN), hmac(messageKey, AD))
        return out.copyOfRange(0, 32) to keys
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data)
        }

    // ==================== X3DH ====================

    /** SK = HKDF(ikm = DH1||DH2||DH3[||DH4], salt = 32 Null-Bytes, info = "x3dh") – wie in der X3DH-Spec. */
    private fun x3dhKdf(dhConcat: ByteArray): ByteArray = hkdf(dhConcat, ByteArray(32), X3DH_INFO, 32)

    // ==================== State ====================

    class RatchetState(
        var rootKey: ByteArray = ByteArray(32),
        var sendingChainKey: ByteArray = ByteArray(32),
        var sendingChainIndex: Int = 0,
        /** Länge der vorherigen Sending Chain (Header-Feld "pn"). */
        var previousSendingChainLength: Int = 0,
        /** Null-Bytes, solange (als Initiator) noch nichts empfangen wurde. */
        var receivingChainKey: ByteArray = ByteArray(32),
        var receivingChainIndex: Int = 0,
        var myRatchetPriv: ByteArray = ByteArray(32),
        var theirRatchetPub: ByteArray = ByteArray(32),
        /**
         * Initiator: eigener X3DH Ephemeral Key, geht im X3DH-Header mit, bis die Gegenseite antwortet
         * (danach Null-Bytes).
         */
        var x3dhEphemeralPubKey: ByteArray = ByteArray(32),
        /** Initiator: gewählter One-Time PreKey der Gegenseite. Responder: verbrauchter eigener (-1 = keiner). */
        var usedOneTimePreKeyId: Int = -1,
        /** Initiator: ID des Signed PreKeys der Gegenseite, mit dem X3DH lief (-1 = unbekannt). */
        var usedSignedPreKeyId: Int = -1,
        /** Schlüssel übersprungener Nachrichten: (Ratchet-Pubkey hex, Nachrichtennummer) -> Keys. */
        var skippedMessageKeys: MutableMap<Pair<String, Int>, MessageKeys> = LinkedHashMap(),
    ) {
        /** Tiefe Kopie (eigene Map), damit [decrypt] transaktional arbeiten kann. */
        fun deepCopy() = RatchetState(
            rootKey, sendingChainKey, sendingChainIndex, previousSendingChainLength, receivingChainKey,
            receivingChainIndex, myRatchetPriv, theirRatchetPub, x3dhEphemeralPubKey, usedOneTimePreKeyId,
            usedSignedPreKeyId, LinkedHashMap(skippedMessageKeys),
        )

        /** Übernimmt alle Felder aus [other] (Commit nach erfolgreicher Entschlüsselung). */
        fun restoreFrom(other: RatchetState) {
            rootKey = other.rootKey
            sendingChainKey = other.sendingChainKey
            sendingChainIndex = other.sendingChainIndex
            previousSendingChainLength = other.previousSendingChainLength
            receivingChainKey = other.receivingChainKey
            receivingChainIndex = other.receivingChainIndex
            myRatchetPriv = other.myRatchetPriv
            theirRatchetPub = other.theirRatchetPub
            x3dhEphemeralPubKey = other.x3dhEphemeralPubKey
            usedOneTimePreKeyId = other.usedOneTimePreKeyId
            usedSignedPreKeyId = other.usedSignedPreKeyId
            skippedMessageKeys = other.skippedMessageKeys
        }

        /** Hat dieses Gerät die Session begonnen und noch keine Antwort erhalten? */
        val hasPendingInit: Boolean get() = !x3dhEphemeralPubKey.all { it == 0.toByte() }

        /** Format v5: Version, dann längenpräfixierte Felder in fester Reihenfolge. */
        fun toByteArray(): ByteArray {
            val buf = ByteArrayOutputStream()
            fun int(i: Int) = buf.write(intToBytes(i))
            fun bytes(b: ByteArray) { int(b.size); buf.write(b) }
            int(STATE_VERSION)
            bytes(rootKey)
            bytes(sendingChainKey)
            int(sendingChainIndex)
            int(previousSendingChainLength)
            bytes(receivingChainKey)
            int(receivingChainIndex)
            bytes(myRatchetPriv)
            bytes(theirRatchetPub)
            bytes(x3dhEphemeralPubKey)
            int(usedOneTimePreKeyId)
            int(usedSignedPreKeyId)
            int(skippedMessageKeys.size)
            skippedMessageKeys.forEach { (key, mk) ->
                bytes(key.first.hexToBytes())
                int(key.second)
                bytes(mk.aesKey)
                bytes(mk.iv)
                bytes(mk.macKey)
            }
            return buf.toByteArray()
        }

        companion object {
            /** @throws IOException bei unbekannter Version oder beschädigten Daten. */
            fun fromByteArray(data: ByteArray): RatchetState {
                val input = ByteArrayInputStream(data)
                fun int(): Int {
                    val b = input.readNBytes(4)
                    if (b.size != 4) throw IOException("Ratchet-State abgeschnitten")
                    return bytesToInt(b, 0)
                }
                fun bytes(): ByteArray {
                    val len = int()
                    if (len !in 0..64) throw IOException("Ratchet-State beschädigt")
                    return input.readNBytes(len).also { if (it.size != len) throw IOException("Ratchet-State abgeschnitten") }
                }
                val version = int()
                if (version != STATE_VERSION) throw IOException("Unbekannte Ratchet-State-Version $version")
                val state = RatchetState(
                    rootKey = bytes(),
                    sendingChainKey = bytes(),
                    sendingChainIndex = int(),
                    previousSendingChainLength = int(),
                    receivingChainKey = bytes(),
                    receivingChainIndex = int(),
                    myRatchetPriv = bytes(),
                    theirRatchetPub = bytes(),
                    x3dhEphemeralPubKey = bytes(),
                    usedOneTimePreKeyId = int(),
                    usedSignedPreKeyId = int(),
                )
                repeat(int()) {
                    val pub = bytes().toHex()
                    val idx = int()
                    state.skippedMessageKeys[pub to idx] = MessageKeys(bytes(), bytes(), bytes())
                }
                return state
            }
        }
    }

    // ==================== Nachrichtenformat ====================

    data class MessageHeader(
        /** Aktueller Ratchet-Pubkey des Absenders (x-only, 32 Byte). */
        val dhPub: ByteArray,
        /** Länge der vorherigen Sending Chain des Absenders. */
        val pn: Int,
        /** Nummer der Nachricht in der aktuellen Sending Chain. */
        val n: Int,
    ) {
        fun toByteArray(): ByteArray = dhPub + intToBytes(pn) + intToBytes(n)

        companion object {
            const val LEN = 32 + 4 + 4

            fun fromByteArray(data: ByteArray): MessageHeader {
                require(data.size == LEN)
                return MessageHeader(data.copyOfRange(0, 32), bytesToInt(data, 32), bytesToInt(data, 36))
            }
        }
    }

    /**
     * Verschlüsselte Nachricht. Der MAC deckt Header, Chiffrat und den Identity Key des Absenders ab.
     * Format: header(40) | senderIdKeyLen(4) | senderIdKey | ciphertext (AES-GCM inkl. Tag) | mac(32)
     */
    data class EncryptedMessage(
        val header: MessageHeader,
        val ciphertext: ByteArray,
        val mac: ByteArray,
        val senderIdentityKey: ByteArray? = null,
    ) {
        fun toByteArray(): ByteArray {
            val id = senderIdentityKey ?: byteArrayOf()
            return header.toByteArray() + intToBytes(id.size) + id + ciphertext + mac
        }

        companion object {
            private const val MAC_LEN = 32

            fun fromByteArray(data: ByteArray): EncryptedMessage {
                val h = MessageHeader.LEN
                require(data.size >= h + 4 + TAG_LEN + MAC_LEN) { "Nachricht zu kurz" }
                val idLen = bytesToInt(data, h)
                require(idLen == 0 || idLen == 32) { "Ungültige senderIdKey-Länge: $idLen" }
                val ctStart = h + 4 + idLen
                val ctEnd = data.size - MAC_LEN
                require(ctEnd - ctStart >= TAG_LEN) { "Chiffrat zu kurz" }
                return EncryptedMessage(
                    header = MessageHeader.fromByteArray(data.copyOfRange(0, h)),
                    ciphertext = data.copyOfRange(ctStart, ctEnd),
                    mac = data.copyOfRange(ctEnd, data.size),
                    senderIdentityKey = if (idLen == 0) null else data.copyOfRange(h + 4, ctStart),
                )
            }
        }
    }

    // ==================== Session-Aufbau ====================

    /**
     * Neue Session als Initiator (X3DH) mit dem Bundle der Gegenseite. Wählt zufällig einen One-Time PreKey
     * (alle Initiatoren sehen dasselbe Bundle; nähme jeder den ersten, wäre er nach dem ersten Kontakt verbraucht).
     * @return (State, eigener X3DH Ephemeral Private Key, gewählte OTK-ID oder -1)
     */
    fun initializeSession(myIdentityPriv: ByteArray, theirBundle: PreKeyBundle): Triple<RatchetState, ByteArray, Int> {
        require(Secp256k1.schnorrVerify(theirBundle.identityKey, theirBundle.signedPreKeySig, theirBundle.signedPreKey)) {
            "Signed PreKey Signatur ungültig"
        }
        require(theirBundle.oneTimePreKeys.size == theirBundle.preKeyIds.size) { "PreKey Bundle inkonsistent" }
        val ephemeralPriv = Secp256k1.generatePrivKey()
        val otkIndex = if (theirBundle.preKeyIds.isEmpty()) -1 else secureRandom.nextInt(theirBundle.preKeyIds.size)

        val dh1 = Secp256k1.ecdhX(myIdentityPriv, theirBundle.signedPreKey)
        val dh2 = Secp256k1.ecdhX(ephemeralPriv, theirBundle.identityKey)
        val dh3 = Secp256k1.ecdhX(ephemeralPriv, theirBundle.signedPreKey)
        val dh4 = if (otkIndex < 0) ByteArray(0) else Secp256k1.ecdhX(ephemeralPriv, theirBundle.oneTimePreKeys[otkIndex])
        val (rootKey, sendingChainKey) = kdfRoot(x3dhKdf(dh1 + dh2 + dh3 + dh4), ByteArray(0))

        val otkId = if (otkIndex < 0) -1 else theirBundle.preKeyIds[otkIndex]
        val state = RatchetState(
            rootKey = rootKey,
            sendingChainKey = sendingChainKey,
            myRatchetPriv = ephemeralPriv,
            theirRatchetPub = theirBundle.signedPreKey,
            x3dhEphemeralPubKey = Secp256k1.pubKeyXOnly(ephemeralPriv),
            usedOneTimePreKeyId = otkId,
            usedSignedPreKeyId = theirBundle.signedPreKeyId,
        )
        return Triple(state, ephemeralPriv, otkId)
    }

    /**
     * Neue Session als Responder (X3DH) aus dem X3DH-Header des Initiators. Danach folgt sofort der erste
     * DH-Ratchet-Schritt (Signal-Spec): (RK, CKs) = KDF_RK(RK, DH(eigener neuer Ratchet-Key, Ephemeral Key)).
     * Der Initiator leitet beim Empfang der Antwort über [ratchetDH] denselben Chain Key ab.
     */
    fun initializeSessionResponder(
        myIdentityPriv: ByteArray,
        mySignedPreKeyPriv: ByteArray,
        myOneTimePreKeyPriv: ByteArray?,
        theirIdentityKey: ByteArray,
        theirEphemeralKey: ByteArray,
    ): RatchetState {
        val dh1 = Secp256k1.ecdhX(mySignedPreKeyPriv, theirIdentityKey)
        val dh2 = Secp256k1.ecdhX(myIdentityPriv, theirEphemeralKey)
        val dh3 = Secp256k1.ecdhX(mySignedPreKeyPriv, theirEphemeralKey)
        val dh4 = myOneTimePreKeyPriv?.let { Secp256k1.ecdhX(it, theirEphemeralKey) } ?: ByteArray(0)
        val (x3dhRoot, receivingChainKey) = kdfRoot(x3dhKdf(dh1 + dh2 + dh3 + dh4), ByteArray(0))

        val myRatchetPriv = Secp256k1.generatePrivKey()
        val (rootKey, sendingChainKey) = kdfRoot(x3dhRoot, Secp256k1.ecdhX(myRatchetPriv, theirEphemeralKey))
        return RatchetState(
            rootKey = rootKey,
            sendingChainKey = sendingChainKey,
            receivingChainKey = receivingChainKey,
            myRatchetPriv = myRatchetPriv,
            theirRatchetPub = theirEphemeralKey,
        )
    }

    /** DH-Ratchet-Schritt beim ersten Empfang mit neuem Ratchet-Pubkey der Gegenseite. */
    private fun ratchetDH(state: RatchetState, theirNewRatchetPub: ByteArray) {
        val (rk1, receivingChainKey) = kdfRoot(state.rootKey, Secp256k1.ecdhX(state.myRatchetPriv, theirNewRatchetPub))
        val myNewRatchetPriv = Secp256k1.generatePrivKey()
        val (rk2, sendingChainKey) = kdfRoot(rk1, Secp256k1.ecdhX(myNewRatchetPriv, theirNewRatchetPub))

        state.previousSendingChainLength = state.sendingChainIndex
        // Die Gegenseite hat geantwortet: X3DH-Header nicht mehr mitsenden.
        state.x3dhEphemeralPubKey = ByteArray(32)
        state.rootKey = rk2
        state.myRatchetPriv = myNewRatchetPriv
        state.theirRatchetPub = theirNewRatchetPub
        state.receivingChainKey = receivingChainKey
        state.receivingChainIndex = 0
        state.sendingChainKey = sendingChainKey
        state.sendingChainIndex = 0
    }

    // ==================== Ver- und Entschlüsseln ====================

    /** Verschlüsselt und schaltet die Sending Chain weiter. [senderIdentityKey] wird vom MAC mit abgedeckt. */
    fun encrypt(state: RatchetState, plaintext: ByteArray, senderIdentityKey: ByteArray? = null): EncryptedMessage {
        val (nextChainKey, keys) = chainStep(state.sendingChainKey)
        val header = MessageHeader(
            dhPub = Secp256k1.pubKeyXOnly(state.myRatchetPriv),
            pn = state.previousSendingChainLength,
            n = state.sendingChainIndex,
        )
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keys.aesKey, "AES"), GCMParameterSpec(TAG_LEN * 8, keys.iv))
        val ct = cipher.doFinal(plaintext)
        val mac = hmac(keys.macKey, header.toByteArray() + ct + (senderIdentityKey ?: ByteArray(0)))

        state.sendingChainKey = nextChainKey
        state.sendingChainIndex++
        return EncryptedMessage(header, ct, mac, senderIdentityKey)
    }

    /**
     * Entschlüsselt (inkl. DH-Ratchet und Nachrichten außer der Reihe). Transaktional: Der State wird nur bei
     * gültigem MAC und erfolgreicher Entschlüsselung übernommen, manipulierte Nachrichten beschädigen ihn nicht.
     */
    fun decrypt(state: RatchetState, encrypted: EncryptedMessage): ByteArray {
        val work = state.deepCopy()
        val plaintext = decryptInPlace(work, encrypted)
        state.restoreFrom(work)
        return plaintext
    }

    private fun decryptInPlace(state: RatchetState, encrypted: EncryptedMessage): ByteArray {
        val header = encrypted.header
        require(header.n >= 0 && header.pn >= 0) { "Ungültiger Header" }

        // 1. Nachricht, die zuvor übersprungen wurde?
        state.skippedMessageKeys.remove(header.dhPub.toHex() to header.n)?.let { return open(it, encrypted) }

        // 2. Neuer Ratchet-Pubkey: Rest der alten Chain (bis pn) sichern, dann DH-Ratchet.
        if (!MessageDigest.isEqual(header.dhPub, state.theirRatchetPub)) {
            if (!state.receivingChainKey.all { it == 0.toByte() }) skipMessageKeys(state, header.pn)
            ratchetDH(state, header.dhPub)
        }

        // 3. Bis zur Nachrichtennummer überspringen, dann diese Nachricht.
        skipMessageKeys(state, header.n)
        val (nextChainKey, keys) = chainStep(state.receivingChainKey)
        state.receivingChainKey = nextChainKey
        state.receivingChainIndex++
        return open(keys, encrypted)
    }

    /** Leitet Message Keys bis (exklusive) [until] in der aktuellen Receiving Chain ab und speichert sie. */
    private fun skipMessageKeys(state: RatchetState, until: Int) {
        if (until - state.receivingChainIndex > MAX_SKIP) {
            throw SecurityException("Zu viele übersprungene Nachrichten (max. $MAX_SKIP)")
        }
        val pubHex = state.theirRatchetPub.toHex()
        while (state.receivingChainIndex < until) {
            val (nextChainKey, keys) = chainStep(state.receivingChainKey)
            state.skippedMessageKeys[pubHex to state.receivingChainIndex] = keys
            state.receivingChainKey = nextChainKey
            state.receivingChainIndex++
        }
        // Gesamtzahl gespeicherter Keys begrenzen (älteste zuerst verwerfen).
        val it = state.skippedMessageKeys.keys.iterator()
        while (state.skippedMessageKeys.size > MAX_SKIP && it.hasNext()) { it.next(); it.remove() }
    }

    private fun open(keys: MessageKeys, encrypted: EncryptedMessage): ByteArray {
        val macInput = encrypted.header.toByteArray() + encrypted.ciphertext + (encrypted.senderIdentityKey ?: ByteArray(0))
        require(MessageDigest.isEqual(hmac(keys.macKey, macInput), encrypted.mac)) { "MAC ungültig – Nachricht manipuliert" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keys.aesKey, "AES"), GCMParameterSpec(TAG_LEN * 8, keys.iv))
        return cipher.doFinal(encrypted.ciphertext)
    }

    private fun bytesToInt(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 24) or ((data[offset + 1].toInt() and 0xFF) shl 16) or
            ((data[offset + 2].toInt() and 0xFF) shl 8) or (data[offset + 3].toInt() and 0xFF)

    private fun intToBytes(i: Int): ByteArray =
        byteArrayOf((i shr 24).toByte(), (i shr 16).toByte(), (i shr 8).toByte(), i.toByte())
}
