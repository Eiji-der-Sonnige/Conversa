package io.github.eiji_der_sonnige.conversa

import io.github.eiji_der_sonnige.conversa.crypto.randomBytes
import io.github.eiji_der_sonnige.conversa.crypto.toHex
import io.github.eiji_der_sonnige.conversa.data.ChatMessage
import io.github.eiji_der_sonnige.conversa.data.MessageChunks
import io.github.eiji_der_sonnige.conversa.data.MsgStatus
import io.github.eiji_der_sonnige.conversa.data.MsgType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** N5: Verlauf in Blöcken – eine Änderung darf nur ihren eigenen Block betreffen. */
class MessageChunksTest {
    private val salt = randomBytes(32)
    private val peer = "ab".repeat(32)

    private fun msg(t: Long) = ChatMessage(randomBytes(32).toHex(), peer, false, MsgType.TEXT, "x", null, t, MsgStatus.READ)

    private fun split(list: List<ChatMessage>) = MessageChunks.split("msg_", salt, peer, list)

    @Test
    fun chunksCoverEverythingInOrder() {
        val list = (1..5000L).map { msg(it) }
        val chunks = split(list)
        assertEquals(list, chunks.flatMap { it.msgs })
        assertTrue(chunks.all { it.msgs.size <= MessageChunks.MAX })
        assertTrue("Mittelwert nahe ${MessageChunks.AVG}", chunks.size in 8..50)
        assertEquals(chunks.size, chunks.map { it.name }.toSet().size)
        assertTrue(chunks.all { it.name.startsWith("msg_") && !it.name.contains(peer) })
    }

    @Test
    fun changeTouchesOnlyItsChunk() {
        val list = (1..5000L).map { msg(it * 10) }
        val before = split(list)
        // Neue Nachricht am Ende: höchstens der letzte Block ändert sich.
        val appended = split(list + msg(999_999))
        assertEquals(before.dropLast(1).map { it.name to it.msgs }, appended.take(before.size - 1).map { it.name to it.msgs })
        // Nachricht in der Mitte eingefügt bzw. Status geändert: nur ein Block unterscheidet sich.
        val mid = list.toMutableList().apply { add(2500, msg(list[2499].createdAt)) }
        // (Ist die neue Nachricht selbst eine Grenze, teilt sie ihren Block in zwei.)
        assertTrue(changedChunks(before, split(mid)) in 1..2)
        val status = list.toMutableList().apply { this[1234] = this[1234].copy(status = MsgStatus.RECEIVED) }
        assertEquals(1, changedChunks(before, split(status)))
    }

    @Test
    fun maxSizeIsEnforced() {
        // IDs ohne Grenze (Angreifer kennt das Salz nicht, aber auch im ungünstigsten Fall bleibt es begrenzt).
        val list = (1..3000L).map { msg(it) }.filter { !MessageChunks.isBoundary(salt, it.id) }
        assertTrue(split(list).all { it.msgs.size <= MessageChunks.MAX })
    }

    /** Anzahl neuer oder geänderter Blöcke (wie ChatStore entscheidet, was geschrieben wird). */
    private fun changedChunks(old: List<MessageChunks.Chunk>, new: List<MessageChunks.Chunk>): Int {
        val byName = old.associateBy { it.name }
        return new.count { byName[it.name]?.msgs != it.msgs }
    }
}
