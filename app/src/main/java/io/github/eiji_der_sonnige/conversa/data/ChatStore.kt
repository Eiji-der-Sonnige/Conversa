package io.github.eiji_der_sonnige.conversa.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import io.github.eiji_der_sonnige.conversa.core.GroupRules
import io.github.eiji_der_sonnige.conversa.core.GroupState
import io.github.eiji_der_sonnige.conversa.core.AppLog
import io.github.eiji_der_sonnige.conversa.crypto.hexToBytes
import io.github.eiji_der_sonnige.conversa.crypto.randomBytes
import io.github.eiji_der_sonnige.conversa.crypto.toHex
import io.github.eiji_der_sonnige.conversa.nostr.Event
import org.json.JSONArray
import org.json.JSONObject

/**
 * Eine Gruppe aus Sicht dieses Geräts: der aktuelle, geprüfte Zustand, die Gründung (beweist den Ersteller),
 * der Vorgänger (für die Auflösung gleichzeitiger Änderungen), ob der Beitritt bestätigt wurde und ob man
 * entfernt wurde (dann nur noch lesbar).
 */
data class GroupEntry(
    val state: GroupState,
    val genesis: Event,
    val prev: GroupState?,
    val accepted: Boolean,
    val removed: Boolean,
    /** Ehemalige Mitglieder -> Zeitpunkt ihres Austritts (ältere Nachrichten von ihnen bleiben gültig). */
    val left: Map<String, Long> = emptyMap(),
    /**
     * Nachweis für Einladungen (M7): geprüfte Zustände ab dem letzten vom Ersteller signierten bis [state].
     * Leer, wenn unbekannt (z. B. Gruppen von vor 1.5) – dann können nur Ersteller-Änderungen einladen.
     */
    val chain: List<GroupState> = defaultChain(state),
    /**
     * Ehemalige Mitglieder -> wann dieses Gerät den Austritt verarbeitet hat (Unix-Sekunden). Ihre Nachrichten
     * werden nur kurz danach angenommen, damit niemand Nachrichten später auf „vor dem Austritt“ zurückdatiert (N3).
     */
    val leftSeen: Map<String, Long> = emptyMap(),
) {
    val gid get() = state.gid
    fun toJson(): JSONObject = JSONObject()
        .put("genesis", genesis.toJson()).put("state", state.event.toJson())
        .apply { prev?.let { put("prev", it.event.toJson()) } }
        .put("ok", accepted).put("removed", removed)
        .put("left", JSONObject(left as Map<*, *>))
        .put("leftSeen", JSONObject(leftSeen as Map<*, *>))
        .put("chain", JSONArray().apply { chain.forEach { put(it.event.toJson()) } })

    companion object {
        /** Ohne gespeicherte Kette ist nur ein vom Ersteller signierter Zustand ein eigener Nachweis. */
        fun defaultChain(state: GroupState): List<GroupState> =
            if (state.signer == state.creator) listOf(state) else emptyList()

        fun fromJson(o: JSONObject): GroupEntry? {
            val genesis = Event.fromJson(o.getJSONObject("genesis"))
            val state = GroupRules.parse(Event.fromJson(o.getJSONObject("state"))) ?: return null
            val prev = o.optJSONObject("prev")?.let { GroupRules.parse(Event.fromJson(it)) }
            val left = o.optJSONObject("left")?.let { l -> l.keys().asSequence().associateWith { l.getLong(it) } } ?: emptyMap()
            val leftSeen = o.optJSONObject("leftSeen")?.let { l -> l.keys().asSequence().associateWith { l.getLong(it) } } ?: emptyMap()
            // Gespeicherte Kette nur übernehmen, wenn sie sich erneut prüfen lässt und bei [state] endet.
            val stored = o.optJSONArray("chain")?.let { a -> (0 until a.length()).mapNotNull { GroupRules.parse(Event.fromJson(a.getJSONObject(it))) } }
            val chain = stored?.takeIf { c ->
                c.isNotEmpty() && c.last().id == state.id && c.first().signer == c.first().creator &&
                    c.zipWithNext().all { (p, n) -> GroupRules.validateTransition(p, n) }
            } ?: defaultChain(state)
            return GroupEntry(state, genesis, prev, o.optBoolean("ok"), o.optBoolean("removed"), left, chain, leftSeen)
        }
    }
}

