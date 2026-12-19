package io.github.eiji_der_sonnige.conversa.core

import android.content.Context
import io.github.eiji_der_sonnige.conversa.R
import io.github.eiji_der_sonnige.conversa.crypto.Identity
import io.github.eiji_der_sonnige.conversa.data.ChatMessage
import io.github.eiji_der_sonnige.conversa.data.ChatStore
import io.github.eiji_der_sonnige.conversa.data.GroupEntry
import io.github.eiji_der_sonnige.conversa.data.Media
import io.github.eiji_der_sonnige.conversa.data.groupChatKey
import io.github.eiji_der_sonnige.conversa.nostr.Event
import io.github.eiji_der_sonnige.conversa.nostr.GiftWrap
import org.json.JSONObject
import java.io.IOException

/**
 * Gruppenchats nach dem Muster von NIP-17: Jede Nachricht wird einzeln für jedes aktuelle Mitglied
 * verschlüsselt und als Gift Wrap verpackt (Fan-out). Es gibt keinen gemeinsamen Gruppenschlüssel, den ein
 * entferntes Mitglied behalten könnte – wer entfernt ist, bekommt ab sofort schlicht nichts Neues mehr.
 * Relays sehen wie bei 1:1-Chats nur einzelne Empfänger-Schlüssel, aber keine Gruppe und keine Mitgliederliste.
 *
 * Mitglieder und Rechte stehen in signierten Zuständen ([GroupRules]); sie werden ebenfalls verschlüsselt an
 * alle Mitglieder verteilt und von jedem Gerät selbst geprüft. Gerade Entfernte erhalten nur eine kurze Meldung. Neue Mitglieder erhalten
 * zusätzlich die Kette der Zustände ab dem letzten vom Ersteller signierten und treten nur bei gültiger Kette bei (M7).
 */
