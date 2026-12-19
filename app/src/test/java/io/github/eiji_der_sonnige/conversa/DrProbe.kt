package io.github.eiji_der_sonnige.conversa

import io.github.eiji_der_sonnige.conversa.crypto.AccountMove
import io.github.eiji_der_sonnige.conversa.crypto.DoubleRatchet
import io.github.eiji_der_sonnige.conversa.crypto.Npub
import io.github.eiji_der_sonnige.conversa.crypto.PreKeyBundle
import io.github.eiji_der_sonnige.conversa.crypto.Secp256k1
import io.github.eiji_der_sonnige.conversa.crypto.hexToBytes
import io.github.eiji_der_sonnige.conversa.crypto.sha256
import io.github.eiji_der_sonnige.conversa.crypto.toHex
import io.github.eiji_der_sonnige.conversa.nostr.Event
import io.github.eiji_der_sonnige.conversa.nostr.GiftWrap
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume
import org.junit.Test
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Manuelle Ende-zu-Ende-Probe für Forward Secrecy (nur mit -Pdr.probe=<phase>): Gegenstelle „B“ auf der JVM,
 * die über echte Relays mit einer App-Instanz („A“, Schalter an) spricht.
 *  - pub:  zeigt Bs npub (in der App als Kontakt anlegen)
 *  - send: holt As Bundle, beginnt ggf. eine Session und sendet -Pdr.text (Ziel: -Pdr.peer = npub/hex von A)
 *  - sendlegacy: sendet -Pdr.text per NIP-44 (wie eine App ohne Forward Secrecy)
 *  - recv: holt Gift Wraps an B, entschlüsselt sie (Legacy bzw. mit der gespeicherten Session) und gibt sie aus
 *  - bundle: zeigt, ob A ein Bundle veröffentlicht hat
 *  - grpok / grpfwd / grpforge / grpold: Gruppeneinladungen an A (M7): gültige Kette (vom jeweiligen Signierer bzw.
 *    vom Einladenden weitergeleitet), Fälschung eines Nicht-Admins, Einladung ohne Kette wie von App-Version 1.4.x.
 *    Erwartet: „M7-ok“ und „M7-fwd“ erscheinen in der App, die anderen nicht.
 *  - grpcheck: liest an C gesendete Gruppenzustände und prüft die mitgeschickte Kette (A als einladender Admin)
 *  - move: B meldet A einen Kontoumzug auf B2 (H1); movesend: sendet -Pdr.text als B2 (NIP-44)
 *  - move2 / move3: weitere Umzüge B2 -> B3 bzw. B3 -> B4 (z. B. um die Übernahme erneut zu prüfen)
 *  - movesend mit -Pdr.as=b3 usw.: sendet als dieser Schlüssel (Standard b2)
 *  - recv zeigt auch Umzugsmeldungen von A samt Prüfung der Signatur; -Pdr.as=b2 liest als B2 (nur NIP-44)
 * Der Ratchet-State von B liegt in app/build/dr-probe/.
 */
class DrProbe {
    private val relays = listOf("wss://relay.damus.io", "wss://nos.lol", "wss://relay.primal.net")
    private val http = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()
    private val bPriv = sha256("conversa-dr-probe-b".toByteArray())
    private val bPub = Secp256k1.pubKeyXOnly(bPriv).toHex()
    private val dir = File("build/dr-probe").apply { mkdirs() }
    private val stateFile = File(dir, "state.bin")

