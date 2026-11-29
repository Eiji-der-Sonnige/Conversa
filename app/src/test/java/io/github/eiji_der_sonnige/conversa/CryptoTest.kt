package io.github.eiji_der_sonnige.conversa

import io.github.eiji_der_sonnige.conversa.crypto.Bech32
import io.github.eiji_der_sonnige.conversa.crypto.DoubleRatchet
import io.github.eiji_der_sonnige.conversa.crypto.LocalPreKeys
import io.github.eiji_der_sonnige.conversa.crypto.Nip44
import io.github.eiji_der_sonnige.conversa.crypto.Npub
import io.github.eiji_der_sonnige.conversa.crypto.PreKeyBundle
import io.github.eiji_der_sonnige.conversa.crypto.Secp256k1
import io.github.eiji_der_sonnige.conversa.crypto.Totp
import io.github.eiji_der_sonnige.conversa.crypto.hexToBytes
import io.github.eiji_der_sonnige.conversa.crypto.toHex
import io.github.eiji_der_sonnige.conversa.nostr.Event
import io.github.eiji_der_sonnige.conversa.nostr.GiftWrap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CryptoTest {
    private fun key(n: Int) = ByteArray(32).also { it[31] = n.toByte() }

    @Test
    fun bip340_vector0() {
        val priv = key(3)
        assertEquals(
            "f9308a019258c31049344f85f89d5229b531c845836f99b08601f113bce036f9",
            Secp256k1.pubKeyXOnly(priv).toHex()
        )
        val sig = Secp256k1.sign(ByteArray(32), priv, ByteArray(32))
        assertEquals(
            "e907831f80848d1069a5371b402410364bdf1c5f8307b0084c55f1ce2dca821525f66a4a85ea8b71e482a74f382d2ce5ebeee8fdb2172f477df4900d310536c0",
            sig.toHex()
        )
        assertTrue(Secp256k1.verify(sig, ByteArray(32), Secp256k1.pubKeyXOnly(priv)))
        sig[5] = (sig[5] + 1).toByte()
        assertFalse(Secp256k1.verify(sig, ByteArray(32), Secp256k1.pubKeyXOnly(priv)))
    }

    @Test
    fun nip44_vectors() {
        val ck = Nip44.conversationKey(key(1), Secp256k1.pubKeyXOnly(key(2)))
        assertEquals("c41c775356fd92eadc63ff5a0dc1da211b268cbea22316767095b2871ea1412d", ck.toHex())
        val payload = Nip44.encrypt("a", ck, key(1))
        assertEquals(
            // Version 0x02 + Nonce (31x 0x00, 0x01) + Chiffretext + MAC
            "Ag" + "A".repeat(41) + "Bee0G5VSK0/9YypIObAtDKfYEAjD35uVkHyB0F4DwrcNaCXlCWZKaArsGrY6M9wnuTMxWfp1RTN9Xga8no+kF5Vsb",
            payload
        )
        assertEquals("a", Nip44.decrypt(payload, ck))
        assertEquals(32, Nip44.calcPaddedLen(16))
        assertEquals(64, Nip44.calcPaddedLen(33))
        assertEquals(320, Nip44.calcPaddedLen(257))
    }

    @Test
    fun totp_rfc6238() {
        val secret = Totp.base32Encode("12345678901234567890".toByteArray())
        assertEquals("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", secret)
        assertEquals("287082", Totp.code(secret, 59_000L))
        assertEquals("081804", Totp.code(secret, 1111111109_000L))
    }

    @Test
    fun npub_roundtrip() {
        val pub = Secp256k1.pubKeyXOnly(key(7)).toHex()
        val npub = Npub.encode(pub)
        assertTrue(npub.startsWith("npub1"))
        assertEquals(pub, Npub.parse(npub))
        assertEquals(pub, Bech32.decode(npub).second.toHex())
    }

    @Test
    fun giftwrap_roundtrip() {
        val alice = key(11)
        val bob = key(12)
        val bobPub = Secp256k1.pubKeyXOnly(bob).toHex()
        val alicePub = Secp256k1.pubKeyXOnly(alice).toHex()
        val rumor = GiftWrap.rumor(alicePub, GiftWrap.KIND_CHAT, listOf(listOf("p", bobPub)), "Hallo \"Bob\" / ünïcödé\n")
        // Legacy NIP-44 path (ohne senderIdentityKey für Abwärtskompatibilität)
        val wrap = GiftWrap.wrap(rumor, alice, bobPub)
        assertTrue(wrap.verify())
        assertFalse(wrap.pubkey == alicePub) // Absender verborgen
        val parsed = Event.fromJson(org.json.JSONObject(wrap.toJson().toString()))
        val u = GiftWrap.unwrap(parsed, bob)
        assertNotNull(u)
        assertEquals(alicePub, u!!.sender)
        assertEquals(rumor.content, u.rumor.content)
        // Dritte können nicht entschlüsseln
        assertEquals(null, GiftWrap.unwrap(parsed, key(13)))
        assertEquals(bobPub, "${bobPub}".hexToBytes().toHex())
    }

    @Test
    fun expiringWrapHasRandomPastTimestamp() {
        // M3: Auch Bestätigungen/Signale (mit Ablaufzeit) tragen einen zufälligen Zeitstempel der letzten zwei Tage.
        val alice = key(11)
        val bobPub = Secp256k1.pubKeyXOnly(key(12)).toHex()
        val rumor = GiftWrap.rumor(Secp256k1.pubKeyXOnly(alice).toHex(), GiftWrap.KIND_RECEIPT, listOf(listOf("p", bobPub)), "read")
        repeat(20) {
            val now = Event.now()
            val exp = GiftWrap.fuzzyExpiration(120, 180)
            assertTrue(exp in now + 120..now + 301)
            // Legacy NIP-44 path (ohne senderIdentityKey für Abwärtskompatibilität)
            val wrap = GiftWrap.wrap(rumor, alice, bobPub, expiration = exp)
            assertTrue(wrap.createdAt in now - 2 * 24 * 3600..now)
            assertEquals(listOf(exp.toString()), wrap.tagValues("expiration"))
        }
    }

    @Test
    fun doubleRatchetRoundtripAndSignatureVerification() {
        // Alice and Bob keypairs
        val alicePriv = key(21)
        val bobPriv = key(22)
        val alicePubHex = Secp256k1.pubKeyXOnly(alicePriv).toHex()
        val bobPubHex = Secp256k1.pubKeyXOnly(bobPriv).toHex()

        // Bob generates local prekeys
        val bobLocalPreKeys = io.github.eiji_der_sonnige.conversa.crypto.KeyDerivation.generateLocalPreKeys(10)

        // Bob creates prekey bundle for publication
        val bobBundle = io.github.eiji_der_sonnige.conversa.crypto.KeyDerivation.generatePreKeyBundle(
            identityPriv = bobPriv,
            localPreKeys = bobLocalPreKeys
        )

        // Tamper signature -> should fail verification
        val badSig = bobBundle.signedPreKeySig.clone() as ByteArray
        badSig[0] = (badSig[0] + 1).toByte()
        assertFalse(
            Secp256k1.schnorrVerify(
                bobBundle.identityKey,
                badSig,
                bobBundle.signedPreKey
            )
        )

        // 2. Alice startet als Initiator eine Session mit Bobs Bundle
        val (aliceState, _, usedOtkId) = DoubleRatchet.initializeSession(alicePriv, bobBundle)
        assertTrue(usedOtkId in bobLocalPreKeys.oneTimePreKeysPriv.keys)

        // 3. Erste Nachricht (mit X3DH-Header)
        val rumor = GiftWrap.rumor(alicePubHex, GiftWrap.KIND_CHAT, listOf(listOf("p", bobPubHex)), "Hello Double Ratchet!")
        val wrap = GiftWrap.wrap(rumor, alicePriv, bobPubHex, ratchetState = aliceState)
        assertTrue(wrap.verify())
        // Weder Klartext noch privater Schlüssel im Seal
        val seal = GiftWrap.openSeal(wrap, bobPriv)!!
        assertFalse(seal.content.contains("Hello"))
        assertFalse(seal.content.contains(alicePriv.toHex()))
        assertEquals(usedOtkId, GiftWrap.parseDrSeal(seal)!!.preKeyId)
        // Dritte können nicht öffnen
        assertNull(GiftWrap.unwrap(wrap, key(23), identityPriv = key(23), localPreKeys = bobLocalPreKeys))

        // 4. Bob startet die Session als Responder
        val unwrapped = GiftWrap.unwrap(wrap, bobPriv, identityPriv = bobPriv, localPreKeys = bobLocalPreKeys)
        assertNotNull(unwrapped)
        assertEquals(alicePubHex, unwrapped!!.sender)
        assertEquals(rumor.content, unwrapped.rumor.content)
        assertTrue(unwrapped.newSession)
        assertEquals(usedOtkId, unwrapped.usedPreKeyId)

        // Erneut eingespielte Init-Nachricht nach Verbrauch des One-Time PreKeys: abgelehnt
        val consumed = io.github.eiji_der_sonnige.conversa.crypto.KeyDerivation.consumeOneTimePreKey(bobLocalPreKeys, usedOtkId)
        assertNull(GiftWrap.unwrap(wrap, bobPriv, identityPriv = bobPriv, localPreKeys = consumed))

        // 5. Bob antwortet (ohne X3DH-Header)
        val bobState = unwrapped.ratchetState!!
        val bobRumor = GiftWrap.rumor(bobPubHex, GiftWrap.KIND_CHAT, listOf(listOf("p", alicePubHex)), "Hi Alice, received loud and clear!")
        val bobWrap = GiftWrap.wrap(bobRumor, bobPriv, alicePubHex, ratchetState = bobState)
        assertNull(GiftWrap.parseDrSeal(GiftWrap.openSeal(bobWrap, alicePriv)!!)!!.x3dhEphemeralPub)

        val aliceUnwrapped = GiftWrap.unwrap(bobWrap, alicePriv, ratchetState = aliceState)
        assertNotNull(aliceUnwrapped)
        assertEquals(bobPubHex, aliceUnwrapped!!.sender)
        assertEquals(bobRumor.content, aliceUnwrapped.rumor.content)
        assertFalse(aliceUnwrapped.newSession)
        // Nach Bobs Antwort sendet Alice keinen X3DH-Header mehr
        assertTrue(aliceState.x3dhEphemeralPubKey.all { it == 0.toByte() })
        val next = GiftWrap.wrap(rumor, alicePriv, bobPubHex, ratchetState = aliceState)
        assertNull(GiftWrap.parseDrSeal(GiftWrap.openSeal(next, bobPriv)!!)!!.x3dhEphemeralPub)
    }

    @Test
    fun signedPreKeyRotationKeepsPreviousKeyValid() {
        val kd = io.github.eiji_der_sonnige.conversa.crypto.KeyDerivation
        val alicePriv = key(41)
        val bobPriv = key(42)
        val bobPub = Secp256k1.pubKeyXOnly(bobPriv).toHex()
        val keys0 = kd.generateLocalPreKeys(5)
        val oldBundle = kd.generatePreKeyBundle(bobPriv, keys0)
        fun initWith(bundle: io.github.eiji_der_sonnige.conversa.crypto.PreKeyBundle) =
            GiftWrap.wrap(GiftWrap.rumor(Secp256k1.pubKeyXOnly(alicePriv).toHex(), GiftWrap.KIND_CHAT,
                listOf(listOf("p", bobPub)), "hi"), alicePriv, bobPub,
                ratchetState = DoubleRatchet.initializeSession(alicePriv, bundle).first)
        val oldInit = initWith(oldBundle)

        // Eine Rotation: Init mit dem alten Bundle kommt noch an, mit dem neuen ebenfalls
        val keys1 = kd.rotateSignedPreKey(keys0)
        assertNotNull(GiftWrap.unwrap(oldInit, bobPriv, identityPriv = bobPriv, localPreKeys = keys1))
        assertNotNull(GiftWrap.unwrap(initWith(kd.generatePreKeyBundle(bobPriv, keys1)), bobPriv,
            identityPriv = bobPriv, localPreKeys = keys1))

        // Zweite Rotation: der ursprüngliche Signed PreKey ist gelöscht -> abgelehnt
        val keys2 = kd.rotateSignedPreKey(keys1)
        assertNull(GiftWrap.unwrap(oldInit, bobPriv, identityPriv = bobPriv, localPreKeys = keys2))

        // Persistenz der Rotationsdaten
        val restored = io.github.eiji_der_sonnige.conversa.crypto.LocalPreKeys.fromJson(keys1.toJson())
        assertEquals(keys1.previousSignedPreKeyId, restored.previousSignedPreKeyId)
        assertTrue(keys1.previousSignedPreKeyPriv!!.contentEquals(restored.previousSignedPreKeyPriv))
        assertEquals(keys1.signedPreKeyCreatedAt, restored.signedPreKeyCreatedAt)
    }

    @Test
    fun doubleRatchetLargeRumorFitsNip44() {
        // Größter erlaubter Rumor (Messenger.MAX_RUMOR_BYTES = 40 000) muss als Ratchet-Seal in NIP-44 passen.
        val (alice, _) = drPair()
        val alicePriv = key(31)
        val bobPub = Secp256k1.pubKeyXOnly(key(32)).toHex()
        val big = GiftWrap.rumor(Secp256k1.pubKeyXOnly(alicePriv).toHex(), GiftWrap.KIND_CHAT,
            listOf(listOf("p", bobPub)), "x".repeat(39_500))
        assertTrue(big.toJson().toString().length in 39_600..40_000)
        assertTrue(GiftWrap.wrap(big, alicePriv, bobPub, ratchetState = alice).verify())
    }

    // ==================== Double Ratchet: Protokoll-Tests ====================

    /** Alice (Initiator) und Bob (Responder) mit frischer X3DH-Session. */
    private fun drPair(): Pair<DoubleRatchet.RatchetState, DoubleRatchet.RatchetState> {
        val alicePriv = key(31)
        val bobPriv = key(32)
        val bobLocal = io.github.eiji_der_sonnige.conversa.crypto.KeyDerivation.generateLocalPreKeys(5)
        val bobBundle = io.github.eiji_der_sonnige.conversa.crypto.KeyDerivation.generatePreKeyBundle(
            identityPriv = bobPriv, localPreKeys = bobLocal
        )
        val (alice, ephPriv, otkId) = DoubleRatchet.initializeSession(alicePriv, bobBundle)
        val bob = DoubleRatchet.initializeSessionResponder(
            myIdentityPriv = bobPriv,
            mySignedPreKeyPriv = bobLocal.signedPreKeyPriv,
            myOneTimePreKeyPriv = bobLocal.oneTimePreKeysPriv[otkId],
            theirIdentityKey = Secp256k1.pubKeyXOnly(alicePriv),
            theirEphemeralKey = Secp256k1.pubKeyXOnly(ephPriv),
        )
        return alice to bob
    }

    private fun DoubleRatchet.RatchetState.send(text: String) = DoubleRatchet.encrypt(this, text.toByteArray())
    private fun DoubleRatchet.RatchetState.recv(m: DoubleRatchet.EncryptedMessage) = String(DoubleRatchet.decrypt(this, m))

    private inline fun assertFails(block: () -> Unit) {
        val failed = try { block(); false } catch (e: Exception) { true }
        assertTrue("Exception erwartet", failed)
    }

    @Test
    fun doubleRatchetPingPongManyRounds() {
        val (alice, bob) = drPair()
        val initialAliceRatchetPub = Secp256k1.pubKeyXOnly(alice.myRatchetPriv)
        assertEquals("a0", bob.recv(alice.send("a0")))
        repeat(5) { round ->
            val fromBob = (0..round % 3).map { bob.send("b$round-$it") }
            fromBob.forEachIndexed { i, m -> assertEquals("b$round-$i", alice.recv(m)) }
            val fromAlice = (0..(round + 1) % 3).map { alice.send("a$round-$it") }
            fromAlice.forEachIndexed { i, m -> assertEquals("a$round-$i", bob.recv(m)) }
        }
        // Jeder Richtungswechsel erzeugt einen neuen Ratchet-Key
        assertFalse(initialAliceRatchetPub.contentEquals(bob.theirRatchetPub))
        assertTrue(Secp256k1.pubKeyXOnly(alice.myRatchetPriv).contentEquals(bob.theirRatchetPub))
    }

    @Test
    fun doubleRatchetOutOfOrderWithinAndAcrossChains() {
        val (alice, bob) = drPair()
        // Innerhalb einer Chain: 2, 0, 1
        val m = (0..2).map { alice.send("m$it") }
        assertEquals("m2", bob.recv(m[2]))
        assertEquals("m0", bob.recv(m[0]))
        assertEquals("m1", bob.recv(m[1]))

        // Über Chains hinweg: x1 kommt erst nach dem DH-Ratchet an (nutzt pn)
        val x0 = alice.send("x0")
        val x1 = alice.send("x1")
        assertEquals("x0", bob.recv(x0))
        assertEquals("b0", alice.recv(bob.send("b0")))
        val y0 = alice.send("y0")
        assertEquals(5, y0.header.pn) // m0..m2, x0, x1
        assertEquals("y0", bob.recv(y0))
        assertEquals("x1", bob.recv(x1))
        assertTrue(bob.skippedMessageKeys.isEmpty())
    }

    @Test
    fun doubleRatchetRejectsTamperingAndReplayWithoutCorruptingState() {
        val (alice, bob) = drPair()
        val m0 = alice.send("hallo")
        // MAC manipuliert
        val badMac = m0.mac.clone().also { it[0] = (it[0] + 1).toByte() }
        assertFails { bob.recv(m0.copy(mac = badMac)) }
        // Fremder Ratchet-Key im Header -> würde DH-Ratchet auslösen, MAC passt nicht
        val fakeDh = Secp256k1.pubKeyXOnly(Secp256k1.generatePrivKey())
        assertFails { bob.recv(m0.copy(header = m0.header.copy(dhPub = fakeDh))) }
        // State intakt: Originalnachricht geht weiterhin
        assertEquals("hallo", bob.recv(m0))
        // Replay derselben Nachricht wird abgelehnt
        assertFails { bob.recv(m0) }
        assertEquals("weiter", bob.recv(alice.send("weiter")))
    }

    @Test
    fun doubleRatchetMaxSkipEnforced() {
        val (alice, bob) = drPair()
        val far = alice.deepCopy().apply { sendingChainIndex = 5000 }.send("zu weit")
        val before = bob.toByteArray()
        try {
            bob.recv(far)
            throw AssertionError("SecurityException erwartet")
        } catch (e: SecurityException) { /* erwartet */ }
        assertTrue(before.contentEquals(bob.toByteArray()))
        assertEquals("ok", bob.recv(alice.send("ok")))
    }

    @Test
    fun doubleRatchetStateSerializationRoundtrip() {
        var (alice, bob) = drPair()
        val a0 = alice.send("a0")
        val a1 = alice.send("a1")
        assertEquals("a1", bob.recv(a1)) // a0 liegt als skipped key vor
        assertEquals("b0", alice.recv(bob.send("b0")))

        alice = DoubleRatchet.RatchetState.fromByteArray(alice.toByteArray())
        bob = DoubleRatchet.RatchetState.fromByteArray(bob.toByteArray())
        assertEquals(1, bob.skippedMessageKeys.size)
        assertEquals(alice.previousSendingChainLength, 2)

        assertEquals("a0", bob.recv(a0))
        assertEquals("a2", bob.recv(alice.send("a2")))
        assertEquals("b1", alice.recv(bob.send("b1")))
    }
}

