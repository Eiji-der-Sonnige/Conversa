package io.github.eiji_der_sonnige.conversa.data

import io.github.eiji_der_sonnige.conversa.crypto.sha256
import io.github.eiji_der_sonnige.conversa.crypto.toHex

/**
 * Teilt den Verlauf eines Chats in Blöcke, die einzeln verschlüsselt gespeichert werden (N5). Vorher wurde bei jeder
 * Änderung der gesamte Verlauf aller Chats als eine Datei neu geschrieben.
 *
 * Die Blockgrenzen hängen vom Inhalt ab (gesalzener Hash der Nachrichten-ID, im Mittel alle [AVG] Nachrichten), nicht
 * von der Position: Eine neue, geänderte oder gelöschte Nachricht verändert nur ihren eigenen Block. Das Salz ist
 * geräteeigen und geheim, damit niemand IDs so wählen kann, dass Grenzen ausbleiben; [MAX] begrenzt einen Block
 * trotzdem. Der Dateiname hängt von der ersten Nachricht des Blocks ab und verrät weder Kontakt noch Inhalt.
 */
object MessageChunks {
    const val AVG = 256
    const val MAX = 1024

    class Chunk(val name: String, val msgs: List<ChatMessage>)

    fun isBoundary(salt: ByteArray, id: String): Boolean =
        sha256(salt, id.toByteArray()).let { it[0].toInt() == 0 } // 1/256

    fun name(prefix: String, salt: ByteArray, peer: String, firstId: String): String =
        prefix + sha256(salt, "$peer\u0000$firstId".toByteArray()).toHex().take(24)

    /** [sorted] muss nach Zeit sortiert sein (wie im ChatStore). */
    fun split(prefix: String, salt: ByteArray, peer: String, sorted: List<ChatMessage>): List<Chunk> {
        val out = ArrayList<Chunk>()
        var start = 0
        for (i in sorted.indices) {
            if (i == sorted.lastIndex || i - start + 1 >= MAX || isBoundary(salt, sorted[i].id)) {
                val part = sorted.subList(start, i + 1).toList()
                out += Chunk(name(prefix, salt, peer, part.first().id), part)
                start = i + 1
            }
        }
        return out
    }
}