    @Test
    fun probe() {
        val phase = System.getProperty("dr.probe") ?: "false"
        Assume.assumeTrue(phase != "false")
        when (phase) {
            "pub" -> println("PROBE B npub=${Npub.encode(bPub)} hex=$bPub")
            "send" -> send(peerHex(), System.getProperty("dr.text").orEmpty().ifEmpty { "probe" })
            "sendlegacy" -> sendLegacy(peerHex(), System.getProperty("dr.text").orEmpty().ifEmpty { "probe" })
            "bundle" -> println("PROBE Bundle: " + (fetchBundleEvent(peerHex())?.let { if (it.content.isBlank()) "zurückgezogen" else "vorhanden" } ?: "keins"))
            "recv" -> recv(peerHex())
            "grpok", "grpforge", "grpold", "grpfwd" -> groupInvite(phase, peerHex())
            "grpcheck" -> groupCheck()
            "grpadmin" -> groupMakeAdmin(peerHex())
            "rmsetup" -> removalSetup(peerHex())
            "rmforge", "rmreal" -> removalNotice(phase, peerHex())
            "move" -> announceMove(peerHex())
            "move2", "move3" -> {
                val (from, to) = if (phase == "move2") key("b2") to key("b3") else key("b3") to key("b4")
                val tags = listOf(listOf("p", peerHex()), listOf("moved", pubOf(to)), listOf("sig", AccountMove.sign(to, pubOf(from))))
                publish(GiftWrap.wrap(GiftWrap.rumor(pubOf(from), GiftWrap.KIND_MOVED, tags, ""), from, peerHex()))
                println("PROBE Umzug gemeldet: ${Npub.encode(pubOf(from))} -> ${Npub.encode(pubOf(to))}")
            }
            "movesend" -> {
                val b2 = key(System.getProperty("dr.as").orEmpty().ifEmpty { "b2" })
                val text = System.getProperty("dr.text").orEmpty().ifEmpty { "probe-b2" }
                publish(GiftWrap.wrap(GiftWrap.rumor(pubOf(b2), GiftWrap.KIND_CHAT, listOf(listOf("p", peerHex())), text), b2, peerHex()))
                println("PROBE gesendet als B2 (${Npub.encode(pubOf(b2))}): $text")
            }
            else -> error("Unbekannte Phase $phase")
        }
    }

    // ------------------------------------------------------------------ Kontoumzug (H1)

    /** Wie recv, aber für einen beliebigen Schlüssel und nur NIP-44 (z. B. B2 nach dem Umzug). */
    private fun recvLegacy(priv: ByteArray, peer: String) {
        val me = pubOf(priv)
        val wraps = query(JSONObject().put("kinds", JSONArray().put(GiftWrap.KIND_WRAP))
            .put("#p", JSONArray().put(me)).put("since", Event.now() - 3 * 24 * 3600))
        for (w in wraps) {
            val seal = GiftWrap.openSeal(w, priv) ?: continue
            val r = GiftWrap.openLegacy(seal, priv) ?: continue
            if (seal.pubkey != peer && r.kind != GiftWrap.KIND_MOVED) continue
            println("PROBE an ${Npub.encode(me).take(16)} von ${Npub.encode(seal.pubkey).take(16)} kind=${r.kind}: ${r.content}")
            if (r.kind == GiftWrap.KIND_MOVED) {
                val to = r.tag("moved").orEmpty()
                println("PROBE UMZUG von ${Npub.encode(r.pubkey)} nach ${Npub.encode(to)} gültig=${AccountMove.verify(r.pubkey, to, r.tag("sig").orEmpty())}")
            }
        }
        println("PROBE ${wraps.size} Wraps an ${Npub.encode(me)}")
    }

    private fun announceMove(peer: String) {
        val b2 = key("b2")
        val tags = listOf(listOf("p", peer), listOf("moved", pubOf(b2)), listOf("sig", AccountMove.sign(b2, bPub)))
        publish(GiftWrap.wrap(GiftWrap.rumor(bPub, GiftWrap.KIND_MOVED, tags, ""), bPriv, peer))
        println("PROBE Umzug gemeldet: B -> B2 ${Npub.encode(pubOf(b2))}")
    }

    // ------------------------------------------------------------------ Gruppen (M7)

    private fun key(name: String) = sha256("conversa-dr-probe-$name".toByteArray())
    private fun pubOf(k: ByteArray) = Secp256k1.pubKeyXOnly(k).toHex()
    private val dPriv = key("d")
    private val mPriv = key("m")
    private val cPriv = key("c")
    private val groupFile = File(dir, "group.json")

    /** Gruppenzustand als Rumor (Kind 25070), vom Signierer des Zustands selbst verschickt (wie die App). */
    private fun sendControl(signer: ByteArray, state: Event, genesis: Event, to: String, gid: String) {
        val content = JSONObject().put("state", state.toJson()).put("genesis", genesis.toJson())
        val rumor = GiftWrap.rumor(pubOf(signer), 25070, listOf(listOf("g", gid)), content.toString())
        publish(GiftWrap.wrap(rumor, signer, to))
    }

