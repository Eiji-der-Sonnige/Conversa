package io.github.eiji_der_sonnige.conversa.crypto

import io.github.eiji_der_sonnige.conversa.R
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.util.Strings
import org.json.JSONArray
import org.json.JSONObject

/**
 * Anonyme Identität: Der private Schlüssel wird ausschließlich aus Benutzername + Passwort
 * abgeleitet (Argon2id, speicherhart). Es gibt keinen Server, keine E-Mail, keine Telefonnummer.
 * Gleiche Zugangsdaten auf einem neuen Gerät = gleiche Identität.
 */
class Identity(
    val privKey: ByteArray,
    val username: String,
    /** Verfahren, mit dem der Schlüssel abgeleitet wurde; null = unbekannt (Sitzung von vor 1.5). */
    val kdf: KdfVersion? = null,
    /**
     * Frühere Schlüssel nach einem Kontoumzug (H1), neueste zuerst. Mit ihnen kommen Nachrichten von Kontakten an,
     * die den Umzug noch nicht übernommen haben; Gruppen laufen weiter über den ursprünglichen Schlüssel.
     */
    val previousKeys: List<ByteArray> = emptyList(),
) {
    val pubHex: String = Secp256k1.pubKeyXOnly(privKey).toHex()
    val npub: String get() = Npub.encode(pubHex)
    val previousPubs: List<String> = previousKeys.map { Secp256k1.pubKeyXOnly(it).toHex() }

    /** Alle eigenen öffentlichen Schlüssel (aktuell und frühere). */
    val allPubs: Set<String> = (listOf(pubHex) + previousPubs).toSet()

    /** Ursprünglicher Schlüssel: Lokale Daten und Gruppenmitgliedschaften hängen daran. */
    val originalPub: String get() = previousPubs.lastOrNull() ?: pubHex

    /** Privater Schlüssel zu einem eigenen öffentlichen Schlüssel, sonst null. */
    fun keyFor(pub: String): ByteArray? =
        if (pub == pubHex) privKey else previousPubs.indexOf(pub).takeIf { it >= 0 }?.let { previousKeys[it] }

    /** Identität mit dem ursprünglichen Schlüssel (für Gruppen). Teilt sich die Schlüssel-Puffer mit dieser. */
    fun original(): Identity = if (previousKeys.isEmpty()) this else Identity(previousKeys.last(), username)

    /**
     * Überschreibt den privaten Schlüssel im Speicher (N1), z. B. beim Abmelden. Danach ist die Identität
     * unbrauchbar: Signieren und Entschlüsseln schlagen fehl.
     */
    fun wipe() {
        privKey.fill(0)
        previousKeys.forEach { it.fill(0) }
    }
}

/**
 * Öffentliches PreKey-Bundle für X3DH (Forward Secrecy, H2): wird als ersetzbares Event veröffentlicht und von
 * Kontakten zum Beginn einer Session geholt.
 */
data class PreKeyBundle(
    /** Identity Key (= Nostr-Schlüssel, x-only). */
    val identityKey: ByteArray,
    val signedPreKey: ByteArray,
    /** BIP-340-Signatur des Identity Keys über [signedPreKey]. */
    val signedPreKeySig: ByteArray,
    val signedPreKeyId: Int,
    /** Öffentliche One-Time PreKeys und ihre IDs (gleiche Reihenfolge). */
    val oneTimePreKeys: List<ByteArray>,
    val preKeyIds: List<Int>,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("identityKey", identityKey.toHex())
        put("signedPreKey", signedPreKey.toHex())
        put("signedPreKeySig", signedPreKeySig.toHex())
        put("signedPreKeyId", signedPreKeyId)
        put("oneTimePreKeys", JSONArray().apply { oneTimePreKeys.forEach { put(it.toHex()) } })
        put("oneTimePreKeyIds", JSONArray().apply { preKeyIds.forEach { put(it) } })
    }

    companion object {
        fun fromJson(json: JSONObject): PreKeyBundle {
            val keys = json.getJSONArray("oneTimePreKeys")
            val ids = json.getJSONArray("oneTimePreKeyIds")
            require(keys.length() == ids.length()) { "PreKey Bundle inkonsistent" }
            return PreKeyBundle(
                identityKey = json.getString("identityKey").hexToBytes(),
                signedPreKey = json.getString("signedPreKey").hexToBytes(),
                signedPreKeySig = json.getString("signedPreKeySig").hexToBytes(),
                signedPreKeyId = json.getInt("signedPreKeyId"),
                oneTimePreKeys = List(keys.length()) { keys.getString(it).hexToBytes() },
                preKeyIds = List(ids.length()) { ids.getInt(it) },
            )
        }
    }
}