/**
 * Lokaler, verschlüsselter Cache für Kontakte und Nachrichten. Die maßgebliche Kopie liegt
 * verschlüsselt (Gift-Wrap) auf den dezentralen Relays und wird bei jedem Login neu synchronisiert.
 *
 * Speicherung (ab Format 3, N5): Kontakte, Gruppen und Einstellungen in einer Datei ([fileName]), die Nachrichten
 * je Chat in Blöcken ([MessageChunks]). Geschrieben werden nur geänderte Blöcke; vorher wurde bei jeder Änderung
 * (und jede Minute) der gesamte Verlauf aller Chats neu verschlüsselt.
 */
class ChatStore(private val ctx: Context, owner: String, private val scope: CoroutineScope) {
    private val fileName = "chats_${owner.take(16)}.json"
    private val chunkPrefix = "msg_${owner.take(16)}_"

    /** Geräteeigenes Salz für Blockgrenzen und -namen (in der verschlüsselten Hauptdatei). */
    private var salt: ByteArray = randomBytes(32)

    /** Chats, deren Blöcke neu geschrieben werden müssen; [metaDirty]: die Hauptdatei. Geschützt durch [dirtyLock]. */
    private val dirtyPeers = HashSet<String>()
    private var metaDirty = false
    private val dirtyLock = Any()

    /** Zuletzt geschriebene Blöcke je Chat, und Blöcke, die erst nach dem Schreiben der Hauptdatei weg dürfen. */
    private val savedChunks = HashMap<String, List<MessageChunks.Chunk>>()
    private val obsoleteChunks = LinkedHashSet<String>()
    private val saveLock = Any()

    private val _contacts = MutableStateFlow<Map<String, Contact>>(emptyMap())
    val contacts: StateFlow<Map<String, Contact>> = _contacts
    private val _messages = MutableStateFlow<Map<String, List<ChatMessage>>>(emptyMap())
    val messages: StateFlow<Map<String, List<ChatMessage>>> = _messages

    @Volatile var lastSync: Long = 0L
        private set
    @Volatile var totpSecret: String? = null
        private set

    /**
     * IDs gelöschter Nachrichten. Die verschlüsselten Kopien bleiben auf den Relays liegen und kämen bei
     * der nächsten Synchronisierung sonst wieder zurück. Begrenzt, älteste Einträge fallen zuerst heraus.
     */
    private val deleted = LinkedHashSet<String>()
    /** Vom Chatpartner „für alle“ gelöscht: gilt nur für seine eigenen Nachrichten, nie für unsere. */
    private val deletedByPeer = LinkedHashSet<String>()

    /** Blockierte Absender: Von ihnen wird nichts mehr angenommen (auch keine neuen Nachrichtenanfragen). */
    private val _blocked = MutableStateFlow<Set<String>>(emptySet())

    /**
     * Nur lokale Anzeigenamen (Umbenennen). Werden nie gesendet – auch nicht verschlüsselt im Konto-Event –
     * und gelten daher nur auf diesem Gerät.
     */
    private val _aliases = MutableStateFlow<Map<String, String>>(emptyMap())
    val aliases: StateFlow<Map<String, String>> = _aliases

    /**
     * Übernommene Kontoumzüge (H1): alte ID -> (neue ID, Zeitpunkt der Übernahme). Ältere Nachrichten der alten ID
     * (z. B. bei der nächsten Synchronisierung erneut geladen) gehören in den Chat der neuen ID.
     */
    private val _moved = MutableStateFlow<Map<String, Pair<String, Long>>>(emptyMap())