    private fun groupInvite(phase: String, a: String) {
        val rules = io.github.eiji_der_sonnige.conversa.core.GroupRules
        val b = pubOf(bPriv); val d = pubOf(dPriv); val m = pubOf(mPriv)
        when (phase) {
            "grpok" -> {
                // B gründet mit D, ernennt D zum Admin (Anker), D lädt A ein und schickt die Kette.
                val gEv = rules.genesis(bPriv, b, "M7-ok", listOf(d))
                val g = rules.parse(gEv)!!
                val s1Ev = rules.next(bPriv, g, admins = setOf(b, d))
                val s1 = rules.parse(s1Ev)!!
                val s2Ev = rules.next(dPriv, s1, members = s1.members + a)
                sendControl(bPriv, s1Ev, gEv, a, g.gid)
                sendControl(dPriv, s2Ev, gEv, a, g.gid)
                groupFile.writeText(JSONObject().put("gid", g.gid).put("genesis", gEv.toJson())
                    .put("states", JSONArray().put(s1Ev.toJson()).put(s2Ev.toJson())).toString())
                println("PROBE M7-ok gesendet (Kette s1 von B, s2 von D), gid=${g.gid}")
            }
            "grpfwd" -> {
                // Wie die App: Der Einladende (D) leitet die ganze Kette weiter, auch den von B signierten Anker.
                val gEv = rules.genesis(bPriv, b, "M7-fwd", listOf(d))
                val g = rules.parse(gEv)!!
                val s1Ev = rules.next(bPriv, g, admins = setOf(b, d))
                val s2Ev = rules.next(dPriv, rules.parse(s1Ev)!!, members = rules.parse(s1Ev)!!.members + a)
                sendControl(dPriv, s1Ev, gEv, a, g.gid)
                sendControl(dPriv, s2Ev, gEv, a, g.gid)
                println("PROBE M7-fwd gesendet (D leitet s1 von B weiter), gid=${g.gid}")
            }
            "grpforge" -> {
                // M ist einfaches Mitglied und fälscht einen Zustand mit sich als Admin.
                val gEv = rules.genesis(bPriv, b, "M7-forged", listOf(m))
                val g = rules.parse(gEv)!!
                val forged = rules.next(mPriv, g, members = g.members + a, admins = g.admins + m)
                sendControl(mPriv, forged, gEv, a, g.gid)
                println("PROBE M7-forged gesendet (Fälschung durch Nicht-Admin), gid=${g.gid}")
            }
            "grpold" -> {
                // Gültige Einladung, aber wie App 1.4.x nur der letzte Zustand ohne Kette.
                val gEv = rules.genesis(bPriv, b, "M7-old", listOf(d))
                val g = rules.parse(gEv)!!
                val s1 = rules.parse(rules.next(bPriv, g, admins = setOf(b, d)))!!
                val s2Ev = rules.next(dPriv, s1, members = s1.members + a)
                sendControl(dPriv, s2Ev, gEv, a, g.gid)
                println("PROBE M7-old gesendet (nur letzter Zustand), gid=${g.gid}")
            }
        }
    }

    /** Gründer B ernennt A in „M7-ok“ zum Admin (Zustand s3), damit A selbst einladen kann. */
    private fun groupMakeAdmin(a: String) {
        val rules = io.github.eiji_der_sonnige.conversa.core.GroupRules
        val o = JSONObject(groupFile.readText())
        val gEv = Event.fromJson(o.getJSONObject("genesis"))
        val states = o.getJSONArray("states")
        val last = rules.parse(Event.fromJson(states.getJSONObject(states.length() - 1)))!!
        val s3Ev = rules.next(bPriv, last, admins = last.admins + a)
        sendControl(bPriv, s3Ev, gEv, a, last.gid)
        groupFile.writeText(o.put("states", states.put(s3Ev.toJson())).toString())
        println("PROBE A ist jetzt Admin in M7-ok (s3 von B)")
    }

    private val rmFile = File(dir, "rm.json")

    /** N10: B gründet „N10-rm“ mit D (einfaches Mitglied) und A. */
    private fun removalSetup(a: String) {
        val rules = io.github.eiji_der_sonnige.conversa.core.GroupRules
        val gEv = rules.genesis(bPriv, pubOf(bPriv), "N10-rm", listOf(pubOf(dPriv), a))
        val g = rules.parse(gEv)!!
        sendControl(bPriv, gEv, gEv, a, g.gid)
        rmFile.writeText(JSONObject().put("gid", g.gid).toString())
        println("PROBE N10-rm gegründet, gid=${g.gid}")
    }