/** Eigene private PreKeys für X3DH (lokal, siehe RatchetStore). */
data class LocalPreKeys(
    val signedPreKeyPriv: ByteArray,
    val signedPreKeyId: Int,
    /** One-Time PreKeys: ID -> privater Schlüssel. Verbrauchte werden entfernt. */
    val oneTimePreKeysPriv: Map<Int, ByteArray>,
    /** Erzeugung des aktuellen Signed PreKeys (Unix-Sekunden), für die regelmäßige Rotation. 0 = unbekannt. */
    val signedPreKeyCreatedAt: Long = 0,
    /**
     * Vorheriger Signed PreKey: bleibt bis zur nächsten Rotation gültig, damit Initialisierungen, die noch mit dem
     * alten Bundle begonnen wurden, ankommen.
     */
    val previousSignedPreKeyPriv: ByteArray? = null,
    val previousSignedPreKeyId: Int = -1,
) {
    /** Privater Signed PreKey zur ID (aktuell oder vorheriger), sonst null. */
    fun signedPreKeyFor(id: Int?): ByteArray? = when (id) {
        null, signedPreKeyId -> signedPreKeyPriv
        previousSignedPreKeyId -> previousSignedPreKeyPriv
        else -> null
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("signedPreKeyPriv", signedPreKeyPriv.toHex())
        put("signedPreKeyId", signedPreKeyId)
        put("signedPreKeyCreatedAt", signedPreKeyCreatedAt)
        previousSignedPreKeyPriv?.let {
            put("previousSignedPreKeyPriv", it.toHex())
            put("previousSignedPreKeyId", previousSignedPreKeyId)
        }
        put("oneTimePreKeysPriv", JSONObject().apply {
            oneTimePreKeysPriv.forEach { (id, key) -> put(id.toString(), key.toHex()) }
        })
    }

    companion object {
        fun fromJson(json: JSONObject): LocalPreKeys {
            val otkJson = json.getJSONObject("oneTimePreKeysPriv")
            return LocalPreKeys(
                signedPreKeyPriv = json.getString("signedPreKeyPriv").hexToBytes(),
                signedPreKeyId = json.getInt("signedPreKeyId"),
                oneTimePreKeysPriv = otkJson.keys().asSequence().associate { it.toInt() to otkJson.getString(it).hexToBytes() },
                signedPreKeyCreatedAt = json.optLong("signedPreKeyCreatedAt", 0),
                previousSignedPreKeyPriv = json.optString("previousSignedPreKeyPriv").takeIf { it.length == 64 }?.hexToBytes(),
                previousSignedPreKeyId = json.optInt("previousSignedPreKeyId", -1),
            )
        }
    }
}

/**
 * Verfahren der Schlüsselableitung. Der öffentliche Schlüssel ist öffentlich – wer den Benutzernamen kennt oder
 * errät, kann Passwörter offline durchprobieren. Höhere Kosten machen jeden einzelnen Versuch teurer.
 *  - V1 (bis 1.3): Argon2id, 64 MB, 3 Durchläufe. Bestehende Konten bleiben dabei, sonst wäre ihre Identität weg.
 *  - V2 (ab 1.4, für neue Konten): Argon2id, 128 MB, 4 Durchläufe – etwa 2,7-mal so teuer pro Versuch.
 */
enum class KdfVersion(val tag: String, val memoryKb: Int, val iterations: Int) {
    V1("conversa-identity-v1", 64 * 1024, 3),
    V2("conversa-identity-v2", 128 * 1024, 4),
}

object KeyDerivation {
    fun normalizeUsername(u: String) = u.trim().lowercase()

    fun derive(username: String, password: CharArray, version: KdfVersion = KdfVersion.V1): Identity {
        val user = normalizeUsername(username)
        val salt = sha256("${version.tag}:$user".toByteArray(Charsets.UTF_8))
        val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withSalt(salt)
            .withIterations(version.iterations)
            .withMemoryAsKB(version.memoryKb)
            .withParallelism(2)
            .build()
        val gen = Argon2BytesGenerator()
        gen.init(params)
        // Passwort selbst nach UTF-8 umwandeln (wie Bouncy Castle intern), damit die Bytes danach überschrieben
        // werden können (N1). Ergebnis identisch mit generateBytes(CharArray, ...).
        val pwBytes = Strings.toUTF8ByteArray(password)
        var key = ByteArray(32)
        try {
            gen.generateBytes(pwBytes, key)
        } finally {
            pwBytes.fill(0)
        }
        while (!Secp256k1.isValidPrivKey(key)) {
            val next = sha256(key)
            key.fill(0)
            key = next
        }
        return Identity(key, user, version)
    }

