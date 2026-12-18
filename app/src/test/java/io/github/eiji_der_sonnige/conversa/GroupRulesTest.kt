package io.github.eiji_der_sonnige.conversa

import io.github.eiji_der_sonnige.conversa.core.GroupRules
import io.github.eiji_der_sonnige.conversa.core.GroupState
import io.github.eiji_der_sonnige.conversa.crypto.Secp256k1
import io.github.eiji_der_sonnige.conversa.crypto.toHex
import io.github.eiji_der_sonnige.conversa.nostr.Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Admin-Rechte in Gruppen werden über Signaturen geprüft, nicht über die Oberfläche. */
class GroupRulesTest {
    private val creatorKey = Secp256k1.generatePrivKey()
    private val adminKey = Secp256k1.generatePrivKey()
    private val memberKey = Secp256k1.generatePrivKey()
    private val outsiderKey = Secp256k1.generatePrivKey()
    private fun pub(k: ByteArray) = Secp256k1.pubKeyXOnly(k).toHex()
    private val creator = pub(creatorKey)
    private val admin = pub(adminKey)
    private val member = pub(memberKey)
    private val outsider = pub(outsiderKey)

    private fun parsed(ev: Event): GroupState = assertNotNull(GroupRules.parse(ev)).let { GroupRules.parse(ev)!! }

    /** Gruppe mit Ersteller, einem weiteren Admin und einem Mitglied. */
    private fun base(): GroupState {
        val g = parsed(GroupRules.genesis(creatorKey, creator, "Test", listOf(admin, member)))
        val s1 = parsed(GroupRules.next(creatorKey, g, admins = setOf(creator, admin)))
        assertTrue(GroupRules.validateTransition(g, s1))
        return s1
    }

    @Test
    fun genesisBindsCreatorToGroupId() {
        val ev = GroupRules.genesis(creatorKey, creator, "Test", listOf(member))
        val g = parsed(ev)
        assertEquals(ev.id, g.gid)
        assertEquals(setOf(creator), g.admins)
        assertTrue(member in g.members && creator in g.members)
        // Jemand anderes kann keine Gründung im Namen des Erstellers signieren.
        val forged = Event.sign(outsiderKey, GroupRules.KIND_STATE, emptyList(), ev.content)
        assertNull(GroupRules.parse(forged))
    }

    @Test
    fun tamperedStateIsRejected() {
        val s = base()
        val ev = GroupRules.next(adminKey, s, members = s.members + outsider)
        val tampered = ev.copy(content = ev.content.replace(outsider, member))
        assertNull(GroupRules.parse(tampered))
    }

    @Test
    fun onlyAdminsInviteAndRemove() {
        val s = base()
        assertTrue(GroupRules.validateTransition(s, parsed(GroupRules.next(adminKey, s, members = s.members + outsider))))
        assertFalse(GroupRules.validateTransition(s, parsed(GroupRules.next(memberKey, s, members = s.members + outsider))))
        assertFalse(GroupRules.validateTransition(s, parsed(GroupRules.next(outsiderKey, s, members = s.members + outsider))))
        assertTrue(GroupRules.validateTransition(s, parsed(GroupRules.next(adminKey, s, members = s.members - member))))
    }

    @Test
    fun adminsPromoteButAtMostFive() {
        val s = base()
        assertTrue(GroupRules.validateTransition(s, parsed(GroupRules.next(adminKey, s, admins = s.admins + member))))
        assertFalse(GroupRules.validateTransition(s, parsed(GroupRules.next(memberKey, s, admins = s.admins + member))))
        val many = (1..4).map { pub(Secp256k1.generatePrivKey()) }
        val big = parsed(GroupRules.next(creatorKey, s, members = s.members + many))
        assertTrue(GroupRules.validateTransition(s, big))
        val sixAdmins = big.admins + many.take(4)
        assertEquals(6, sixAdmins.size)
        // Sechs Admins: wird schon beim Lesen verworfen
        assertNull(GroupRules.parse(GroupRules.next(creatorKey, big, admins = sixAdmins)))
    }

