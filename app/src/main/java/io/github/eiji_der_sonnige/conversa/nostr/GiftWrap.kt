package io.github.eiji_der_sonnige.conversa.nostr

import io.github.eiji_der_sonnige.conversa.crypto.DoubleRatchet
import io.github.eiji_der_sonnige.conversa.crypto.LocalPreKeys
import io.github.eiji_der_sonnige.conversa.crypto.Nip44
import io.github.eiji_der_sonnige.conversa.crypto.Secp256k1
import io.github.eiji_der_sonnige.conversa.crypto.hexToBytes
import io.github.eiji_der_sonnige.conversa.crypto.secureRandom
import io.github.eiji_der_sonnige.conversa.crypto.toHex
import java.nio.charset.StandardCharsets
import java.util.Base64
import org.json.JSONObject

/**
 * Private Nachrichten nach NIP-17 / NIP-59 ("Gift Wrap"):
 *  rumor (unsigniert, echter Inhalt) -> seal (vom Absender signiert, verschlüsselt)
 *  -> gift wrap (mit Einmal-Schlüssel signiert, verschlüsselt).
 * Relays sehen weder Absender, Inhalt noch genauen Zeitpunkt – nur den Empfänger-Schlüssel.
 *
 * H2 (Forward Secrecy, optional): Besteht eine Double-Ratchet-Session, wird der Rumor im Seal statt mit dem
 * statischen NIP-44-Schlüssel mit dem Ratchet verschlüsselt (Seal-Inhalt: JSON mit "v": 2). Der äußere Gift Wrap
 * nutzt weiterhin NIP-44 mit einem Einmal-Schlüssel.
 */
object GiftWrap {
    const val KIND_SEAL = 13
    const val KIND_CHAT = 14
    const val KIND_FILE = 15
    const val KIND_WRAP = 1059
    const val KIND_SIGNAL = 25050
    /** Löschung (Semantik wie NIP-09, aber verschlüsselt im Gift Wrap): Tags ["e", <Nachrichten-ID>]. */
    const val KIND_DELETE = 5
    /** Conversa-eigene Lesebestätigung: Tags ["e", <Nachrichten-ID>], Inhalt "read". */
    const val KIND_RECEIPT = 25051
    /**
     * Conversa-eigene Steuernachricht für Forward Secrecy (nur über Double Ratchet gesendet):
     * Inhalt [FS_OFF] = Absender hat Forward Secrecy ausgeschaltet, Session verwerfen;
     * [FS_RESET] = Absender hat seinen Ratchet-State verloren und startet mit dieser Nachricht eine neue Session.
     */
    const val KIND_FS = 25052
    /** Kontoumzug (H1): Tags "moved" = neue ID, "sig" = Signatur des neuen Schlüssels (siehe AccountMove). */
    const val KIND_MOVED = 25074
    const val FS_OFF = "off"
    const val FS_RESET = "reset"

    private fun randomPast(): Long = Event.now() - secureRandom.nextInt(2 * 24 * 3600)

    /**
     * Ablaufzeit (NIP-40) frühestens nach [minSeconds], zufällig um bis zu [spreadSeconds] später.
     * So lässt sich aus der Ablaufzeit nicht der genaue Sendezeitpunkt zurückrechnen (Sicherheitsfund M3).
     */
    fun fuzzyExpiration(minSeconds: Long, spreadSeconds: Int): Long =
        Event.now() + minSeconds + secureRandom.nextInt(spreadSeconds + 1)

    fun rumor(senderPub: String, kind: Int, tags: List<List<String>>, content: String): Event =
        Event.unsigned(senderPub, kind, tags, content)

    // ------------------------------------------------------------------ Verpacken