    /** N10: Meldung „entfernt“ an A – gefälscht von D (kein Admin) oder echt vom Gründer B. */
    private fun removalNotice(phase: String, a: String) {
        val gid = JSONObject(rmFile.readText()).getString("gid")
        val signer = if (phase == "rmforge") dPriv else bPriv
        val rumor = GiftWrap.rumor(pubOf(signer), 25073, listOf(listOf("g", gid)), JSONObject().put("seq", 1).toString())
        publish(GiftWrap.wrap(rumor, signer, a))
        println("PROBE Meldung entfernt an A gesendet (${if (phase == "rmforge") "gefälscht von D" else "vom Gründer B"})")
    }

    /** Was hat A (als Admin) beim Einladen von C mitgeschickt, und lässt sich die Kette prüfen? */
    private fun groupCheck() {
        val rules = io.github.eiji_der_sonnige.conversa.core.GroupRules
        val c = pubOf(cPriv)
        println("PROBE C npub=${Npub.encode(c)}")
        val wraps = query(JSONObject().put("kinds", JSONArray().put(GiftWrap.KIND_WRAP))
            .put("#p", JSONArray().put(c)).put("since", Event.now() - 3 * 24 * 3600))
        val byGid = HashMap<String, Pair<io.github.eiji_der_sonnige.conversa.core.GroupState, MutableList<io.github.eiji_der_sonnige.conversa.core.GroupState>>>()
        for (w in wraps) {
            val seal = GiftWrap.openSeal(w, cPriv) ?: continue
            val rumor = GiftWrap.openLegacy(seal, cPriv) ?: continue
            if (rumor.kind == 25073) {
                println("PROBE Meldung entfernt von ${seal.pubkey.take(8)}: ${rumor.content} (Gruppe ${rumor.tag("g")?.take(8)})")
                continue
            }
            if (rumor.kind != 25070) continue
            val o = JSONObject(rumor.content)
            val st = rules.parse(Event.fromJson(o.getJSONObject("state"))) ?: continue
            val g = rules.parse(Event.fromJson(o.getJSONObject("genesis"))) ?: continue
            byGid.getOrPut(g.gid) { g to mutableListOf() }.second += st
        }
        for ((gid, v) in byGid) {
            val path = rules.verifiedPath(v.first, v.second)!!
            println("PROBE Gruppe ${v.first.name} gid=${gid.take(8)}: ${v.second.size} Zustände seq=${v.second.map { it.seq }.sorted()}, Pfad seq=${path.map { it.seq }}, " +
                "Anker vom Ersteller=${path.first().signer == path.first().creator}, C Mitglied=${c in path.last().members}")
        }
        if (byGid.isEmpty()) println("PROBE keine Gruppenzustände an C")
    }

    private fun peerHex(): String {
        val p = System.getProperty("dr.peer").orEmpty()
        return if (p.startsWith("npub")) Npub.parse(p)!! else p
    }

    private fun loadState(): DoubleRatchet.RatchetState? =
        if (stateFile.exists()) DoubleRatchet.RatchetState.fromByteArray(stateFile.readBytes()) else null

    private fun saveState(s: DoubleRatchet.RatchetState) = stateFile.writeBytes(s.toByteArray())

    private fun fetchBundleEvent(peer: String): Event? {
        val tag = sha256(peer.hexToBytes(), "conversa-prekeys".toByteArray()).toHex().take(32)
        return query(JSONObject().put("kinds", JSONArray().put(30078)).put("authors", JSONArray().put(peer))
            .put("#d", JSONArray().put(tag)))
            .filter { it.verify() && it.tag("d") == tag }.maxByOrNull { it.createdAt }
    }

    /** Wie eine App ohne Forward Secrecy (NIP-44). */
    private fun sendLegacy(peer: String, text: String) {
        publish(GiftWrap.wrap(GiftWrap.rumor(bPub, GiftWrap.KIND_CHAT, listOf(listOf("p", peer)), text), bPriv, peer))
        println("PROBE gesendet (LEGACY): $text")
    }