    private val _groups = MutableStateFlow<Map<String, GroupEntry>>(emptyMap())
    val groups: StateFlow<Map<String, GroupEntry>> = _groups
    /** Gelöschte bzw. abgelehnte Gruppen: Kopien vom Netzwerk sollen sie nicht wiederherstellen. */
    private val deletedGroups = LinkedHashSet<String>()
    val blocked: StateFlow<Set<String>> = _blocked

    private var saveJob: Job? = null

    init {
        load()
    }

    private fun load() {
        val o = SecureFiles.readJson(ctx, fileName) ?: return
        o.optString("salt").takeIf { it.length == 64 }?.let { salt = it.hexToBytes() } ?: run { metaDirty = true }
        lastSync = o.optLong("lastSync")
        totpSecret = o.optString("totp").takeIf { it.isNotEmpty() }
        synchronized(deleted) {
            o.optJSONArray("deleted")?.strings()?.let { deleted.addAll(it) }
            o.optJSONArray("deletedByPeer")?.strings()?.let { deletedByPeer.addAll(it) }
        }
        _blocked.value = o.optJSONArray("blocked")?.strings()?.toSet() ?: emptySet()
        _groups.value = o.optJSONArray("groups")?.objects()
            ?.mapNotNull { try { GroupEntry.fromJson(it) } catch (e: Exception) { null } }
            ?.associateBy { it.gid } ?: emptyMap()
        synchronized(deleted) { o.optJSONArray("deletedGroups")?.strings()?.let { deletedGroups.addAll(it) } }
        _aliases.value = o.optJSONObject("aliases")?.let { a -> a.keys().asSequence().associateWith { a.getString(it) } } ?: emptyMap()
        _moved.value = o.optJSONObject("moved")?.let { mv ->
            mv.keys().asSequence().mapNotNull { k ->
                mv.optJSONObject(k)?.let { e -> k to (e.getString("to") to e.getLong("at")) }
            }.toMap()
        } ?: emptyMap()
        // Ab Version 2 gibt es „ungelesen“. Ältere Verläufe gelten als gelesen, sonst wäre alles plötzlich neu.
        val legacy = o.optInt("v", 1) < 2
        _contacts.value = o.optJSONArray("contacts")?.objects()
            ?.map { Contact.fromJson(it) }?.associateBy { it.pubHex } ?: emptyMap()
        val single = o.optJSONArray("messages")
        if (single != null) {
            // Format bis 2: alle Nachrichten in der Hauptdatei. Beim nächsten Speichern in Blöcke aufteilen.
            _messages.value = single.objects()
                .map { ChatMessage.fromJson(it) }
                .map { if (legacy && it.status == MsgStatus.RECEIVED) it.copy(status = MsgStatus.READ) else it }
                .groupBy { it.peer }
                .mapValues { (_, v) -> v.sortedBy { it.createdAt } }
            synchronized(dirtyLock) {
                dirtyPeers.addAll(_messages.value.keys)
                metaDirty = true
            }
        } else {
            _messages.value = loadChunks(o.optJSONObject("chunks"))
        }
        removeOrphanChunks()
    }

