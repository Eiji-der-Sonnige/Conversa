package io.github.eiji_der_sonnige.conversa

import io.github.eiji_der_sonnige.conversa.crypto.KdfVersion
import io.github.eiji_der_sonnige.conversa.crypto.KeyDerivation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class KeyDerivationTest {
    private val user = "Testnutzer"
    private val pw = "Kanu-Fahrt-7-Wald"

    /** Bestehende Konten dürfen sich nie ändern: Referenzwert mit dem Code von 1.3.0 berechnet. */
    @Test
    fun v1IsUnchanged() {
        assertEquals(
            "617098a9995e1573e3efc95b8cdf73486c28324f763cd5f7f95ab959db440468",
            KeyDerivation.derive(user, pw.toCharArray(), KdfVersion.V1).pubHex
        )
    }

    @Test
    fun v2GivesDifferentIdentityAndIsDeterministic() {
        val a = KeyDerivation.derive(user, pw.toCharArray(), KdfVersion.V2).pubHex
        assertNotEquals(KeyDerivation.derive(user, pw.toCharArray(), KdfVersion.V1).pubHex, a)
        assertEquals(a, KeyDerivation.derive(" testNUTZER ", pw.toCharArray(), KdfVersion.V2).pubHex)
    }

    private fun problem(p: String, u: String = "anna_k") = KeyDerivation.passwordProblem(p.toCharArray(), u)

    @Test
    fun weakPasswordsAreRejected() {
        assertEquals(R.string.pw_min_length, problem("Kurz1!"))
        assertEquals(R.string.pw_classes, problem("nurkleinbuchstaben"))
        assertEquals(R.string.pw_common, problem("Sommer2026!!"))
        assertEquals(R.string.pw_common, problem("P@ssw0rt2026!"))
        assertEquals(R.string.pw_pattern, problem("Qwertz!!x9Yb"))
        assertEquals(R.string.pw_pattern, problem("Abcd1234#xyZ"))
        assertEquals(R.string.pw_pattern, problem("Aaaaa#77bKmq"))
        assertEquals(R.string.pw_contains_username, problem("Anna_K!2026xz", "anna_k"))
    }

    @Test
    fun strongPasswordsAreAccepted() {
        assertNull(problem("Kanu-Fahrt-7-Wald"))
        assertNull(problem("vT9#mQ2!xLp4"))
        // Passphrase ab 20 Zeichen: 2 Zeichenklassen genügen
        assertNull(problem("pferd batterie heftklammer korrekt"))
    }

    /**
     * N1: Die Prüfung arbeitet jetzt ohne String. Sie muss genauso entscheiden wie die frühere Fassung (hier als
     * Referenz) – für zufällige Passwörter aus typischen Bausteinen.
     */
    @Test
    fun charArrayCheckMatchesStringVersion() {
        val parts = listOf("Sommer", "passwort", "P@ssw0rt", "anna_k", "qwertz", "abcd", "1234", "aaaa", "Kanu", "-",
            "!", "#", "7", "2026", "Wald", "x", "Y", "ä", "Ö", "ß", " ", "drache", "l0ve", "\$", "zz", "QQQQ")
        val rnd = Random(42)
        repeat(20_000) {
            val pw = buildString { repeat(rnd.nextInt(1, 7)) { append(parts[rnd.nextInt(parts.size)]) } }
            val user = listOf("anna_k", "", "Wald", "ab")[rnd.nextInt(4)]
            assertEquals(pw, referenceProblem(pw.toCharArray(), user), KeyDerivation.passwordProblem(pw.toCharArray(), user))
        }
    }

    private fun referenceProblem(pw: CharArray, username: String): Int? {
        val s = String(pw)
        if (pw.size < 12) return R.string.pw_min_length
        val classes = listOf(pw.any { it.isLowerCase() }, pw.any { it.isUpperCase() },
            pw.any { it.isDigit() }, pw.any { !it.isLetterOrDigit() }).count { it }
        if (classes < (if (pw.size >= 20) 2 else 3)) return R.string.pw_classes
        val lower = s.lowercase()
        val user = KeyDerivation.normalizeUsername(username)
        if (user.length >= 3 && lower.contains(user)) return R.string.pw_contains_username
        if (Regex("(.)\\1{3,}").containsMatchIn(lower)) return R.string.pw_pattern
        val seqs = listOf("abcdefghijklmnopqrstuvwxyz", "0123456789", "qwertzuiopü", "qwertyuiop", "asdfghjklöä",
            "yxcvbnm", "zxcvbnm", "1qaz2wsx").flatMap { listOf(it, it.reversed()) }
        if (seqs.any { seq -> (0..seq.length - 4).any { lower.contains(seq.substring(it, it + 4)) } }) return R.string.pw_pattern
        val leet = mapOf('0' to 'o', '1' to 'i', '3' to 'e', '4' to 'a', '5' to 's', '7' to 't', '@' to 'a', '$' to 's', '!' to 'i')
        val letters = lower.filter { it.isLetter() }
        val word = lower.dropWhile { !it.isLetter() }.dropLastWhile { !it.isLetter() }
            .map { leet[it] ?: it }.filter { it.isLetter() }.joinToString("")
        if (letters.length < 5 && word.length < 5 && pw.size < 16) return R.string.pw_pattern
        val common = listOf("passwort", "password", "sommer", "drache", "love", "anna", "qwertz", "test", "abc")
        val isCommon = { core: String -> common.any { core == it || (core.startsWith(it) && core.length - it.length <= 2) } }
        // Die Referenz kennt nur einen Teil der Wortliste: Nur wenn sie "häufig" sagt, muss die App das auch.
        if (isCommon(letters) || isCommon(word)) return R.string.pw_common
        return KeyDerivation.passwordProblem(pw, username).takeIf { it == R.string.pw_common }
    }
}