    /** Öffentliches Bundle zu den eigenen PreKeys (Signed PreKey vom Identity Key signiert). */
    fun generatePreKeyBundle(identityPriv: ByteArray, localPreKeys: LocalPreKeys): PreKeyBundle {
        val signedPreKeyPub = Secp256k1.pubKeyXOnly(localPreKeys.signedPreKeyPriv)
        val otks = localPreKeys.oneTimePreKeysPriv.entries.toList()
        return PreKeyBundle(
            identityKey = Secp256k1.pubKeyXOnly(identityPriv),
            signedPreKey = signedPreKeyPub,
            signedPreKeySig = Secp256k1.schnorrSign(signedPreKeyPub, identityPriv),
            signedPreKeyId = localPreKeys.signedPreKeyId,
            oneTimePreKeys = otks.map { Secp256k1.pubKeyXOnly(it.value) },
            preKeyIds = otks.map { it.key },
        )
    }

    /** Neue zufällige ID, die in [taken] noch nicht vorkommt. */
    private fun freshId(taken: Collection<Int>): Int {
        var id: Int
        do { id = secureRandom.nextInt(Int.MAX_VALUE) } while (id in taken)
        return id
    }

    /** Frische lokale PreKeys (beim Einschalten von Forward Secrecy). */
    fun generateLocalPreKeys(oneTimeCount: Int = 100): LocalPreKeys =
        replenishOneTimePreKeys(
            LocalPreKeys(
                signedPreKeyPriv = Secp256k1.generatePrivKey(),
                signedPreKeyId = freshId(emptyList()),
                oneTimePreKeysPriv = emptyMap(),
                signedPreKeyCreatedAt = System.currentTimeMillis() / 1000,
            ),
            oneTimeCount,
        )

    /**
     * Erzeugt einen neuen Signed PreKey (regelmäßig rotieren). Der bisherige bleibt als vorheriger gültig;
     * der davor wird gelöscht – damit sind mit ihm begonnene Sessions im Nachhinein nicht mehr herleitbar.
     */
    fun rotateSignedPreKey(localPreKeys: LocalPreKeys, now: Long = System.currentTimeMillis() / 1000): LocalPreKeys =
        localPreKeys.copy(
            signedPreKeyPriv = Secp256k1.generatePrivKey(),
            signedPreKeyId = freshId(listOf(localPreKeys.signedPreKeyId, localPreKeys.previousSignedPreKeyId)),
            signedPreKeyCreatedAt = now,
            previousSignedPreKeyPriv = localPreKeys.signedPreKeyPriv,
            previousSignedPreKeyId = localPreKeys.signedPreKeyId,
        )

    /** Fügt [count] neue One-Time PreKeys hinzu, ohne vorhandene zu überschreiben. */
    fun replenishOneTimePreKeys(localPreKeys: LocalPreKeys, count: Int): LocalPreKeys {
        val map = localPreKeys.oneTimePreKeysPriv.toMutableMap()
        repeat(count) { map[freshId(map.keys)] = Secp256k1.generatePrivKey() }
        return localPreKeys.copy(oneTimePreKeysPriv = map)
    }

    /** Verbraucht einen One-Time PreKey (der private Schlüssel wird gelöscht). */
    fun consumeOneTimePreKey(localPreKeys: LocalPreKeys, id: Int): LocalPreKeys =
        localPreKeys.copy(oneTimePreKeysPriv = localPreKeys.oneTimePreKeysPriv - id)

    /**
     * Prüft ein neues Passwort. Liefert die Ressourcen-ID einer Fehlermeldung oder null, wenn es stark genug ist.
     * Neben Länge und Zeichenklassen werden typische, leicht zu erratende Muster abgelehnt: der Benutzername im
     * Passwort, ein gängiges Wort mit angehängten Ziffern/Zeichen („Sommer2026!!“), Tastatur- und Zahlenfolgen
     * sowie Wiederholungen. Lange Passphrasen (ab 20 Zeichen) brauchen nur 2 Zeichenklassen.
     */
    fun passwordProblem(pw: CharArray, username: String = ""): Int? {
        if (pw.size < 12) return R.string.pw_min_length
        val classes = listOf(
            pw.any { it.isLowerCase() }, pw.any { it.isUpperCase() },
            pw.any { it.isDigit() }, pw.any { !it.isLetterOrDigit() }
        ).count { it }
        if (classes < (if (pw.size >= 20) 2 else 3)) return R.string.pw_classes
        // Ohne String arbeiten (N1): Strings lassen sich nicht überschreiben. Alle Hilfspuffer werden geleert.
        val lower = CharArray(pw.size) { pw[it].lowercaseChar() }
        var letters = CharArray(0)
        var word = CharArray(0)
        try {
            val user = normalizeUsername(username)
            if (user.length >= 3 && lower.indexOf(user) >= 0) return R.string.pw_contains_username
            if (lower.hasRun(4)) return R.string.pw_pattern
            if (SEQUENCES.any { seq -> (0..seq.length - 4).any { lower.indexOf(seq, it, 4) >= 0 } }) {
                return R.string.pw_pattern
            }
            // Buchstabenkern ohne Ziffern/Zeichen, Leetspeak zurückübersetzt: „P@ssw0rt2026!“ -> „passwort“
            letters = lower.filterLetters { it }
            val first = lower.indexOfFirst { it.isLetter() }
            val last = lower.indexOfLast { it.isLetter() }
            word = if (first < 0) CharArray(0) else lower.copyOfRange(first, last + 1).let { core ->
                try { core.filterLetters { c -> LEET[c] ?: c } } finally { core.fill('\u0000') }
            }
            if (letters.size < 5 && word.size < 5 && pw.size < 16) return R.string.pw_pattern
            val common = { core: CharArray ->
                COMMON.any { core.startsWith(it) && core.size - it.length <= 2 }
            }
            if (common(letters) || common(word)) return R.string.pw_common
            return null
        } finally {
            lower.fill('\u0000')
            letters.fill('\u0000')
            word.fill('\u0000')
        }
    }