    @Test
    fun onlyCreatorRemovesAdminsAndNobodyRemovesCreator() {
        val s = base()
        // Admin darf anderen Admin nicht absetzen, der Ersteller schon
        val withThird = parsed(GroupRules.next(creatorKey, s, admins = s.admins + member))
        assertFalse(GroupRules.validateTransition(withThird, parsed(GroupRules.next(adminKey, withThird, admins = withThird.admins - member))))
        assertTrue(GroupRules.validateTransition(withThird, parsed(GroupRules.next(creatorKey, withThird, admins = withThird.admins - member))))
        assertFalse(GroupRules.validateTransition(withThird, parsed(GroupRules.next(adminKey, withThird, members = withThird.members - member, admins = withThird.admins - member))))
        // Admin darf selbst zurücktreten
        assertTrue(GroupRules.validateTransition(s, parsed(GroupRules.next(adminKey, s, admins = s.admins - admin))))
        // Ersteller entfernen: ungültig (wird schon beim Lesen verworfen oder bei der Prüfung abgelehnt)
        val noCreator = GroupRules.parse(GroupRules.next(adminKey, s, members = s.members - creator, admins = s.admins - creator))
        assertTrue(noCreator == null || !GroupRules.validateTransition(s, noCreator))
    }

    @Test
    fun membersMayOnlyLeaveThemselves() {
        val s = base()
        assertTrue(GroupRules.validateTransition(s, parsed(GroupRules.next(memberKey, s, members = s.members - member))))
        assertFalse(GroupRules.validateTransition(s, parsed(GroupRules.next(memberKey, s, members = s.members - admin, admins = s.admins - admin))))
        assertFalse(GroupRules.validateTransition(s, parsed(GroupRules.next(memberKey, s, name = "Neu"))))
    }

    @Test
    fun onlyAdminsDeleteAndChainMustBeContinuous() {
        val s = base()
        assertFalse(GroupRules.validateTransition(s, parsed(GroupRules.next(memberKey, s, deleted = true))))
        val del = parsed(GroupRules.next(adminKey, s, deleted = true))
        assertTrue(GroupRules.validateTransition(s, del))
        // Nach dem Löschen ist nichts mehr möglich
        assertFalse(GroupRules.validateTransition(del, parsed(GroupRules.next(creatorKey, del))))
        // Lücke in der Kette oder falscher Vorgänger
        val n1 = parsed(GroupRules.next(adminKey, s, name = "A"))
        val n2 = parsed(GroupRules.next(adminKey, n1, name = "B"))
        assertFalse(GroupRules.validateTransition(s, n2))
    }

    // ==================== M7: Beitritt nur mit geprüfter Kette ====================

    private val otherKey = Secp256k1.generatePrivKey()
    private val other = pub(otherKey)

    /** g -> s1 (Ersteller ernennt Admin) -> s2 (Admin benennt um) -> s3 (Admin lädt outsider ein). */
    private fun chainToOutsider(): List<GroupState> {
        val g = parsed(GroupRules.genesis(creatorKey, creator, "Test", listOf(admin, member)))
        val s1 = parsed(GroupRules.next(creatorKey, g, admins = setOf(creator, admin)))
        val s2 = parsed(GroupRules.next(adminKey, s1, name = "Umbenannt"))
        val s3 = parsed(GroupRules.next(adminKey, s2, members = s2.members + outsider))
        return listOf(g, s1, s2, s3)
    }

    @Test
    fun joinFollowsVerifiedChainFromCreator() {
        val (g, s1, s2, s3) = chainToOutsider()
        val path = GroupRules.verifiedPath(g, listOf(s3, s1, s2))!! // Reihenfolge egal
        assertEquals(s3.id, path.last().id)
        assertTrue(outsider in path.last().members)
        // Aufbewahrt wird nur der Teil ab dem letzten Ersteller-Zustand (s1)
        assertEquals(listOf(s1.id, s2.id, s3.id), GroupRules.trimChain(path).map { it.id })
        // Fehlt ein Glied, reicht der geprüfte Pfad nicht bis zur Einladung
        val partial = GroupRules.verifiedPath(g, listOf(s1, s3))!!
        assertEquals(s1.id, partial.last().id)
        assertFalse(outsider in partial.last().members)
    }