    private fun loadChunks(index: JSONObject?): Map<String, List<ChatMessage>> {
        if (index == null) return emptyMap()
        val out = HashMap<String, List<ChatMessage>>()
        for (peer in index.keys()) {
            val chunks = index.getJSONArray(peer).strings().map { name ->
                val msgs = try {
                    SecureFiles.readJson(ctx, name)?.optJSONArray("m")?.objects()?.map { ChatMessage.fromJson(it) }
                } catch (e: io.github.eiji_der_sonnige.conversa.crypto.VaultLockedException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                if (msgs == null) {
                    // Fehlender oder beschädigter Block: Rest behalten, Verzeichnis beim nächsten Speichern bereinigen.
                    AppLog.w(TAG, "Nachrichtenblock nicht lesbar")
                    synchronized(dirtyLock) { dirtyPeers.add(peer) }
                }
                MessageChunks.Chunk(name, msgs.orEmpty())
            }
            savedChunks[peer] = chunks.filter { it.msgs.isNotEmpty() }
            val all = chunks.flatMap { it.msgs }.filter { it.peer == peer }.sortedBy { it.createdAt }
            if (all.isNotEmpty()) out[peer] = all
        }
        return out
    }

    /** Blöcke, auf die nichts mehr verweist (z. B. nach einem Absturz mitten im Speichern). */
    private fun removeOrphanChunks() {
        val referenced = savedChunks.values.flatten().map { it.name }.toSet()
        SecureFiles.list(ctx, chunkPrefix).filter { it !in referenced }.forEach { SecureFiles.delete(ctx, it) }
    }

    private fun save() = synchronized(saveLock) {
        val (peers, meta) = synchronized(dirtyLock) {
            val p = dirtyPeers.toList()
            dirtyPeers.clear()
            val m = metaDirty
            metaDirty = false
            p to m
        }
        try {
            saveChunks(peers, meta)
        } catch (e: Exception) {
            // Beim nächsten Mal erneut versuchen.
            synchronized(dirtyLock) {
                dirtyPeers.addAll(peers)
                metaDirty = true
            }
            throw e
        }
    }

    private fun saveChunks(peers: List<String>, meta: Boolean) {
        val all = _messages.value
        var indexChanged = false
        for (peer in peers) {
            val list = all[peer].orEmpty()
            val old = savedChunks[peer].orEmpty()
            val new = if (list.isEmpty()) emptyList() else MessageChunks.split(chunkPrefix, salt, peer, list)
            val oldByName = old.associateBy { it.name }
            for (c in new) {
                if (oldByName[c.name]?.msgs != c.msgs) {
                    SecureFiles.writeJson(ctx, c.name, JSONObject().put("m", JSONArray().apply { c.msgs.forEach { put(it.toJson()) } }))
                }
            }
            val newNames = new.map { it.name }
            if (newNames != old.map { it.name }) {
                indexChanged = true
                obsoleteChunks.addAll(old.map { it.name } - newNames.toSet())
                obsoleteChunks.removeAll(newNames.toSet())
            }
            if (new.isEmpty()) savedChunks.remove(peer) else savedChunks[peer] = new
        }
        if (meta || indexChanged) writeMeta()
        // Alte Blöcke erst löschen, wenn die Hauptdatei ohne sie wirklich geschrieben ist (sonst Datenverlust).
        if (obsoleteChunks.isNotEmpty() && !SecureFiles.isPending(fileName)) {
            obsoleteChunks.forEach { SecureFiles.delete(ctx, it) }
            obsoleteChunks.clear()
        }
    }

    private fun writeMeta() {
        val o = JSONObject()
            .put("v", 3)
            .put("salt", salt.toHex())
            .put("lastSync", lastSync)
            .put("deleted", JSONArray().apply { synchronized(deleted) { deleted.forEach { put(it) } } })
            .put("deletedByPeer", JSONArray().apply { synchronized(deleted) { deletedByPeer.forEach { put(it) } } })
            .put("totp", totpSecret ?: "")
            .put("blocked", JSONArray(_blocked.value.toList()))
            .put("aliases", JSONObject(_aliases.value as Map<*, *>))
            .put("moved", movedJson())
            .put("groups", JSONArray().apply { _groups.value.values.forEach { put(it.toJson()) } })
            .put("deletedGroups", JSONArray().apply { synchronized(deleted) { deletedGroups.forEach { put(it) } } })
            .put("contacts", JSONArray().apply { _contacts.value.values.forEach { put(it.toJson()) } })
            .put("chunks", JSONObject().apply {
                savedChunks.forEach { (peer, chunks) -> put(peer, JSONArray(chunks.map { it.name })) }
            })
        SecureFiles.writeJson(ctx, fileName, o)
    }

    /** Merkt Änderungen vor: [peer] = Nachrichten dieses Chats, [meta] = Kontakte, Gruppen, Einstellungen usw. */
    private fun scheduleSave(peer: String? = null, meta: Boolean = peer == null) {
        synchronized(dirtyLock) {
            if (peer != null) dirtyPeers.add(peer)
            if (meta) metaDirty = true
        }
        synchronized(this) {
            saveJob?.cancel()
            saveJob = scope.launch {
                delay(400)
                save()
            }
        }
    }

    fun setLastSync(ts: Long) {
        lastSync = ts
        scheduleSave()
    }

    fun setTotp(secret: String?) {
        totpSecret = secret
        scheduleSave()
    }

    fun upsertContact(c: Contact) {
        _contacts.update { it + (c.pubHex to c) }
        scheduleSave()
    }

    fun isBlocked(pub: String) = pub in _blocked.value

    fun putGroup(e: GroupEntry) {
        _groups.update { it + (e.gid to e) }
        scheduleSave()
    }

    fun isGroupDeleted(gid: String) = synchronized(deleted) { gid in deletedGroups }

    /** Entfernt eine Gruppe samt Nachrichten; mit [tombstone] wird sie auch künftig ignoriert. */
    fun removeGroup(gid: String, tombstone: Boolean) {
        _groups.update { it - gid }
        _messages.update { it - groupChatKey(gid) }
        _aliases.update { it - groupChatKey(gid) }
        if (tombstone) synchronized(deleted) {
            deletedGroups.add(gid)
            while (deletedGroups.size > MAX_DELETED_GROUPS) deletedGroups.remove(deletedGroups.first())
        }
        scheduleSave(groupChatKey(gid), meta = true)
    }

    fun pendingInviteCount(): Int = _groups.value.values.count { !it.accepted && !it.removed }

    /** Lokaler Anzeigename; leer = zurück zum ursprünglichen Namen. */
    fun setAlias(pub: String, name: String?) {
        val n = name?.trim()?.take(MAX_NAME)
        _aliases.update { if (n.isNullOrEmpty()) it - pub else it + (pub to n) }
        scheduleSave()
    }

    /** Blockiert einen Absender und entfernt seinen Chat. */
    fun block(pub: String) {
        _blocked.update { (it + pub).toList().takeLast(MAX_BLOCKED).toSet() }
        removeContact(pub)
    }

    fun unblock(pub: String) {
        _blocked.update { it - pub }
        scheduleSave()
    }

    /** Übernimmt Sperren von einem anderen Gerät (Konto-Daten). */
    fun mergeBlocked(pubs: Collection<String>) {
        if (pubs.isEmpty()) return
        _blocked.update { (it + pubs).toList().takeLast(MAX_BLOCKED).toSet() }
        _contacts.value.keys.filter { it in pubs }.forEach { removeContact(it) }
        scheduleSave()
    }

    /** Anzahl offener Nachrichtenanfragen (noch nicht angenommene Absender). */
    fun pendingRequestCount(): Int = _contacts.value.values.count { !it.accepted }

    fun messageCount(peer: String): Int = _messages.value[peer]?.size ?: 0

    fun removeContact(pub: String) {
        _contacts.update { it - pub }
        _messages.update { it - pub }
        _aliases.update { it - pub }
        scheduleSave(pub, meta = true)
    }

    /**
     * Kontoumzug eines Kontakts übernommen (H1): Chat, lokaler Name und Kontakt wandern von [oldPub] zu [newPub].
     * Nachrichten, die schon von der neuen ID kamen (z. B. als Anfrage), werden zusammengeführt.
     */
    fun moveChat(oldPub: String, newPub: String) {
        val old = _contacts.value[oldPub] ?: return
        _messages.update { all ->
            val merged = (all[newPub].orEmpty() + all[oldPub].orEmpty().map { it.copy(peer = newPub) })
                .distinctBy { it.id }.sortedBy { it.createdAt }
            (all - oldPub).let { if (merged.isEmpty()) it else it + (newPub to merged) }
        }
        _aliases.update { a -> a[oldPub]?.let { (a - oldPub) + (newPub to it) } ?: a }
        _contacts.update { (it - oldPub) + (newPub to Contact(newPub, old.name, accepted = true)) }
        _moved.update { (it + (oldPub to (newPub to Event.now()))).entries.toList().takeLast(MAX_BLOCKED).associate { e -> e.key to e.value } }
        synchronized(dirtyLock) {
            dirtyPeers.add(oldPub)
            dirtyPeers.add(newPub)
        }
        scheduleSave()
    }

    /** Übernommene Umzüge für das Konto-Event (gelten so auch auf weiteren Geräten). */
    fun movedJson(): JSONObject = JSONObject().apply {
        _moved.value.forEach { (old, v) -> put(old, JSONObject().put("to", v.first).put("at", v.second)) }
    }

    /**
     * Übernimmt Umzüge von einem anderen Gerät (Konto-Event). Schon entstandene Anfragen der alten IDs (Nachrichten
     * kamen vor dem Konto-Event an) werden in den Chat der neuen ID verschoben.
     */
    fun mergeMoved(o: JSONObject) {
        val incoming = o.keys().asSequence().mapNotNull { k ->
            val e = o.optJSONObject(k) ?: return@mapNotNull null
            val to = e.optString("to")
            if (!HEX64_RE.matches(k) || !HEX64_RE.matches(to) || k == to) null else k to (to to e.optLong("at"))
        }.toMap()
        val added = incoming.filterKeys { it !in _moved.value }
        if (added.isEmpty()) return
        _moved.update { (it + added).entries.toList().takeLast(MAX_BLOCKED).associate { e -> e.key to e.value } }
        for (old in added.keys) {
            val c = _contacts.value[old] ?: continue
            if (c.accepted) continue // hier noch als Kontakt geführt: Entscheidung dieses Geräts nicht übergehen
            val msgs = _messages.value[old].orEmpty()
            val (move, keep) = msgs.partition { movedChat(old, it.createdAt) != null }
            if (move.isEmpty()) continue
            _messages.update { all ->
                var next = all - old
                if (keep.isNotEmpty()) next = next + (old to keep)
                move.groupBy { movedChat(old, it.createdAt)!! }.forEach { (target, list) ->
                    next = next + (target to (next[target].orEmpty() + list.map { it.copy(peer = target) })
                        .distinctBy { it.id }.sortedBy { it.createdAt })
                    synchronized(dirtyLock) { dirtyPeers.add(target) }
                }
                next
            }
            if (keep.isEmpty()) _contacts.update { it - old }
            synchronized(dirtyLock) { dirtyPeers.add(old) }
        }
        scheduleSave()
    }

    /**
     * Chat für Nachrichten einer alten ID nach übernommenem Umzug: nur für Nachrichten bis zur Übernahme. Folgt
     * auch mehreren Umzügen hintereinander (A -> B -> C).
     */
    fun movedChat(pub: String, createdAt: Long): String? {
        val moved = _moved.value
        var current = pub
        repeat(MAX_MOVE_HOPS) {
            val to = moved[current]?.takeIf { createdAt <= it.second }?.first ?: return current.takeIf { it != pub }
            current = to
        }
        return current.takeIf { it != pub }
    }

    private fun isDeleted(m: ChatMessage): Boolean =
        synchronized(deleted) { m.id in deleted || (!m.fromMe && "${m.peer}:${m.id}" in deletedByPeer) }

    /**
     * Fügt hinzu oder aktualisiert; liefert true, wenn die Nachricht neu war. Gelöschte Nachrichten werden
     * ignoriert. Bei einer bereits bekannten Nachricht bleibt der höhere Status erhalten.
     */
    fun upsertMessage(m: ChatMessage): Boolean {
        if (isDeleted(m)) return false
        var isNew = false
        _messages.update { all ->
            val list = all[m.peer].orEmpty()
            val idx = list.indexOfFirst { it.id == m.id }
            val newList = if (idx >= 0) {
                val old = list[idx]
                list.toMutableList().also { it[idx] = m.copy(status = old.status.merge(m.status)) }
            } else {
                isNew = true
                // Einsortieren statt jedes Mal den ganzen Chat zu sortieren: hinter allen mit gleicher oder früherer
                // Zeit (wie die stabile Sortierung vorher).
                var lo = 0
                var hi = list.size
                while (lo < hi) {
                    val mid = (lo + hi) ushr 1
                    if (list[mid].createdAt <= m.createdAt) lo = mid + 1 else hi = mid
                }
                ArrayList<ChatMessage>(list.size + 1).apply { addAll(list); add(lo, m) }
            }
            all + (m.peer to newList)
        }
        scheduleSave(m.peer)
        return isNew
    }

    fun removeMessage(peer: String, id: String) {
        _messages.update { all -> all + (peer to all[peer].orEmpty().filterNot { it.id == id }) }
        scheduleSave(peer)
    }

    /**
     * Löscht Nachrichten dauerhaft (auch künftige Kopien vom Netzwerk). [onlyFromPeer]: nur Nachrichten,
     * die der Chatpartner selbst geschrieben hat – er darf „für alle“ nur seine eigenen löschen.
     * Liefert die tatsächlich entfernten Nachrichten (z. B. um zwischengespeicherte Medien zu löschen).
     */
    fun deleteMessages(peer: String, ids: Collection<String>, onlyFromPeer: Boolean): List<ChatMessage> {
        var removed: List<ChatMessage> = emptyList()
        _messages.update { all ->
            val list = all[peer].orEmpty()
            val hit = list.filter { it.id in ids && (!onlyFromPeer || !it.fromMe) }
            removed = hit
            val hitIds = hit.map { it.id }.toSet()
            all + (peer to list.filterNot { it.id in hitIds })
        }
        // Auch noch nicht vorhandene IDs merken: Bei einer Neuanmeldung kann die Löschung vor der Nachricht
        // selbst ankommen.
        synchronized(deleted) {
            // Löschungen eines Partners gelten nur in seinem eigenen Chat.
            val target = if (onlyFromPeer) deletedByPeer else deleted
            target.addAll(if (onlyFromPeer) ids.map { "$peer:$it" } else ids)
            while (target.size > MAX_DELETED) target.remove(target.first())
        }
        scheduleSave(peer, meta = true) // Lösch-IDs stehen in der Hauptdatei
        return removed
    }

    /** Ändert den Status; nur „Hochstufen“ (FAILED nur aus SENDING heraus). */
    fun updateStatus(peer: String, id: String, status: MsgStatus) {
        _messages.update { all ->
            val list = all[peer] ?: return@update all
            all + (peer to list.map {
                when {
                    it.id != id -> it
                    status == MsgStatus.FAILED -> if (it.status == MsgStatus.SENDING) it.copy(status = status) else it
                    else -> it.copy(status = it.status.merge(status))
                }
            })
        }
        scheduleSave(peer)
    }

    /** Markiert alle ungelesenen empfangenen Nachrichten eines Chats als gelesen und liefert sie. */
    fun markRead(peer: String): List<ChatMessage> {
        var unread: List<ChatMessage> = emptyList()
        _messages.update { all ->
            val list = all[peer] ?: return@update all
            unread = list.filter { !it.fromMe && it.status == MsgStatus.RECEIVED }
            if (unread.isEmpty()) all
            else all + (peer to list.map { if (!it.fromMe && it.status == MsgStatus.RECEIVED) it.copy(status = MsgStatus.READ) else it })
        }
        if (unread.isNotEmpty()) scheduleSave(peer)
        return unread
    }

    fun flush() {
        synchronized(this) { saveJob?.cancel() }
        save()
    }

    companion object {
        private const val TAG = "ChatStore"
        private const val MAX_DELETED = 20_000
        const val MAX_NAME = 64
        private const val MAX_DELETED_GROUPS = 1000
        private const val MAX_BLOCKED = 1000
        private const val MAX_MOVE_HOPS = 8
        private val HEX64_RE = Regex("^[0-9a-f]{64}$")
    }
}