    /** Position von [sub] (bzw. dessen Ausschnitt ab [from], Länge [len]) in diesem Puffer, sonst -1. */
    private fun CharArray.indexOf(sub: String, from: Int = 0, len: Int = sub.length): Int {
        outer@ for (i in 0..size - len) {
            for (j in 0 until len) if (this[i + j] != sub[from + j]) continue@outer
            return i
        }
        return -1
    }

    private fun CharArray.startsWith(prefix: String): Boolean =
        size >= prefix.length && prefix.indices.all { this[it] == prefix[it] }

    /** Mindestens [n] gleiche Zeichen hintereinander. */
    private fun CharArray.hasRun(n: Int): Boolean {
        var run = 1
        for (i in 1 until size) {
            run = if (this[i] == this[i - 1]) run + 1 else 1
            if (run >= n) return true
        }
        return false
    }

    /** Zeichen abbilden und nur Buchstaben behalten, ohne Zwischen-String oder Liste. */
    private inline fun CharArray.filterLetters(map: (Char) -> Char): CharArray {
        var n = 0
        for (c in this) if (map(c).isLetter()) n++
        val out = CharArray(n)
        var k = 0
        for (c in this) { val m = map(c); if (m.isLetter()) out[k++] = m }
        return out
    }

    private val LEET = mapOf('0' to 'o', '1' to 'i', '3' to 'e', '4' to 'a', '5' to 's', '7' to 't', '@' to 'a', '$' to 's', '!' to 'i')

    /** Tastatur- und Zahlenreihen (vorwärts und rückwärts). */
    private val SEQUENCES = listOf("abcdefghijklmnopqrstuvwxyz", "0123456789", "qwertzuiopü", "qwertyuiop", "asdfghjklöä",
        "yxcvbnm", "zxcvbnm", "1qaz2wsx").flatMap { listOf(it, it.reversed()) }

    /** Häufige Wörter in Passwörtern (Deutsch/Englisch), Kleinbuchstaben. */
    private val COMMON = listOf(
        "passwort", "password", "kennwort", "geheim", "secret", "hallo", "hello", "willkommen", "welcome", "admin",
        "sommer", "summer", "winter", "fruehling", "frühling", "herbst", "spring", "autumn", "january", "januar",
        "februar", "march", "maerz", "april", "juni", "juli", "august", "september", "oktober", "october",
        "november", "dezember", "december", "monday", "montag", "freitag", "sonntag", "sunday", "schatz", "schatzi",
        "liebe", "love", "iloveyou", "ichliebedich", "baby", "engel", "angel", "sonne", "mond", "stern", "blume",
        "katze", "hund", "dragon", "drache", "monkey", "affe", "tiger", "pferd", "fussball", "fußball", "football",
        "soccer", "baseball", "bayern", "dortmund", "schalke", "deutschland", "germany", "berlin", "hamburg",
        "muenchen", "münchen", "koeln", "köln", "master", "superman", "batman", "pokemon", "minecraft", "starwars",
        "princess", "prinzessin", "computer", "internet", "samsung", "iphone", "android", "google", "conversa",
        "freedom", "freiheit", "letmein", "trustno", "qwertz", "qwerty", "test", "testtest", "abc", "familie",
        "family", "michael", "thomas", "andreas", "stefan", "daniel", "alexander", "julia", "anna", "maria",
        "sabine", "nicole", "jennifer", "jessica", "lisa", "laura", "lukas", "leon", "sophie", "marie",
    )
}