    /**
     * Verpackt einen Rumor als Gift Wrap.
     * Mit [ratchetState]: Seal per Double Ratchet (H2), der State wird dabei weitergeschaltet und muss vom
     * Aufrufer gespeichert werden. Ohne: NIP-44 mit statischem Schlüssel (Legacy, Multi-Device-tauglich).
     */
    fun wrap(
        rumor: Event,
        senderPriv: ByteArray,
        recipientPub: String,
        expiration: Long? = null,
        ratchetState: DoubleRatchet.RatchetState? = null,
    ): Event {
        val recipient = recipientPub.hexToBytes()
        val rumorJson = rumor.toJson().toString()
        val sealContent = if (ratchetState != null) {
            val identityKey = Secp256k1.pubKeyXOnly(senderPriv)
            val encrypted = DoubleRatchet.encrypt(ratchetState, rumorJson.toByteArray(StandardCharsets.UTF_8), identityKey)
            JSONObject().apply {
                put("v", DoubleRatchet.SEAL_VERSION_DRATCHET)
                // Base64 statt Hex: Das Seal muss samt Rumor in die 64 KiB von NIP-44 passen.
                put("data", Base64.getEncoder().encodeToString(encrypted.toByteArray()))
                put("senderId", identityKey.toHex())
                // X3DH-Header (Ephemeral Key + OTK-ID) nur als Initiator, solange noch keine Antwort kam – wie bei
                // Signal, falls die erste Nachricht verloren geht. DoubleRatchet setzt ihn beim ersten Empfang auf Null.
                val x3dhPub = ratchetState.x3dhEphemeralPubKey
                if (x3dhPub.size == 32 && !x3dhPub.all { it == 0.toByte() }) {
                    put("x3dhEphemeralPub", x3dhPub.toHex())
                    ratchetState.usedOneTimePreKeyId.takeIf { it >= 0 }?.let { put("preKeyId", it) }
                    ratchetState.usedSignedPreKeyId.takeIf { it >= 0 }?.let { put("spkId", it) }
                }
            }.toString()
        } else {
            Nip44.encrypt(rumorJson, Nip44.conversationKey(senderPriv, recipient))
        }

        val seal = Event.sign(senderPriv, KIND_SEAL, emptyList(), sealContent, randomPast())

        val ephemeral = Secp256k1.generatePrivKey()
        val tags = mutableListOf(listOf("p", recipientPub))
        expiration?.let { tags.add(listOf("expiration", it.toString())) }
        return Event.sign(
            ephemeral, KIND_WRAP, tags,
            Nip44.encrypt(seal.toJson().toString(), Nip44.conversationKey(ephemeral, recipient)),
            randomPast()
        )
    }

    // ------------------------------------------------------------------ Entpacken (Bausteine)

    /** Äußere Schicht öffnen: liefert das signaturgeprüfte Seal (dessen pubkey ist der Absender) oder null. */
    fun openSeal(wrap: Event, myPriv: ByteArray): Event? = try {
        if (wrap.kind != KIND_WRAP) null
        else {
            val sealJson = Nip44.decrypt(wrap.content, Nip44.conversationKey(myPriv, wrap.pubkey.hexToBytes()))
            Event.fromJson(JSONObject(sealJson)).takeIf { it.kind == KIND_SEAL && it.verify() }
        }
    } catch (e: Exception) {
        null
    }

    /** Inhalt eines Double-Ratchet-Seals (v2). */
    class DrSeal(
        val encrypted: DoubleRatchet.EncryptedMessage,
        /** X3DH Ephemeral Key des Initiators – nur, solange er noch keine Antwort erhalten hat. */
        val x3dhEphemeralPub: ByteArray?,
        /** Vom Initiator gewählter One-Time PreKey (nur zusammen mit [x3dhEphemeralPub]). */
        val preKeyId: Int?,
        /** Signed PreKey, mit dem der Initiator begonnen hat (nach einer Rotation ggf. der vorherige). */
        val signedPreKeyId: Int? = null,
    )

    /** Liefert den Double-Ratchet-Inhalt des Seals oder null, wenn es ein Legacy-Seal (NIP-44) ist. */
    fun parseDrSeal(seal: Event): DrSeal? {
        if (!seal.content.startsWith("{")) return null
        return try {
            val o = JSONObject(seal.content)
            if (o.optInt("v", DoubleRatchet.SEAL_VERSION_NIP44) != DoubleRatchet.SEAL_VERSION_DRATCHET) return null
            // Identity Key muss der signierende Schlüssel des Seals sein (Schutz vor Identitätsfälschung).
            if (o.optString("senderId") != seal.pubkey) return null
            val encrypted = DoubleRatchet.EncryptedMessage.fromByteArray(Base64.getDecoder().decode(o.getString("data")))
            val x3dh = o.optString("x3dhEphemeralPub").takeIf { HEX64.matches(it) }?.hexToBytes()
            DrSeal(
                encrypted, x3dh,
                preKeyId = if (x3dh != null && o.has("preKeyId")) o.getInt("preKeyId") else null,
                signedPreKeyId = if (x3dh != null && o.has("spkId")) o.getInt("spkId") else null,
            )
        } catch (e: Exception) {
            null
        }
    }

    private fun parseRumor(plain: String, seal: Event): Event? = try {
        Event.fromJson(JSONObject(plain)).takeIf { it.pubkey == seal.pubkey && it.hasValidId() }
    } catch (e: Exception) {
        null
    }