class GroupService(
    private val ctx: Context,
    private val identity: Identity,
    private val store: ChatStore,
    /** Verpackt [rumor] für jeden Empfänger und für die eigenen Geräte und sendet. */
    private val publish: (rumor: Event, recipients: List<String>, chatKey: String, msgId: String?) -> Unit,
    private val toMessage: (rumor: Event, chatKey: String, fromMe: Boolean, sender: String) -> ChatMessage?,
    private val addIncoming: (ChatMessage) -> Unit,
    private val dropMedia: (Media) -> Unit,
    private val accountChanged: () -> Unit,
) {
    /**
     * Eigene ID in einer Gruppe: Nach einem Kontoumzug (H1) ist man in älteren Gruppen mit der früheren ID Mitglied,
     * in neueren mit der aktuellen. Gibt es beide, gilt die aktuelle.
     */
    fun meIn(st: GroupState): String =
        identity.allPubs.firstOrNull { it in st.members } ?: identity.allPubs.firstOrNull { it == st.creator } ?: identity.pubHex

    fun meIn(gid: String): String = store.groups.value[gid]?.state?.let { meIn(it) } ?: identity.pubHex

    private fun keyIn(st: GroupState): ByteArray = identity.keyFor(meIn(st)) ?: identity.privKey

    /** Zustände, deren Vorgänger noch fehlt (Relays liefern nicht unbedingt in der richtigen Reihenfolge). */
    private val pendingStates = HashMap<String, MutableList<Pair<GroupState, Event>>>()
    /** Nachrichten an Gruppen, deren Zustand noch nicht angekommen ist. */
    private val early = HashMap<String, MutableList<Triple<Event, String, Boolean>>>()
    /** Laut Konto-Event auf einem anderen Gerät bereits bestätigte Beitritte. */
    private val acceptedElsewhere = HashSet<String>()

    // ------------------------------------------------------------------ Empfang

    @Synchronized
    fun onRumor(r: Event, sender: String, fromMe: Boolean, gid: String) {
        if (!HEX64.matches(gid)) return
        if (!fromMe && store.isBlocked(sender)) return
        when (r.kind) {
            KIND_CONTROL -> onControl(r, fromMe, gid)
            KIND_REMOVED -> if (!fromMe) onRemoved(r, sender, gid)
            // Von einem eigenen Gerät verlassen/gelöscht: auch hier entfernen (und nach Neuanmeldung nicht wiederherstellen).
            KIND_HIDE -> if (fromMe) wipe(gid)
            GiftWrap.KIND_CHAT, GiftWrap.KIND_FILE -> onMessage(r, sender, fromMe, gid)
            GiftWrap.KIND_DELETE -> if (fromMe) {
                val ids = r.tagValues("e").filter { HEX64.matches(it) }.take(100)
                store.deleteMessages(groupChatKey(gid), ids, onlyFromPeer = false).forEach { it.media?.let(dropMedia) }
            }
        }
    }

    private fun onControl(r: Event, fromMe: Boolean, gid: String) {
        val (n, genesis) = try {
            val o = JSONObject(r.content)
            val stateEv = Event.fromJson(o.getJSONObject("state"))
            val genesisEv = Event.fromJson(o.getJSONObject("genesis"))
            (GroupRules.parse(stateEv) ?: return) to genesisEv
        } catch (e: Exception) {
            return
        }
        val g = GroupRules.parse(genesis) ?: return
        // Gründung beweist den Ersteller; der Zustand muss zur Gruppe gehören. Wer ihn zustellt, ist gleich: Zustände
        // sind selbst signiert und jeder Schritt wird geprüft. Einladende leiten so die Kette anderer Admins weiter (M7).
        if (g.seq != 0 || g.gid != gid || n.gid != gid || n.creator != g.creator) return
        applyState(n, genesis, fromMe)
    }

    /**
     * Meldung „du wurdest entfernt“ (N10): Entfernte erhalten nicht mehr den neuen Zustand mit der verbleibenden
     * Mitgliederliste, sondern nur diese Meldung. Absender und Inhalt sind über das signierte Seal belegt. Angenommen
     * wird sie nur von jemandem, der nach dem eigenen Stand Admin ist und einen entfernen darf (Admins entfernt nur
     * der Ersteller), und nur für eine neuere Folgenummer.
     */
    private fun onRemoved(r: Event, sender: String, gid: String) {
        val e = store.groups.value[gid] ?: return
        if (e.removed) return
        val seq = try { JSONObject(r.content).getInt("seq") } catch (ex: Exception) { return }
        val st = e.state
        val me = meIn(st)
        val allowed = sender in st.admins && (sender == st.creator || me !in st.admins) && me != st.creator
        if (!allowed || seq <= st.seq) return
        store.putGroup(e.copy(removed = true))
    }

    private fun applyState(n: GroupState, genesis: Event, fromMe: Boolean) {
        val gid = n.gid
        if (store.isGroupDeleted(gid)) return
        val e = store.groups.value[gid]
        if (e == null || e.removed) {
            join(e, n, genesis, fromMe)
            return
        }
        val cur = e.state
        val prev = e.prev
        when {
            n.id == cur.id -> return
            n.seq == cur.seq + 1 && n.prev == cur.id && GroupRules.validateTransition(cur, n) -> commit(e, n)
            // Zwei Admins haben gleichzeitig etwas geändert: Alle Geräte einigen sich auf den Zustand mit der kleineren ID.
            prev != null && n.seq == cur.seq && n.prev == cur.prev && n.id < cur.id &&
                GroupRules.validateTransition(prev, n) -> {
                val prevChain = if (e.chain.lastOrNull()?.id == cur.id) e.chain.dropLast(1) else emptyList()
                commit(e.copy(state = prev, prev = null, chain = prevChain), n)
            }
            n.seq > cur.seq + 1 -> buffer(gid, n, genesis)
            else -> return
        }
        drainPending(gid)
    }

    /**
     * Neue Gruppe, Einladung oder erneute Einladung nach dem Entfernen (Sicherheitsfund M7). Übernommen wird nur ein
     * Zustand, der sich über eine geprüfte Kette auf den Ersteller zurückführen lässt und in dem man Mitglied ist.
     * Der Einladende schickt die Kette Zustand für Zustand; bis sie vollständig ist, wartet alles im Puffer.
     * Einladungen ohne Nachweis (ältere App-Versionen) werden damit nicht angenommen.
     */
    private fun join(e: GroupEntry?, n: GroupState, genesis: Event, fromMe: Boolean) {
        val gid = n.gid
        val g = GroupRules.parse(genesis) ?: return
        buffer(gid, n, genesis)
        val path = GroupRules.verifiedPath(g, pendingStates[gid].orEmpty().map { it.first }) ?: return
        val head = path.last()
        val me = meIn(head)
        if (head.deleted || me !in head.members) return
        // Nach dem Entfernen nur ein neuerer Zustand: Von Relays erneut gelieferte alte Zustände holen niemanden zurück.
        if (e != null && head.seq <= e.state.seq) return
        if (e == null && !fromMe && head.signer != me && store.pendingInviteCount() >= MAX_PENDING_INVITES) return
        val accepted = fromMe || head.signer == me || gid in acceptedElsewhere
        store.putGroup(GroupEntry(head, genesis, null, accepted, removed = false, left = e?.left.orEmpty(),
            leftSeen = e?.leftSeen.orEmpty(),
            chain = GroupRules.trimChain(path)))
        drainPending(gid)
        if (e == null) early.remove(gid)?.forEach { (r, s, mine) -> onMessage(r, s, mine, gid) }
    }

    /** Nachweiskette nach dem Übergang zu [n] (leer, wenn die bisherige unbekannt ist und [n] nicht vom Ersteller stammt). */
    private fun chainAfter(e: GroupEntry, n: GroupState): List<GroupState> =
        GroupRules.trimChain(if (e.chain.lastOrNull()?.id == e.state.id) e.chain + n else listOf(n))

    private fun commit(e: GroupEntry, n: GroupState) {
        if (n.deleted) {
            wipe(n.gid)
            return
        }
        val left = e.left.toMutableMap()
        val leftSeen = e.leftSeen.toMutableMap()
        val now = Event.now()
        (e.state.members - n.members).forEach {
            left[it] = n.createdAt
            leftSeen[it] = now
        }
        n.members.forEach {
            left.remove(it)
            leftSeen.remove(it)
        }
        store.putGroup(e.copy(state = n, prev = e.state, removed = meIn(e.state) !in n.members, left = left, leftSeen = leftSeen,
            chain = chainAfter(e, n)))
    }

    private fun buffer(gid: String, n: GroupState, genesis: Event) {
        if (pendingStates.size > 50 && gid !in pendingStates) return
        val list = pendingStates.getOrPut(gid) { mutableListOf() }
        if (list.size < 64 && list.none { it.first.id == n.id }) list.add(n to genesis)
    }

    private fun drainPending(gid: String) {
        val list = pendingStates[gid] ?: return
        while (true) {
            val e = store.groups.value[gid] ?: break
            list.removeAll { it.first.seq <= e.state.seq }
            val next = list.firstOrNull { it.first.seq == e.state.seq + 1 && it.first.prev == e.state.id } ?: break
            list.remove(next)
            if (GroupRules.validateTransition(e.state, next.first)) commit(e, next.first)
        }
        if (list.isEmpty()) pendingStates.remove(gid)
    }

    private fun onMessage(r: Event, sender: String, fromMe: Boolean, gid: String) {
        val e = store.groups.value[gid]
        if (e == null) {
            if (store.isGroupDeleted(gid)) return
            val list = early.getOrPut(gid) { mutableListOf() }
            if (early.size <= 50 && list.size < 200) list.add(Triple(r, sender, fromMe))
            return
        }
        val st = e.state
        // Nur Mitglieder – bzw. ehemalige Mitglieder für Nachrichten von vor ihrem Austritt. Den Zeitpunkt legt der
        // Absender fest (N3): Damit ein Entfernter nicht später zurückdatierte Nachrichten einschleust, werden seine
        // Nachrichten nur bis [LEFT_GRACE_S] nach dem Verarbeiten des Austritts auf diesem Gerät angenommen. Auf einem
        // neuen Gerät kommen Austritt und alte Nachrichten im selben Abgleich – der Verlauf bleibt vollständig.
        val formerOk = e.left[sender]?.let { leftAt ->
            r.createdAt <= leftAt && e.leftSeen[sender]?.let { Event.now() <= it + LEFT_GRACE_S } != false
        } == true
        val allowed = fromMe || sender in st.members || formerOk
        if (!allowed) return
        val key = groupChatKey(gid)
        if (!e.accepted && !fromMe && store.messageCount(key) >= Messenger.MAX_REQUEST_MESSAGES) return
        val msg = toMessage(r, key, fromMe, sender) ?: return
        addIncoming(msg)
    }

    // ------------------------------------------------------------------ Senden

    /** Empfänger und Tags für eine Gruppennachricht (NIP-17: ein p-Tag je Mitglied, dazu die Gruppen-ID). */
    fun targets(gid: String): Pair<List<String>, List<List<String>>> {
        val e = store.groups.value[gid]
        if (e == null || e.removed || !e.accepted) throw IOException(ctx.getString(R.string.err_group_inactive))
        val to = (e.state.members - meIn(e.state)).sorted()
        return to to (to.map { listOf("p", it) } + listOf(listOf("g", gid)))
    }

    private fun sendState(n: GroupState, genesis: Event, recipients: Collection<String>, me: String) {
        val content = JSONObject().put("state", n.event.toJson()).put("genesis", genesis.toJson())
        val rumor = GiftWrap.rumor(me, KIND_CONTROL, listOf(listOf("g", n.gid)), content.toString())
        publish(rumor, (recipients.toSet() - me).toList(), groupChatKey(n.gid), null)
    }

    @Synchronized
    fun create(name: String, members: Collection<String>): String {
        val me = identity.pubHex // neue Gruppen immer mit der aktuellen ID
        val invited = members.filter { HEX64.matches(it) && it != me }.toSet()
        if (invited.size + 1 > GroupRules.MAX_MEMBERS) {
            throw IOException(ctx.getString(R.string.err_group_full, GroupRules.MAX_MEMBERS))
        }
        val genesis = GroupRules.genesis(identity.privKey, me, name, invited)
        val g = GroupRules.parse(genesis) ?: throw IOException(ctx.getString(R.string.err_group_not_allowed))
        store.putGroup(GroupEntry(g, genesis, null, accepted = true, removed = false))
        sendState(g, genesis, invited, me)
        return g.gid
    }

    /** Führt eine eigene Änderung aus: gleiche Prüfung wie bei empfangenen Änderungen, dann Verteilung an alle. */
    @Synchronized
    private fun act(gid: String, build: (GroupState) -> Event) {
        val e = store.groups.value[gid] ?: throw IOException(ctx.getString(R.string.err_group_inactive))
        if (e.removed) throw IOException(ctx.getString(R.string.err_group_inactive))
        val me = meIn(e.state)
        val n = GroupRules.parse(build(e.state))
        if (n == null || !GroupRules.validateTransition(e.state, n)) {
            throw IOException(ctx.getString(R.string.err_group_not_allowed))
        }
        val newMembers = n.members - e.state.members
        val chain = chainAfter(e, n)
        // Neue Mitglieder brauchen den Nachweis bis zum Ersteller (M7). Ist er unbekannt, kann nur der Ersteller einladen.
        if (newMembers.isNotEmpty() && chain.isEmpty()) throw IOException(ctx.getString(R.string.err_group_chain_unknown))
        commit(e, n)
        // Gerade Entfernte erfahren nur, dass sie nicht mehr dazugehören – ohne die verbleibende Mitgliederliste (N10).
        val removed = e.state.members - n.members - me
        sendState(n, e.genesis, e.state.members - removed, me)
        if (removed.isNotEmpty()) {
            val notice = GiftWrap.rumor(me, KIND_REMOVED, listOf(listOf("g", gid)), JSONObject().put("seq", n.seq).toString())
            publish(notice, removed.toList(), groupChatKey(gid), null)
        }
        // Neue Mitglieder: die ganze Kette, jeder Zustand als eigene Nachricht (64-KiB-Grenze). Sie endet mit [n].
        if (newMembers.isNotEmpty()) chain.forEach { sendState(it, e.genesis, newMembers, me) }
    }

    private fun state(gid: String) = store.groups.value[gid]?.state ?: throw IOException(ctx.getString(R.string.err_group_inactive))

    fun addMember(gid: String, pub: String) {
        if (state(gid).members.size >= GroupRules.MAX_MEMBERS) {
            throw IOException(ctx.getString(R.string.err_group_full, GroupRules.MAX_MEMBERS))
        }
        act(gid) { GroupRules.next(keyIn(it), it, members = it.members + pub) }
    }

    fun removeMember(gid: String, pub: String) =
        act(gid) { GroupRules.next(keyIn(it), it, members = it.members - pub, admins = it.admins - pub) }

    fun setAdmin(gid: String, pub: String, admin: Boolean) {
        if (admin && state(gid).admins.size >= GroupRules.MAX_ADMINS) {
            throw IOException(ctx.getString(R.string.err_admin_limit, GroupRules.MAX_ADMINS))
        }
        act(gid) { GroupRules.next(keyIn(it), it, admins = if (admin) it.admins + pub else it.admins - pub) }
    }

    fun rename(gid: String, name: String) = act(gid) { GroupRules.next(keyIn(it), it, name = name) }

    /** Nur Admins: löscht die Gruppe für alle Mitglieder (sofern deren Geräte die Löschung empfangen). */
    fun deleteForAll(gid: String) = act(gid) { GroupRules.next(keyIn(it), it, deleted = true) }

    /** Verlassen (bzw. Einladung ablehnen) und den Chat auf deinen Geräten entfernen. Der Ersteller kann nur löschen. */
    fun leave(gid: String) {
        val e = store.groups.value[gid] ?: return
        val me = meIn(e.state)
        if (!e.removed && me in e.state.members) {
            act(gid) { GroupRules.next(keyIn(it), it, members = it.members - me, admins = it.admins - me) }
        }
        wipe(gid)
        // Verschlüsselte Notiz nur an die eigenen Geräte (Semantik wie „für mich löschen“).
        publish(GiftWrap.rumor(me, KIND_HIDE, listOf(listOf("g", gid)), ""), emptyList(), groupChatKey(gid), null)
    }

    /** Beitritt bestätigen (nach dem Hinweis). Gilt dank Konto-Event auch auf deinen anderen Geräten. */
    fun accept(gid: String) {
        val e = store.groups.value[gid] ?: return
        store.putGroup(e.copy(accepted = true))
        accountChanged()
    }

    fun acceptedGroups(): List<String> = store.groups.value.values.filter { it.accepted }.map { it.gid }

    @Synchronized
    fun markAcceptedElsewhere(gids: Collection<String>) {
        gids.filter { HEX64.matches(it) }.forEach { gid ->
            acceptedElsewhere.add(gid)
            store.groups.value[gid]?.let { if (!it.accepted) store.putGroup(it.copy(accepted = true)) }
        }
    }

    private fun wipe(gid: String) {
        store.messages.value[groupChatKey(gid)].orEmpty().forEach { it.media?.let(dropMedia) }
        Notifier.cancelMessage(ctx, groupChatKey(gid))
        store.removeGroup(gid, tombstone = true)
        pendingStates.remove(gid)
        early.remove(gid)
    }

    companion object {
        /** Conversa-eigener Rumor für Gruppenzustände (Inhalt: signierter Zustand + Gründung). */
        const val KIND_CONTROL = 25070
        /** Nur an die eigenen Geräte: Gruppe wurde verlassen bzw. lokal gelöscht. */
        const val KIND_HIDE = 25072
        /** An gerade Entfernte: „du wurdest entfernt“ mit Folgenummer, ohne Mitgliederliste (N10). */
        const val KIND_REMOVED = 25073
        const val MAX_PENDING_INVITES = 10
        /** So lange nach dem Austritt werden verspätete Nachrichten eines Ehemaligen noch angenommen (2 Tage). */
        private const val LEFT_GRACE_S = 2 * 24 * 3600L
        private val HEX64 = Regex("^[0-9a-f]{64}$")
    }
}
