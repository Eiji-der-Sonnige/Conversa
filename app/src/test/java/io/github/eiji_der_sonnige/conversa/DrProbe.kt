package io.github.eiji_der_sonnige.conversa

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
            else -> error("Unbekannte Phase $phase")
        }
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
        val state = loadState()
        val wraps = query(JSONObject().put("kinds", JSONArray().put(GiftWrap.KIND_WRAP))
            .put("#p", JSONArray().put(bPub)).put("since", Event.now() - 3 * 24 * 3600))
        var n = 0
        for (w in wraps) {
            val seal = GiftWrap.openSeal(w, bPriv) ?: continue
            if (seal.pubkey != peer) continue
            val dr = GiftWrap.parseDrSeal(seal)
            val rumor = if (dr == null) GiftWrap.openLegacy(seal, bPriv)?.also { println("PROBE LEGACY kind=${it.kind}: ${it.content}") }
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