    @Test
    fun formerMemberCannotForgeAdminRights() {
        // Ein (ehemaliges) Mitglied ohne Admin-Rechte kennt die Gründung und fälscht eine Fassung mit sich als Admin.
        val (g, s1) = chainToOutsider()
        val forged = parsed(GroupRules.next(memberKey, s1, members = s1.members + outsider, admins = s1.admins + member))
        val path = GroupRules.verifiedPath(g, listOf(s1, forged))!!
        assertEquals(s1.id, path.last().id)
        assertFalse(outsider in path.last().members)
        // Auch ein „Anker“ eines Nicht-Erstellers zählt nicht
        assertFalse(GroupRules.verifiedPath(g, listOf(forged))!!.last().members.contains(outsider))
    }

    @Test
    fun laterCreatorStateIsAnchorWithoutEarlierHistory() {
        val chain = chainToOutsider()
        val s4 = parsed(GroupRules.next(creatorKey, chain.last(), name = "Anker"))
        val s5 = parsed(GroupRules.next(adminKey, s4, members = s4.members + other))
        // Nur Gründung, Anker und Einladung – die Vorgeschichte (s1..s3) fehlt
        val path = GroupRules.verifiedPath(chain.first(), listOf(s5, s4))!!
        assertEquals(s5.id, path.last().id)
        assertEquals(listOf(s4.id, s5.id), GroupRules.trimChain(path).map { it.id })
    }

    @Test
    fun overlongChainIsNotKept() {
        var s = chainToOutsider()[1] // s1, vom Ersteller
        val path = mutableListOf(s)
        repeat(GroupRules.MAX_CHAIN) { i ->
            s = parsed(GroupRules.next(adminKey, s, name = "N$i"))
            path += s
        }
        assertEquals(GroupRules.MAX_CHAIN + 1, path.size)
        assertTrue(GroupRules.trimChain(path).isEmpty())
        assertEquals(GroupRules.MAX_CHAIN, GroupRules.trimChain(path.drop(1).let { listOf(path.first()) + it.dropLast(1) }).size)
    }

    @Test
    fun storedChainIsRecheckedOnLoad() {
        val (g, s1, s2, s3) = chainToOutsider()
        val entry = io.github.eiji_der_sonnige.conversa.data.GroupEntry(
            s3, g.event, s2, accepted = true, removed = false, chain = listOf(s1, s2, s3))
        val loaded = io.github.eiji_der_sonnige.conversa.data.GroupEntry.fromJson(entry.toJson())!!
        assertEquals(listOf(s1.id, s2.id, s3.id), loaded.chain.map { it.id })
        // Lücke in der gespeicherten Kette: verworfen (s3 stammt nicht vom Ersteller -> kein eigener Nachweis)
        val broken = entry.copy(chain = listOf(s1, s3))
        assertTrue(io.github.eiji_der_sonnige.conversa.data.GroupEntry.fromJson(broken.toJson())!!.chain.isEmpty())
        // Alte Einträge ohne Kette: nur ein Ersteller-Zustand ist sein eigener Nachweis
        val old = entry.toJson().apply { remove("chain") }
        assertTrue(io.github.eiji_der_sonnige.conversa.data.GroupEntry.fromJson(old)!!.chain.isEmpty())
        val oldCreator = io.github.eiji_der_sonnige.conversa.data.GroupEntry(s1, g.event, null, true, false).toJson().apply { remove("chain") }
        assertEquals(listOf(s1.id), io.github.eiji_der_sonnige.conversa.data.GroupEntry.fromJson(oldCreator)!!.chain.map { it.id })
    }

    @Test
    fun leftTimesAreStored() {
        // N3: wann ein Ehemaliger ausgetreten ist und wann dieses Gerät das verarbeitet hat
        val (g, s1) = chainToOutsider()
        val entry = io.github.eiji_der_sonnige.conversa.data.GroupEntry(s1, g.event, null, true, false,
            left = mapOf(member to 100L), leftSeen = mapOf(member to 200L))
        val loaded = io.github.eiji_der_sonnige.conversa.data.GroupEntry.fromJson(entry.toJson())!!
        assertEquals(100L, loaded.left[member])
        assertEquals(200L, loaded.leftSeen[member])
        // Ältere Einträge ohne leftSeen bleiben lesbar
        val old = entry.toJson().apply { remove("leftSeen") }
        assertTrue(io.github.eiji_der_sonnige.conversa.data.GroupEntry.fromJson(old)!!.leftSeen.isEmpty())
    }
}
