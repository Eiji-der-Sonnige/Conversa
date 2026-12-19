package io.github.eiji_der_sonnige.conversa

import io.github.eiji_der_sonnige.conversa.crypto.AccountMove
import io.github.eiji_der_sonnige.conversa.crypto.Identity
import io.github.eiji_der_sonnige.conversa.crypto.KdfVersion
import io.github.eiji_der_sonnige.conversa.crypto.Secp256k1
import io.github.eiji_der_sonnige.conversa.crypto.toHex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** H1 für Bestandskonten: Kontoumzug auf eine neue ID. */
class AccountMoveTest {
    private val oldKey = Secp256k1.generatePrivKey()
    private val newKey = Secp256k1.generatePrivKey()
    private val oldPub = Secp256k1.pubKeyXOnly(oldKey).toHex()
    private val newPub = Secp256k1.pubKeyXOnly(newKey).toHex()

    @Test
    fun signatureBindsOldAndNewId() {
        val sig = AccountMove.sign(newKey, oldPub)
        assertTrue(AccountMove.verify(oldPub, newPub, sig))
        // Andere alte ID, andere neue ID, fremder Schlüssel oder manipulierte Signatur: ungültig.
        val other = Secp256k1.pubKeyXOnly(Secp256k1.generatePrivKey()).toHex()
        assertFalse(AccountMove.verify(other, newPub, sig))
        assertFalse(AccountMove.verify(oldPub, other, sig))
        assertFalse(AccountMove.verify(oldPub, newPub, AccountMove.sign(Secp256k1.generatePrivKey(), oldPub)))
        assertFalse(AccountMove.verify(oldPub, newPub, sig.replaceRange(0, 2, if (sig.startsWith("00")) "01" else "00")))
        assertFalse(AccountMove.verify(oldPub, oldPub, sig))
        assertFalse(AccountMove.verify(oldPub, newPub, "zz"))
    }

    @Test
    fun identityKeepsPreviousKeys() {
        val moved = Identity(newKey, "anna", KdfVersion.V2, listOf(oldKey))
        assertEquals(setOf(newPub, oldPub), moved.allPubs)
        assertEquals(oldPub, moved.originalPub)
        assertSame(oldKey, moved.keyFor(oldPub))
        assertSame(newKey, moved.keyFor(newPub))
        assertNull(moved.keyFor("00".repeat(32)))
        assertEquals(oldPub, moved.original().pubHex)
        val plain = Identity(oldKey.copyOf(), "anna")
        assertSame(plain, plain.original())
        assertEquals(plain.pubHex, plain.originalPub)
        moved.wipe()
        assertArrayEquals(ByteArray(32), oldKey)
        assertArrayEquals(ByteArray(32), newKey)
    }
}