    /** Legacy-Seal (NIP-44, statischer Schlüssel) öffnen. */
    fun openLegacy(seal: Event, myPriv: ByteArray): Event? = try {
        parseRumor(Nip44.decrypt(seal.content, Nip44.conversationKey(myPriv, seal.pubkey.hexToBytes())), seal)
    } catch (e: Exception) {
        null
    }

    /**
     * Double-Ratchet-Seal mit bestehender Session öffnen. Transaktional: [state] wird nur verändert, wenn
     * Entschlüsselung und Rumor-Prüfung gelingen.
     */
    fun openDr(seal: Event, dr: DrSeal, state: DoubleRatchet.RatchetState): Event? {
        val work = state.deepCopy()
        val plain = try { DoubleRatchet.decrypt(work, dr.encrypted) } catch (e: Exception) { return null }
        val rumor = parseRumor(String(plain, StandardCharsets.UTF_8), seal) ?: return null
        state.restoreFrom(work)
        return rumor
    }

    /** Ergebnis eines X3DH-Responder-Starts: Nachricht + neue Session (Aufrufer entscheidet über Übernahme). */
    class DrInit(val rumor: Event, val state: DoubleRatchet.RatchetState, val usedPreKeyId: Int?)

    /**
     * Neue Session als Responder (X3DH) aus einem Seal mit X3DH-Header starten und die Nachricht entschlüsseln.
     * Nennt der Initiator einen One-Time PreKey, den wir nicht (mehr) haben – verbraucht oder unbekannt –, wird
     * abgelehnt: So lassen sich alte Initialisierungsnachrichten nicht erneut einspielen.
     */
    fun openDrInit(seal: Event, dr: DrSeal, identityPriv: ByteArray, localPreKeys: LocalPreKeys): DrInit? {
        val ephemeral = dr.x3dhEphemeralPub ?: return null
        val otkPriv = dr.preKeyId?.let { localPreKeys.oneTimePreKeysPriv[it] ?: return null }
        // Unbekannter (z. B. längst rotierter) Signed PreKey: ablehnen statt mit falschem Schlüssel zu rechnen.
        val spkPriv = localPreKeys.signedPreKeyFor(dr.signedPreKeyId) ?: return null
        return try {
            val state = DoubleRatchet.initializeSessionResponder(
                myIdentityPriv = identityPriv,
                mySignedPreKeyPriv = spkPriv,
                myOneTimePreKeyPriv = otkPriv,
                theirIdentityKey = seal.pubkey.hexToBytes(),
                theirEphemeralKey = ephemeral,
            ).apply { usedOneTimePreKeyId = dr.preKeyId ?: -1 }
            val rumor = openDr(seal, dr, state) ?: return null
            DrInit(rumor, state, dr.preKeyId)
        } catch (e: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------ Entpacken (komplett)

    /** Ergebnis vom Entpacken eines Gift Wraps. */
    data class Unwrapped(
        val rumor: Event,
        val sender: String,
        /** Session nach dem Entpacken (bestehende, weitergeschaltete oder neu per X3DH gestartete). */
        val ratchetState: DoubleRatchet.RatchetState? = null,
        /** Bei neuer Session: verbrauchter One-Time PreKey. */
        val usedPreKeyId: Int? = null,
        /** true, wenn die Nachricht eine neue Session (X3DH) gestartet hat. */
        val newSession: Boolean = false,
    )

    /**
     * Entpackt einen Gift Wrap (Legacy oder Double Ratchet). Für eine neue Session als Responder werden
     * [identityPriv] und [localPreKeys] benötigt. Der Messenger nutzt die Bausteine oben direkt, um zu
     * entscheiden, welche Session gilt.
     */
    fun unwrap(
        wrap: Event,
        myPriv: ByteArray,
        ratchetState: DoubleRatchet.RatchetState? = null,
        identityPriv: ByteArray? = null,
        localPreKeys: LocalPreKeys? = null,
    ): Unwrapped? {
        val seal = openSeal(wrap, myPriv) ?: return null
        val dr = parseDrSeal(seal) ?: return openLegacy(seal, myPriv)?.let { Unwrapped(it, seal.pubkey) }
        ratchetState?.let { st -> openDr(seal, dr, st)?.let { return Unwrapped(it, seal.pubkey, st) } }
        if (identityPriv == null || localPreKeys == null) return null
        val init = openDrInit(seal, dr, identityPriv, localPreKeys) ?: return null
        return Unwrapped(init.rumor, seal.pubkey, init.state, init.usedPreKeyId, newSession = true)
    }

    private val HEX64 = Regex("^[0-9a-f]{64}$")
}
