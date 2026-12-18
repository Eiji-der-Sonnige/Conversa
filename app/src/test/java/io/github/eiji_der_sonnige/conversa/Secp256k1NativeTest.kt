package io.github.eiji_der_sonnige.conversa

import io.github.eiji_der_sonnige.conversa.crypto.Secp256k1
import io.github.eiji_der_sonnige.conversa.crypto.randomBytes
import io.github.eiji_der_sonnige.conversa.crypto.sha256
import org.bouncycastle.crypto.ec.CustomNamedCurves
import org.bouncycastle.math.ec.ECAlgorithms
import org.bouncycastle.math.ec.ECPoint
import org.bouncycastle.util.BigIntegers
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

/**
 * N2: Die native libsecp256k1 muss bitgenau dieselben Ergebnisse liefern wie die frühere Bouncy-Castle-Fassung
 * (sonst ändern sich Identitäten, Signaturen oder NIP-44-Schlüssel). Die alte Fassung steht hier als Referenz.
 */
class Secp256k1NativeTest {
    private object Ref {
        private val params = CustomNamedCurves.getByName("secp256k1")
        private val curve = params.curve
        private val G: ECPoint = params.g
        val N: BigInteger = params.n
        val P: BigInteger = curve.field.characteristic

        private fun to32(v: BigInteger) = BigIntegers.asUnsignedByteArray(32, v)
        private fun th(tag: String, vararg m: ByteArray): ByteArray {
            val t = sha256(tag.toByteArray())
            return sha256(t, t, *m)
        }
        fun liftX(x: ByteArray): ECPoint? = try {
            if (BigInteger(1, x) >= P) null else curve.decodePoint(byteArrayOf(2) + x).normalize()
        } catch (e: Exception) { null }
        private fun even(p: ECPoint) = !p.affineYCoord.toBigInteger().testBit(0)

        fun pub(priv: ByteArray) = G.multiply(BigInteger(1, priv)).normalize().affineXCoord.encoded
        fun sign(msg: ByteArray, priv: ByteArray, aux: ByteArray): ByteArray {
            val d0 = BigInteger(1, priv)
            val p = G.multiply(d0).normalize()
            val d = if (even(p)) d0 else N.subtract(d0)
            val px = p.affineXCoord.encoded
            val a = th("BIP0340/aux", aux)
            val t = ByteArray(32) { (to32(d)[it].toInt() xor a[it].toInt()).toByte() }
            val k0 = BigInteger(1, th("BIP0340/nonce", t, px, msg)).mod(N)
            val r = G.multiply(k0).normalize()
            val k = if (even(r)) k0 else N.subtract(k0)
            val rx = r.affineXCoord.encoded
            val e = BigInteger(1, th("BIP0340/challenge", rx, px, msg)).mod(N)
            return rx + to32(k.add(e.multiply(d)).mod(N))
        }
        fun verify(sig: ByteArray, msg: ByteArray, pubX: ByteArray): Boolean {
            val pub = liftX(pubX) ?: return false
            val r = BigInteger(1, sig.copyOfRange(0, 32))
            val s = BigInteger(1, sig.copyOfRange(32, 64))
            if (r >= P || s >= N) return false
            val e = BigInteger(1, th("BIP0340/challenge", sig.copyOfRange(0, 32), pubX, msg)).mod(N)
            val rp = ECAlgorithms.sumOfTwoMultiplies(G, s, pub, N.subtract(e)).normalize()
            if (rp.isInfinity || !even(rp)) return false
            return rp.affineXCoord.toBigInteger() == r
        }
        fun ecdh(priv: ByteArray, pubX: ByteArray) =
            liftX(pubX)!!.multiply(BigInteger(1, priv)).normalize().affineXCoord.encoded
    }

    @Test
    fun matchesReferenceOnRandomKeys() {
        repeat(200) {
            val a = Secp256k1.generatePrivKey()
            val b = Secp256k1.generatePrivKey()
            val pubA = Secp256k1.pubKeyXOnly(a)
            val pubB = Secp256k1.pubKeyXOnly(b)
            assertArrayEquals(Ref.pub(a), pubA)
            val msg = randomBytes(32)
            val aux = randomBytes(32)
            val sig = Secp256k1.sign(msg, a, aux)
            assertArrayEquals(Ref.sign(msg, a, aux), sig)
            assertTrue(Secp256k1.verify(sig, msg, pubA))
            assertTrue(Ref.verify(sig, msg, pubA))
            assertFalse(Secp256k1.verify(sig, msg, pubB))
            val ab = Secp256k1.ecdhX(a, pubB)
            assertArrayEquals(Ref.ecdh(a, pubB), ab)
            assertArrayEquals(ab, Secp256k1.ecdhX(b, pubA))
        }
    }

    @Test
    fun invalidInputs() {
        val priv = Secp256k1.generatePrivKey()
        val msg = randomBytes(32)
        val sig = Secp256k1.sign(msg, priv)
        val pub = Secp256k1.pubKeyXOnly(priv)
        // Keine gültigen privaten Schlüssel: 0, n, falsche Länge
        assertFalse(Secp256k1.isValidPrivKey(ByteArray(32)))
        assertFalse(Secp256k1.isValidPrivKey(BigIntegers.asUnsignedByteArray(32, Ref.N)))
        assertFalse(Secp256k1.isValidPrivKey(ByteArray(31) { 1 }))
        assertTrue(Secp256k1.isValidPrivKey(BigIntegers.asUnsignedByteArray(32, Ref.N.subtract(BigInteger.ONE))))
        // x ohne Punkt auf der Kurve, x >= p, Länge falsch
        var notOnCurve = randomBytes(32)
        while (Ref.liftX(notOnCurve) != null) notOnCurve = randomBytes(32)
        assertFalse(Secp256k1.verify(sig, msg, notOnCurve))
        assertFalse(Secp256k1.verify(sig, msg, ByteArray(32) { 0xff.toByte() }))
        assertFalse(Secp256k1.verify(sig, msg, pub.copyOf(31)))
        assertFalse(Secp256k1.verify(sig.copyOf(63), msg, pub))
        // r >= p bzw. s >= n
        val badR = ByteArray(32) { 0xff.toByte() } + sig.copyOfRange(32, 64)
        val badS = sig.copyOfRange(0, 32) + BigIntegers.asUnsignedByteArray(32, Ref.N)
        assertFalse(Secp256k1.verify(badR, msg, pub))
        assertFalse(Secp256k1.verify(badS, msg, pub))
        assertEquals(
            IllegalArgumentException::class.java,
            runCatching { Secp256k1.ecdhX(priv, notOnCurve) }.exceptionOrNull()?.javaClass,
        )
    }
}