    private fun send(peer: String, text: String) {
        val state = loadState() ?: run {
            val tag = sha256(peer.hexToBytes(), "conversa-prekeys".toByteArray()).toHex().take(32)
            val ev = query(JSONObject().put("kinds", JSONArray().put(30078)).put("authors", JSONArray().put(peer))
                .put("#d", JSONArray().put(tag)))
                .filter { it.verify() && it.tag("d") == tag }.maxByOrNull { it.createdAt }
            requireNotNull(ev) { "Kein Bundle von A gefunden (Schalter an?)" }
            require(ev.content.isNotBlank()) { "Bundle zurückgezogen (Schalter aus)" }
            val bundle = PreKeyBundle.fromJson(JSONObject(ev.content))
            println("PROBE Bundle: ${bundle.preKeyIds.size} OTKs, spkId=${bundle.signedPreKeyId}")
            DoubleRatchet.initializeSession(bPriv, bundle).first
        }
        val rumor = GiftWrap.rumor(bPub, GiftWrap.KIND_CHAT, listOf(listOf("p", peer)), text)
        val wrap = GiftWrap.wrap(rumor, bPriv, peer, ratchetState = state)
        saveState(state)
        publish(wrap)
        println("PROBE gesendet (DR, Header=${!state.x3dhEphemeralPubKey.all { it == 0.toByte() }}): $text")
    }

    private fun recv(peer: String) {
        if (System.getProperty("dr.as") == "b2") return recvLegacy(key("b2"), peer)
        val state = loadState()
        val wraps = query(JSONObject().put("kinds", JSONArray().put(GiftWrap.KIND_WRAP))
            .put("#p", JSONArray().put(bPub)).put("since", Event.now() - 3 * 24 * 3600))
        var n = 0
        for (w in wraps) {
            val seal = GiftWrap.openSeal(w, bPriv) ?: continue
            if (seal.pubkey != peer) continue
            val dr = GiftWrap.parseDrSeal(seal)
            val rumor = if (dr == null) GiftWrap.openLegacy(seal, bPriv)?.also {
                    println("PROBE LEGACY kind=${it.kind}: ${it.content}")
                    if (it.kind == GiftWrap.KIND_MOVED) {
                        val to = it.tag("moved").orEmpty()
                        println("PROBE UMZUG von ${Npub.encode(it.pubkey)} nach ${Npub.encode(to)} gültig=${AccountMove.verify(it.pubkey, to, it.tag("sig").orEmpty())}")
                    }
                }
                else state?.let { st -> GiftWrap.openDr(seal, dr, st) }?.also { println("PROBE DR kind=${it.kind}: ${it.content}") }
                    ?: run { println("PROBE DR (nicht lesbar ohne Session)"); null }
            if (rumor != null) n++
        }
        state?.let { saveState(it) }
        println("PROBE ${wraps.size} Wraps, $n neu entschlüsselt")
    }

    // ------------------------------------------------------------------ Minimaler Relay-Client

    private fun query(filter: JSONObject): List<Event> {
        val out = ConcurrentHashMap<String, Event>()
        val done = CountDownLatch(relays.size)
        val sockets = relays.map { url ->
            http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(JSONArray().put("REQ").put("p").put(filter).toString())
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val a = JSONArray(text)
                    when (a.getString(0)) {
                        "EVENT" -> Event.fromJson(a.getJSONObject(2)).let { out[it.id] = it }
                        "EOSE" -> done.countDown()
                    }
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = done.countDown()
            })
        }
        done.await(15, TimeUnit.SECONDS)
        sockets.forEach { it.close(1000, null) }
        return out.values.toList()
    }

    private fun publish(ev: Event) {
        val done = CountDownLatch(relays.size)
        val sockets = relays.map { url ->
            http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(JSONArray().put("EVENT").put(ev.toJson()).toString())
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val a = JSONArray(text)
                    if (a.getString(0) == "OK") {
                        println("PROBE $url OK=${a.getBoolean(2)} ${a.optString(3)}")
                        done.countDown()
                    }
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    println("PROBE $url Fehler ${t.javaClass.simpleName}")
                    done.countDown()
                }
            })
        }
        done.await(15, TimeUnit.SECONDS)
        sockets.forEach { it.close(1000, null) }
    }
}
