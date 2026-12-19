package io.github.eiji_der_sonnige.conversa.core

import io.github.eiji_der_sonnige.conversa.R
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.net.ConnectivityManager
import android.net.Network
import android.os.PowerManager
import io.github.eiji_der_sonnige.conversa.call.CallManager
import io.github.eiji_der_sonnige.conversa.call.CallState
import io.github.eiji_der_sonnige.conversa.crypto.DoubleRatchet
import io.github.eiji_der_sonnige.conversa.crypto.AccountMove
import io.github.eiji_der_sonnige.conversa.crypto.Identity
import io.github.eiji_der_sonnige.conversa.crypto.KeyDerivation
import io.github.eiji_der_sonnige.conversa.crypto.PreKeyBundle
import io.github.eiji_der_sonnige.conversa.crypto.Nip44
import io.github.eiji_der_sonnige.conversa.crypto.Npub
import io.github.eiji_der_sonnige.conversa.crypto.hexToBytes
import io.github.eiji_der_sonnige.conversa.crypto.randomBytes
import io.github.eiji_der_sonnige.conversa.crypto.sha256
import io.github.eiji_der_sonnige.conversa.crypto.toHex
import io.github.eiji_der_sonnige.conversa.crypto.Secp256k1
import io.github.eiji_der_sonnige.conversa.crypto.Vault
import io.github.eiji_der_sonnige.conversa.data.AppSettings
import io.github.eiji_der_sonnige.conversa.data.Inbox
import io.github.eiji_der_sonnige.conversa.data.RatchetStore
import io.github.eiji_der_sonnige.conversa.data.SecureFiles
import io.github.eiji_der_sonnige.conversa.data.ChatMessage
import io.github.eiji_der_sonnige.conversa.data.ChatStore
import io.github.eiji_der_sonnige.conversa.data.Contact
import io.github.eiji_der_sonnige.conversa.data.Media
import io.github.eiji_der_sonnige.conversa.data.MsgStatus
import io.github.eiji_der_sonnige.conversa.data.MsgType
import io.github.eiji_der_sonnige.conversa.data.mediaType
import io.github.eiji_der_sonnige.conversa.media.VoiceRecorder
import io.github.eiji_der_sonnige.conversa.data.objects
import io.github.eiji_der_sonnige.conversa.data.gidOf
import io.github.eiji_der_sonnige.conversa.data.isGroupChat
import io.github.eiji_der_sonnige.conversa.data.strings
import io.github.eiji_der_sonnige.conversa.media.MediaService
import io.github.eiji_der_sonnige.conversa.nostr.Event
import io.github.eiji_der_sonnige.conversa.nostr.GiftWrap
import io.github.eiji_der_sonnige.conversa.nostr.RelayPool
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.PeerConnection
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class Messenger(
    private val ctx: Context,
    val identity: Identity,
    /** Netzwerkeinstellungen gelten ab Start; Lesebestätigungen u. Ä. werden live übernommen. */
    @Volatile var settings: AppSettings,
) {
    private val handler = CoroutineExceptionHandler { _, e -> AppLog.e(TAG, "Unerwarteter Fehler", e) }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + handler)

    // Keine OkHttp-Pings: Den Herzschlag übernimmt RelayPool gebündelt und im Hintergrund seltener (Akku).
    private val http: OkHttpClient = OkHttpClient.Builder()
        // Ohne Tor gilt ein nicht erreichbares Relay nach 10 s als ausgefallen (schnellerer neuer Versuch).
        .connectTimeout(if (settings.useTor) 20L else 10L, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .apply {
            // Optional: gesamter Datenverkehr über Tor (Orbot), versteckt die IP-Adresse vor Relays.
            if (settings.useTor) proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", 9050)))
        }
        .build()

    val relays = RelayPool(scope, http)
    // Lokale Daten hängen am ursprünglichen Schlüssel: Nach einem Kontoumzug bleibt der Verlauf erhalten.
    val store = ChatStore(ctx, identity.originalPub, scope)
    val media = MediaService(ctx, http) { settings.blossomServers }
    val calls = CallManager(ctx, scope, ::iceConfig) { peer, payload -> sendSignal(peer, payload) }
    // Nach einem Kontoumzug wählt GroupService je Gruppe die eigene ID, mit der man dort Mitglied ist.
    val groups = GroupService(
        ctx, identity, store,
        publish = { rumor, to, chatKey, msgId -> publishRumor(rumor, to, chatKey, msgId) },
        toMessage = ::toMessage,
        addIncoming = ::addIncoming,
        dropMedia = { media.deleteCached(it) },
        accountChanged = ::scheduleAccountPublish,
    )

    private val _totpSecret = MutableStateFlow(store.totpSecret)
    val totpSecret: StateFlow<String?> = _totpSecret

    /** Zuordnung Gift-Wrap-ID -> (Kontakt, Nachrichten-ID) für Zustellbestätigungen der Relays. */
    private val pendingAcks = ConcurrentHashMap<String, Pair<String, String>>()
    /** Bereits verpackte Nachrichten dieser Sitzung: „Erneut senden“ schickt dieselben Events (keine Duplikate). */
    private val outbox = ConcurrentHashMap<String, List<Event>>()
    /** Lesebestätigungen, die vor der zugehörigen Nachricht ankamen (z. B. bei der Erstsynchronisierung). */
    private val earlyReads = ConcurrentHashMap.newKeySet<String>()
    private var accountPublishJob: Job? = null
    private val heartbeatKick = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    // ==================== Forward Secrecy (H2, Double Ratchet) ====================
    //
    // Opt-in je Gerät (Einstellung „Forward Secrecy“): Nur dann veröffentlicht Conversa ein PreKey-Bundle und
    // verschlüsselt selbst per Double Ratchet. Kontakte ohne Bundle bekommen weiter NIP-44. Eigene Kopien
    // (Multi-Device-Verlauf) sind immer NIP-44. Empfangene Ratchet-Nachrichten werden auch bei ausgeschalteter
    // Option noch entschlüsselt, solange eine Session besteht.

    private val ratchetCache = ConcurrentHashMap<String, DoubleRatchet.RatchetState>()
    /** Ein Lock je Kontakt: Senden und Empfangen schalten denselben Ratchet weiter. */
    private val ratchetLocks = ConcurrentHashMap<String, Any>()
    private fun ratchetLock(peer: String): Any = ratchetLocks.getOrPut(peer) { Any() }
    /**
     * Gleichzeitig begonnene Sessions: Die nicht übernommene Session der Gegenseite bleibt (nur im Speicher)
     * erhalten, damit ihre bis zur Einigung gesendeten Nachrichten lesbar sind.
     */
    private val shadowSessions = ConcurrentHashMap<String, DoubleRatchet.RatchetState>()
    /** Kontakte ohne gültiges Bundle: Zeitpunkt der letzten Abfrage (nicht bei jeder Nachricht neu fragen). */
    private val bundleMisses = ConcurrentHashMap<String, Long>()
    private val bundleFetches = ConcurrentHashMap.newKeySet<String>()
    /** Zuletzt angestoßener Session-Neustart je Kontakt (Schutz vor Schleifen). */
    private val lastReset = ConcurrentHashMap<String, Long>()
    private val preKeyLock = Any()
    @Volatile private var bundlePublishJob: Job? = null

    /** d-Tag des Bundles: aus dem Schlüssel abgeleitet statt eines festen, nach Conversa aussehenden Namens. */
    private fun preKeyTag(pubHex: String): String =
        sha256(pubHex.hexToBytes(), "conversa-prekeys".toByteArray()).toHex().take(32)

    private fun loadState(peer: String): DoubleRatchet.RatchetState? =
        ratchetCache[peer] ?: RatchetStore.load(ctx, peer)?.also { ratchetCache[peer] = it }

    private fun saveState(peer: String, state: DoubleRatchet.RatchetState) {
        ratchetCache[peer] = state
        RatchetStore.save(ctx, peer, state)
    }

    private fun dropSession(peer: String) = synchronized(ratchetLock(peer)) {
        ratchetCache.remove(peer)
        shadowSessions.remove(peer)
        RatchetStore.delete(ctx, peer)
    }

    /**
     * Verpackt einen Rumor für einen Empfänger: per Double Ratchet, wenn Forward Secrecy an ist und eine Session
     * besteht, sonst NIP-44. Fehlt die Session, wird sie im Hintergrund vorbereitet (gilt ab der nächsten Nachricht,
     * ohne das Senden auf das Netzwerk warten zu lassen).
     */
    private fun wrapFor(rumor: Event, peer: String, expiration: Long? = null): Event {
        // Rumors einer früheren ID (Gruppen nach einem Kontoumzug): mit deren Schlüssel und immer per NIP-44.
        val author = identity.keyFor(rumor.pubkey) ?: identity.privKey
        if (author !== identity.privKey) return GiftWrap.wrap(rumor, author, peer, expiration)
        if (settings.forwardSecrecy && peer != identity.pubHex) {
            synchronized(ratchetLock(peer)) {
                loadState(peer)?.let { state ->
                    val wrapped = GiftWrap.wrap(rumor, identity.privKey, peer, expiration, state)
                    saveState(peer, state)
                    return wrapped
                }
            }
            prepareSession(peer)
        }
        return GiftWrap.wrap(rumor, identity.privKey, peer, expiration)
    }

    /** Holt das Bundle des Kontakts und beginnt eine Session als Initiator (X3DH). [then] läuft nach Erfolg. */
    private fun prepareSession(peer: String, then: (() -> Unit)? = null) {
        val now = System.currentTimeMillis()
        if (bundleMisses[peer]?.let { now - it < BUNDLE_RETRY_MS } == true) return
        if (!bundleFetches.add(peer)) return
        scope.launch {
            try {
                val bundle = fetchPreKeyBundle(peer)
                if (bundle == null) {
                    bundleMisses[peer] = now
                    return@launch
                }
                bundleMisses.remove(peer)
                val created = synchronized(ratchetLock(peer)) {
                    if (loadState(peer) != null) false
                    else {
                        saveState(peer, DoubleRatchet.initializeSession(identity.privKey, bundle).first)
                        true
                    }
                }
                if (created) then?.invoke()
            } catch (e: Exception) {
                bundleMisses[peer] = now
                AppLog.w(TAG, "PreKey-Bundle: ${e.javaClass.simpleName}")
            } finally {
                bundleFetches.remove(peer)
            }
        }
    }

    /** Holt das PreKey-Bundle eines Kontakts (ersetzbares Event, Kind 30078) und prüft es vollständig. */
    private suspend fun fetchPreKeyBundle(peer: String): PreKeyBundle? {
        val tag = preKeyTag(peer)
        val filter = JSONObject()
            .put("kinds", JSONArray().put(KIND_APP_DATA))
            .put("authors", JSONArray().put(peer))
            .put("#d", JSONArray().put(tag))
        val res = relays.queryWithEose(listOf(filter), timeoutMs = 10_000)
        val latest = res.events
            .filter { it.pubkey == peer && it.kind == KIND_APP_DATA && it.tag("d") == tag && it.verify() }
            .maxByOrNull { it.createdAt } ?: return null
        if (latest.content.isBlank()) return null // zurückgezogen: Forward Secrecy beim Kontakt aus
        val bundle = try { PreKeyBundle.fromJson(JSONObject(latest.content)) } catch (e: Exception) { return null }
        if (bundle.identityKey.toHex() != peer) return null
        if (!Secp256k1.schnorrVerify(bundle.identityKey, bundle.signedPreKeySig, bundle.signedPreKey)) return null
        return bundle
    }

    /** Steuernachricht (nur per Double Ratchet, sonst nicht nötig). */
    private fun sendFsControl(peer: String, content: String) {
        val rumor = GiftWrap.rumor(identity.pubHex, GiftWrap.KIND_FS, listOf(listOf("p", peer)), content)
        val wrapped = synchronized(ratchetLock(peer)) {
            val state = loadState(peer) ?: return
            GiftWrap.wrap(rumor, identity.privKey, peer, GiftWrap.fuzzyExpiration(30L * 24 * 3600, 7 * 24 * 3600), state)
                .also { saveState(peer, state) }
        }
        relays.publish(wrapped)
    }

    /** Eigene PreKeys anlegen bzw. auffüllen und das Bundle (neu) veröffentlichen. */
    private fun maintainPreKeys() {
        val keys = synchronized(preKeyLock) {
            var k = RatchetStore.loadPreKeys(ctx) ?: KeyDerivation.generateLocalPreKeys(OTK_COUNT)
            val now = System.currentTimeMillis() / 1000
            when {
                k.signedPreKeyCreatedAt == 0L -> k = k.copy(signedPreKeyCreatedAt = now)
                now - k.signedPreKeyCreatedAt > SPK_ROTATION_S -> k = KeyDerivation.rotateSignedPreKey(k, now)
            }
            val have = k.oneTimePreKeysPriv.size
            if (have < OTK_MIN) k = KeyDerivation.replenishOneTimePreKeys(k, OTK_COUNT - have)
            RatchetStore.savePreKeys(ctx, k)
            k
        }
        val bundle = KeyDerivation.generatePreKeyBundle(identity.privKey, keys)
        relays.publish(Event.sign(identity.privKey, KIND_APP_DATA, listOf(listOf("d", preKeyTag(identity.pubHex))),
            bundle.toJson().toString()))
    }

    /** Bundle gebündelt neu veröffentlichen (z. B. nach verbrauchten One-Time PreKeys). */
    private fun scheduleBundlePublish() {
        bundlePublishJob?.cancel()
        bundlePublishJob = scope.launch {
            delay(5_000)
            if (settings.forwardSecrecy) maintainPreKeys()
        }
    }

    private fun consumeOneTimePreKey(id: Int) {
        synchronized(preKeyLock) {
            val current = RatchetStore.loadPreKeys(ctx) ?: return
            RatchetStore.savePreKeys(ctx, KeyDerivation.consumeOneTimePreKey(current, id))
        }
        scheduleBundlePublish()
    }

    /**
     * Einstellung „Forward Secrecy“ geändert. An: frisch beginnen (alte Sessions können veraltet sein), PreKeys
     * veröffentlichen. Aus: Bundle zurückziehen und Kontakte mit Session informieren, damit sie wieder NIP-44
     * nutzen. Die Sessions bleiben, um noch unterwegs befindliche Nachrichten zu entschlüsseln.
     */
    fun onForwardSecrecyChanged(enabled: Boolean) {
        scope.launch {
            if (enabled) {
                RatchetStore.peers(ctx).forEach { dropSession(it) }
                bundleMisses.clear()
                maintainPreKeys()
            } else {
                withdrawForwardSecrecy()
            }
        }
    }

    /** Bundle durch ein leeres Event ersetzen, Kontakte mit Session per „off“ umstellen, eigene PreKeys löschen. */
    private fun withdrawForwardSecrecy() {
        bundlePublishJob?.cancel()
        relays.publish(Event.sign(identity.privKey, KIND_APP_DATA, listOf(listOf("d", preKeyTag(identity.pubHex))), ""))
        RatchetStore.peers(ctx).forEach { sendFsControl(it, GiftWrap.FS_OFF) }
        synchronized(preKeyLock) { RatchetStore.deletePreKeys(ctx) }
    }

    /**
     * Vor dem Abmelden: Nach dem Löschen der lokalen Daten wären alle Sessions verloren. Deshalb Bundle zurückziehen
     * und Kontakte umstellen, damit niemand weiter an nicht mehr lesbare Sessions schreibt.
     */
    suspend fun beforeLogout() {
        if (!settings.forwardSecrecy && RatchetStore.peers(ctx).isEmpty()) return
        try {
            withdrawForwardSecrecy()
            delay(2_000) // Relays Zeit zum Senden geben, bevor die Verbindungen schließen
        } catch (e: Exception) {
            AppLog.w(TAG, "Forward Secrecy zurückziehen: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Double-Ratchet-Seal öffnen (unter dem Lock des Absenders). Reihenfolge: bestehende Session, dann eine
     * Schatten-Session, dann – bei X3DH-Header – eine neue Session als Responder.
     */
    private fun openDrLocked(seal: Event, dr: GiftWrap.DrSeal, sender: String): Event? {
        val existing = loadState(sender)
        if (existing != null) {
            GiftWrap.openDr(seal, dr, existing)?.let {
                saveState(sender, existing)
                return it
            }
        }
        shadowSessions[sender]?.let { shadow -> GiftWrap.openDr(seal, dr, shadow)?.let { return it } }
        if (dr.x3dhEphemeralPub == null) return null
        val preKeys = RatchetStore.loadPreKeys(ctx) ?: return null
        val init = GiftWrap.openDrInit(seal, dr, identity.privKey, preKeys) ?: return null
        init.usedPreKeyId?.let { consumeOneTimePreKey(it) }
        val adopt = when {
            existing == null -> true
            // Eine bestehende Session wird nur mit frischem One-Time PreKey ersetzt: Alte, von den Relays erneut
            // ausgelieferte Initialisierungen sind damit wirkungslos (ihr PreKey ist verbraucht).
            init.usedPreKeyId == null -> false
            // Beide haben gleichzeitig begonnen und schon gesendet: Es gilt die Session des kleineren Schlüssels.
            // Beide Seiten entscheiden gleich; die andere Session bleibt als Schatten lesbar.
            existing.hasPendingInit && existing.sendingChainIndex > 0 -> sender < identity.pubHex
            // Eigene Session nie benutzt, oder die Gegenseite hat ihren State verloren und neu begonnen.
            else -> true
        }
        if (adopt) {
            shadowSessions.remove(sender)
            saveState(sender, init.state)
        } else {
            shadowSessions[sender] = init.state
        }
        return init.rumor
    }

    /**
     * Eine Double-Ratchet-Nachricht ließ sich nicht öffnen. Hat dieses Gerät keine Session (z. B. nach einer
     * Neuinstallation), wird höchstens einmal pro Stunde und Kontakt eine neue begonnen, damit künftige Nachrichten
     * wieder lesbar sind. Bei bestehender Session (z. B. erneut ausgelieferte alte Wraps) passiert nichts.
     */
    private fun onUndecryptableDr(sender: String) {
        if (!settings.forwardSecrecy || store.isBlocked(sender) || store.contacts.value[sender]?.accepted != true) return
        if (loadState(sender) != null) return
        val now = System.currentTimeMillis()
        if (lastReset[sender]?.let { now - it < RESET_INTERVAL_MS } == true) return
        lastReset[sender] = now
        prepareSession(sender) { sendFsControl(sender, GiftWrap.FS_RESET) }
    }

    /** Hält die CPU kurz wach, damit eine eingetroffene Nachricht im Standby noch verarbeitet wird. */
    private val wakeLock = ctx.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "conversa:incoming")
        .apply { setReferenceCounted(false) }

    @Volatile var activeChat: String? = null
        set(value) {
            field = value
            if (value != null) {
                Notifier.cancelMessage(ctx, value)
                if (inForeground) markRead(value)
            }
        }

    @Volatile var inForeground: Boolean = true
        set(value) {
            field = value
            relays.foreground = value
            heartbeatKick.tryEmit(Unit) // Takt sofort anpassen bzw. Verbindung nach dem Aufwachen prüfen
            if (value) {
                relays.reconnectNow() // fehlende Relays beim Öffnen der App sofort neu verbinden
                Notifier.cancelCall(ctx)
                activeChat?.let { Notifier.cancelMessage(ctx, it); markRead(it) }
            } else {
                (calls.state.value as? CallState.Incoming)?.let { showIncomingCall(it) }
            }
        }

    /** Undurchsichtiger d-Tag: verrät niemandem, dass das Konto Conversa nutzt. */
    private fun accountTag(priv: ByteArray): String = sha256(priv, "conversa-account".toByteArray()).toHex().take(32)

    private fun inboxFilter(): JSONObject {
        // Gift Wraps tragen absichtlich einen um bis zu 2 Tage zurückdatierten Zeitstempel -> 3 Tage Puffer.
        val since = if (store.lastSync == 0L) 0L else store.lastSync - 3 * 24 * 3600
        return JSONObject()
            .put("kinds", JSONArray().put(GiftWrap.KIND_WRAP))
            // Nach einem Kontoumzug auch an frühere IDs (Kontakte, die den Umzug noch nicht übernommen haben)
            .put("#p", JSONArray(identity.allPubs.toList()))
            .apply { if (since > 0) put("since", since) else put("limit", 2000) }
    }

    fun start() {
        media.clearTemp()
        relays.connect(settings.relays)
        scope.launch {
            // Bei gesperrtem Gerät empfangene Gift Wraps (Sicherheitsfund M6) in den Verlauf übernehmen,
            // z. B. wenn die App zwischendurch beendet wurde. Doppelte werden beim Einfügen erkannt.
            val buffered = try { Inbox.read(ctx) } catch (e: Exception) { emptyList() }
            val bufferedDr = try { Inbox.readRumors(ctx) } catch (e: Exception) { emptyList() }
            if (buffered.isNotEmpty() || bufferedDr.isNotEmpty()) {
                buffered.forEach { try { handleWrap(it) } catch (e: Exception) { AppLog.w(TAG, "Puffer: ${e.javaClass.simpleName}") } }
                // Per Double Ratchet entschlüsselte Rumors (deren Wraps lassen sich nicht erneut öffnen).
                bufferedDr.forEach { (sender, rumor) ->
                    try { handleRumor(rumor, sender, viaRatchet = true) } catch (e: Exception) { AppLog.w(TAG, "Puffer: ${e.javaClass.simpleName}") }
                }
                store.flush()
                if (!Vault.isLocked() && !SecureFiles.hasPending()) Inbox.clear(ctx)
            }
        }
        scope.launch {
            relays.events.collect {
                if (it.subId == "inbox") {
                    wakeLock.acquire(5_000)
                    // Gesperrt lässt sich der Verlauf nicht speichern: Roh-Event zusätzlich puffern.
                    if (Vault.isLocked() || SecureFiles.hasPending()) {
                        try { Inbox.append(ctx, it.event) } catch (e: Exception) { AppLog.w(TAG, "Puffer: ${e.javaClass.simpleName}") }
                    }
                    handleWrap(it.event)
                }
            }
        }
        scope.launch {
            relays.oks.collect { (id, ok) ->
                if (ok) pendingAcks.remove(id)?.let { (peer, msgId) -> store.updateStatus(peer, msgId, MsgStatus.SENT) }
            }
        }
        relays.subscribe("inbox", listOf(inboxFilter()))
        // Forward Secrecy: PreKeys auffüllen und Bundle aktuell halten – auch bei wochenlang laufender App
        // (Rotation des Signed PreKeys; Relays verwerfen alte Events mitunter).
        if (settings.forwardSecrecy) scheduleBundlePublish()
        scope.launch {
            while (isActive) {
                delay(BUNDLE_REFRESH_MS)
                if (settings.forwardSecrecy) maintainPreKeys()
            }
        }
        scope.launch {
            while (isActive) {
                delay(60_000)
                store.setLastSync(Event.now())
                // Nach einer Neuverbindung nicht wieder den gesamten Verlauf anfordern.
                relays.updateFilters("inbox", listOf(inboxFilter()))
            }
        }
        scope.launch {
            while (isActive) {
                withTimeoutOrNull(if (inForeground) HEARTBEAT_FG_MS else HEARTBEAT_BG_MS) { heartbeatKick.first() }
                relays.heartbeat()
            }
        }
        scope.launch {
            calls.state.collect { st ->
                if (st is CallState.Incoming) { if (!inForeground) showIncomingCall(st) }
                else Notifier.cancelCall(ctx)
            }
        }
        registerNetworkCallback()
    }

    fun stop() {
        store.flush()
        calls.release()
        relays.close()
        netCallback?.let {
            try { ctx.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } catch (_: Exception) {}
        }
        Notifier.cancelCall(ctx)
        if (wakeLock.isHeld) wakeLock.release()
        scope.cancel()
    }

    /** Vom Hintergrunddienst (Wecker) aufgerufen: Verbindungen prüfen. */
    fun heartbeatNow() {
        relays.heartbeat()
    }

    private fun registerNetworkCallback() {
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = relays.reconnectNow()
        }
        try {
            ctx.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(cb)
            netCallback = cb
        } catch (e: Exception) {
            AppLog.w(TAG, "Netzwerküberwachung nicht verfügbar: ${e.message}")
        }
    }

    private fun showIncomingCall(st: CallState.Incoming) {
        Notifier.incomingCall(ctx, st.video)
    }

    private fun iceConfig(): CallManager.IceConfig {
        val servers = mutableListOf<PeerConnection.IceServer>()
        // STUN ist einstellbar und abschaltbar (N9): Die Betreiber erfahren bei jedem Anruf IP-Adresse und Zeitpunkt.
        if (settings.stunServers.isNotEmpty()) {
            servers.add(PeerConnection.IceServer.builder(settings.stunServers).createIceServer())
        }
        if (settings.turnUrl.isNotBlank()) {
            servers.add(
                PeerConnection.IceServer.builder(settings.turnUrl.trim())
                    .setUsername(settings.turnUser).setPassword(settings.turnPass).createIceServer()
            )
        }
        // Mit Tor wäre ein direkter Anruf ein IP-Leck: Ist ein TURN-Server eingetragen, wird er erzwungen.
        val forceRelay = (settings.relayOnlyCalls || settings.useTor) && settings.turnUrl.isNotBlank()
        return CallManager.IceConfig(servers, forceRelay)
    }

    // ------------------------------------------------------------------ Empfang

    /**
     * Gift Wrap entschlüsseln: Legacy (NIP-44) oder Double Ratchet (H2). Der Absender steht im signierten Seal –
     * nicht im Gift Wrap, dessen Schlüssel ein Einmal-Schlüssel ist.
     */
    private fun handleWrap(wrap: Event) {
        val myKey = wrap.tag("p")?.let { identity.keyFor(it) } ?: identity.privKey
        val seal = GiftWrap.openSeal(wrap, myKey) ?: return
        val sender = seal.pubkey
        val dr = GiftWrap.parseDrSeal(seal)
        if (dr == null) {
            GiftWrap.openLegacy(seal, myKey)?.let { handleRumor(it, sender, viaRatchet = false) }
            return
        }
        // Frühere IDs (Kontoumzug) haben keine Ratchet-Sessions mehr.
        if (myKey !== identity.privKey) return
        // Eigene Kopien sind immer NIP-44; Blockierte bekommen keine Session (und verbrauchen keine PreKeys).
        if (sender in identity.allPubs || store.isBlocked(sender)) return
        val rumor = synchronized(ratchetLock(sender)) { openDrLocked(seal, dr, sender) }
        if (rumor == null) {
            onUndecryptableDr(sender)
            return
        }
        // Der Ratchet ist jetzt weitergeschaltet, der Wrap lässt sich nicht noch einmal öffnen. Ist der Verlauf
        // gerade nicht speicherbar (Gerät gesperrt), den entschlüsselten Rumor sichern.
        if (rumor.kind != GiftWrap.KIND_FS && (Vault.isLocked() || SecureFiles.hasPending())) {
            try { Inbox.appendRumor(ctx, sender, rumor) } catch (e: Exception) { AppLog.w(TAG, "Puffer: ${e.javaClass.simpleName}") }
        }
        handleRumor(rumor, sender, viaRatchet = true)
    }

    private fun handleRumor(r: Event, sender: String, viaRatchet: Boolean) {
        val fromMe = sender in identity.allPubs
        if (r.kind == GiftWrap.KIND_FS) {
            // Nur per Double Ratchet gültig. "reset" braucht nichts weiter: Die Nachricht hat die Session gestartet.
            if (viaRatchet && !fromMe && r.content == GiftWrap.FS_OFF) dropSession(sender)
            return
        }
        r.tag("g")?.let { gid ->
            groups.onRumor(r, sender, fromMe, gid)
            return
        }
        val rawPeer = if (fromMe) r.tagValues("p").firstOrNull { it !in identity.allPubs } ?: return else sender
        // Kontakt ist umgezogen (übernommen): Ältere Nachrichten der alten ID gehören in den neuen Chat. Spätere
        // Nachrichten der alten ID bleiben bewusst eine Anfrage (der alte Schlüssel könnte geknackt sein).
        val peer = store.movedChat(rawPeer, r.createdAt) ?: rawPeer
        if (store.isBlocked(peer)) return // auch eigene, synchronisierte Kopien (Chat bleibt weg)
        val isMessage = r.kind == GiftWrap.KIND_CHAT || r.kind == GiftWrap.KIND_FILE
        val known = store.contacts.value[peer]
        if (!fromMe && known == null) {
            // Nur echte Nachrichten eines Unbekannten erzeugen eine Nachrichtenanfrage (Spam-Schutz: erst nach
            // Annahme normal sichtbar). Signale, Bestätigungen und Löschungen von Fremden werden verworfen.
            if (!isMessage) return
            // Spam-Limit: Eine Flut neuer Absender darf den Speicher nicht füllen.
            if (store.pendingRequestCount() >= MAX_PENDING_REQUESTS) return
            store.upsertContact(Contact(peer, ctx.getString(R.string.unknown_sender, Npub.short(peer)), accepted = false))
        } else if (!fromMe && known?.accepted == false && isMessage &&
            store.messageCount(peer) >= MAX_REQUEST_MESSAGES) {
            return // Pro Nachrichtenanfrage nur die ersten Nachrichten, bis sie angenommen wird
        }
        when (r.kind) {
            GiftWrap.KIND_SIGNAL -> {
                // Nur aktuelle Signale (alte Anrufangebote sollen nicht klingeln). Toleranz für
                // abweichende Uhren beider Geräte, Event.now() ist bereits netzwerkkorrigiert.
                val age = Event.now() - r.createdAt
                if (!fromMe && age in -90..90 && store.contacts.value[peer]?.accepted == true) {
                    try { calls.onSignal(peer, JSONObject(r.content)) } catch (_: Exception) {}
                }
            }
            GiftWrap.KIND_CHAT, GiftWrap.KIND_FILE -> toMessage(r, peer, fromMe, "")?.let { addIncoming(it) }
            GiftWrap.KIND_DELETE -> {
                val ids = r.tagValues("e").filter { HEX64.matches(it) }.take(MAX_IDS_PER_EVENT)
                if (ids.isEmpty()) return
                // Eigene Löschung (von diesem oder einem anderen Gerät): gilt für alles im Chat.
                // Löschung des Partners: nur für Nachrichten, die er selbst geschrieben hat.
                store.deleteMessages(peer, ids, onlyFromPeer = !fromMe).forEach { removed ->
                    removed.media?.let { media.deleteCached(it) }
                }
            }
            GiftWrap.KIND_MOVED -> if (!fromMe) onContactMoved(peer, r)
            GiftWrap.KIND_RECEIPT -> {
                if (fromMe) return
                r.tagValues("e").filter { HEX64.matches(it) }.take(MAX_IDS_PER_EVENT).forEach { id ->
                    val known = store.messages.value[peer]?.any { it.id == id && it.fromMe } == true
                    if (known) store.updateStatus(peer, id, MsgStatus.READ)
                    else if (earlyReads.size < 5000) earlyReads.add(id)
                }
            }
        }
    }

    /**
     * Ein Kontakt meldet einen Kontoumzug (H1). Nur angenommene Kontakte, nur mit gültiger Signatur der neuen ID.
     * Übernommen wird erst nach Bestätigung im Chat: Wer den alten Schlüssel geknackt hat, könnte sonst Kontakte
     * still auf eine eigene ID umlenken.
     */
    private fun onContactMoved(peer: String, r: Event) {
        val c = store.contacts.value[peer] ?: return
        if (!c.accepted) return
        val newPub = r.tag("moved") ?: return
        val sig = r.tag("sig") ?: return
        if (newPub in identity.allPubs || store.isBlocked(newPub)) return
        if (!AccountMove.verify(peer, newPub, sig)) return
        if (c.movedTo == newPub) return
        store.upsertContact(c.copy(movedTo = newPub))
        scheduleAccountPublish()
        Notifier.newMessage(ctx, peer)
    }

    /** Umzug eines Kontakts übernehmen: Chat und Name wandern zur neuen ID. */
    fun acceptMove(oldPub: String): String? {
        val newPub = store.contacts.value[oldPub]?.movedTo?.takeIf { it.isNotEmpty() } ?: return null
        dropSession(oldPub)
        store.moveChat(oldPub, newPub)
        scheduleAccountPublish()
        return newPub
    }

    fun ignoreMove(oldPub: String) {
        store.contacts.value[oldPub]?.let { store.upsertContact(it.copy(movedTo = "")) }
        scheduleAccountPublish()
    }

    /** Text- oder Dateinachricht aus einem Rumor (Kind 14/15); prüft die vom Absender gelieferten Mediendaten. */
    private fun toMessage(r: Event, chatKey: String, fromMe: Boolean, sender: String): ChatMessage? {
        val status = if (fromMe) MsgStatus.SENT else MsgStatus.RECEIVED
        // Den Zeitpunkt legt der Absender fest (N3): Zukunftsdaten werden begrenzt, damit niemand eine Nachricht
        // dauerhaft ans Ende des Chats setzt. Kleine Uhrabweichungen bleiben erlaubt.
        val createdAt = minOf(r.createdAt, Event.now() + MAX_FUTURE_S)
        if (r.kind == GiftWrap.KIND_CHAT) {
            return ChatMessage(r.id, chatKey, fromMe, MsgType.TEXT, r.content.take(20_000), null, createdAt, status, sender)
        }
        if (r.kind != GiftWrap.KIND_FILE) return null
        val mime = r.tag("file-type") ?: "application/octet-stream"
        val key = r.tag("decryption-key") ?: return null
        val nonce = r.tag("decryption-nonce") ?: return null
        val sha = r.tag("x") ?: return null
        val m = Media(r.content, mime, key.lowercase(), nonce.lowercase(), sha.lowercase(),
            r.tag("size")?.toLongOrNull() ?: 0L,
            r.tag("duration")?.toLongOrNull()?.coerceIn(0, Media.MAX_DURATION_MS) ?: 0L,
            r.tag("name")?.let { Media.cleanName(it) } ?: "")
        if (!m.isWellFormed()) return null
        return ChatMessage(r.id, chatKey, fromMe, mediaType(mime), "", m, createdAt, status, sender)
    }

    private fun addIncoming(m: ChatMessage) {
        val msg = if (m.fromMe && earlyReads.remove(m.id)) m.copy(status = MsgStatus.READ) else m
        val isNew = store.upsertMessage(msg)
        if (!isNew || msg.fromMe) return
        if (inForeground && activeChat == msg.peer) {
            markRead(msg.peer)
        } else if (Event.now() - msg.createdAt < 600) {
            Notifier.newMessage(ctx, msg.peer)
        }
    }

    /**
     * Markiert den Chat als gelesen und sendet – falls eingeschaltet – eine Lesebestätigung. Nie an
     * Nachrichtenanfragen: Ein Unbekannter soll nicht erfahren, ob und wann du seine Nachricht gesehen hast.
     */
    fun markRead(peer: String) {
        val unread = store.markRead(peer)
        // In Gruppen gibt es keine Lesebestätigungen (sonst erführe jedes Mitglied, wer wann liest).
        if (unread.isEmpty() || !settings.readReceipts || isGroupChat(peer)) return
        if (store.contacts.value[peer]?.accepted != true) return
        val cutoff = Event.now() - 30L * 24 * 3600
        val ids = unread.filter { it.createdAt > cutoff && HEX64.matches(it.id) }.map { it.id }
        if (ids.isEmpty()) return
        scope.launch(Dispatchers.Default) {
            ids.chunked(MAX_IDS_PER_EVENT).forEach { chunk ->
                val tags = listOf(listOf("p", peer)) + chunk.map { listOf("e", it) }
                val rumor = GiftWrap.rumor(identity.pubHex, GiftWrap.KIND_RECEIPT, tags, "read")
                // Bestätigungen löschen die Relays nach 30 bis 37 Tagen (NIP-40, zufällig wegen M3). Sie gehen nur an den Partner.
                relays.publish(wrapFor(rumor, peer, GiftWrap.fuzzyExpiration(30L * 24 * 3600, 7 * 24 * 3600)))
            }
        }
    }

    // ------------------------------------------------------------------ Senden

    /**
     * Verpackt den Rumor einzeln für jeden Empfänger (1:1: einer; Gruppe: jedes Mitglied, NIP-17) und für die
     * eigenen Geräte (Multi-Device-Verlauf, immer NIP-44). Mit Forward Secrecy hat jeder Empfänger seine eigene
     * Session.
     */
    private fun publishRumor(rumor: Event, recipients: List<String>, chatKey: String, msgId: String?) {
        val toPeers = recipients.map { wrapFor(rumor, it) }
        val toSelf = GiftWrap.wrap(rumor, identity.keyFor(rumor.pubkey) ?: identity.privKey, identity.pubHex)
        if (msgId != null) outbox[msgId] = toPeers + toSelf
        publishWraps(chatKey, msgId, toPeers, toSelf)
    }

    private fun publishWraps(chatKey: String, msgId: String?, toPeers: List<Event>, toSelf: Event) {
        if (msgId != null) toPeers.forEach { pendingAcks[it.id] = chatKey to msgId }
        toPeers.forEach { relays.publish(it) }
        relays.publish(toSelf)
        if (msgId != null) {
            scope.launch {
                delay(20_000)
                // Zuordnung bleibt erhalten: Der Pool sendet gepufferte Events nach einer Neuverbindung
                // erneut, eine spätere Bestätigung macht aus „fehlgeschlagen“ dann noch „gesendet“.
                if (toPeers.all { pendingAcks.containsKey(it.id) }) store.updateStatus(chatKey, msgId, MsgStatus.FAILED)
            }
        }
    }

    /** Empfänger und Basis-Tags eines Chats. */
    private fun targets(chatKey: String): Pair<List<String>, List<List<String>>> =
        if (isGroupChat(chatKey)) groups.targets(gidOf(chatKey)) else listOf(chatKey) to listOf(listOf("p", chatKey))

    /** Absender-ID für einen Chat: in Gruppen die eigene ID, mit der man dort Mitglied ist (Kontoumzug, H1). */
    private fun authorFor(chatKey: String): String =
        if (isGroupChat(chatKey)) groups.meIn(gidOf(chatKey)) else identity.pubHex

    suspend fun sendText(peer: String, text: String) = withContext(Dispatchers.Default) {
        val clean = text.trim().take(20_000)
        if (clean.isEmpty()) return@withContext
        val (to, tags) = targets(peer)
        val rumor = GiftWrap.rumor(authorFor(peer), GiftWrap.KIND_CHAT, tags, clean)
        // NIP-44 verschlüsselt höchstens 64 KiB; Rumor wird zweifach verpackt (Seal + Gift Wrap).
        if (rumor.toJson().toString().toByteArray(Charsets.UTF_8).size > MAX_RUMOR_BYTES) {
            throw IOException(ctx.getString(R.string.err_too_long))
        }
        store.upsertMessage(ChatMessage(rumor.id, peer, true, MsgType.TEXT, clean, null, rumor.createdAt, MsgStatus.SENDING))
        publishRumor(rumor, to, peer, rumor.id)
    }

    suspend fun resend(m: ChatMessage) {
        val wraps = outbox[m.id]
        if (wraps != null) {
            // Dieselben Events erneut senden – kommt das Original doch noch an, entsteht kein Duplikat.
            store.updateStatus(m.peer, m.id, MsgStatus.SENDING) // FAILED -> SENDING
            withContext(Dispatchers.Default) { publishWraps(m.peer, m.id, wraps.dropLast(1), wraps.last()) }
            return
        }
        store.removeMessage(m.peer, m.id)
        when (m.type) {
            MsgType.TEXT -> sendText(m.peer, m.text)
            else -> m.media?.let { sendMediaRumor(m.peer, it) }
        }
    }

    suspend fun sendMedia(peer: String, uri: Uri) = withContext(Dispatchers.IO) {
        val cr = ctx.contentResolver
        val mime = (cr.getType(uri) ?: "application/octet-stream").take(100)
        var size = -1L
        var name = ""
        cr.query(uri, arrayOf(OpenableColumns.SIZE, OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                size = if (c.isNull(0)) -1L else c.getLong(0)
                name = c.getString(1).orEmpty()
            }
        }
        if (size > MAX_MEDIA) throw IOException(ctx.getString(R.string.err_file_too_big, (MAX_MEDIA / 1024 / 1024).toInt()))
        // Bei Bildern/Videos aus der Fotoauswahl wird kein Name mitgeschickt (verrät oft Datum/Kamera).
        val sendName = if (mediaType(mime) == MsgType.FILE) Media.cleanName(name) else ""
        uploadAndSend(peer, mime, 0L, sendName) {
            cr.openInputStream(uri)?.use { it.readBytes() } ?: throw IOException(ctx.getString(R.string.err_file_unreadable))
        }
    }

    /** Sprachnachricht: Die Aufnahme (nur im Arbeitsspeicher, N7) wird verschlüsselt hochgeladen. */
    suspend fun sendVoice(peer: String, audio: ByteArray, durationMs: Long) = withContext(Dispatchers.IO) {
        uploadAndSend(peer, VoiceRecorder.MIME, durationMs, "") { audio }
    }

    private suspend fun uploadAndSend(peer: String, mime: String, durationMs: Long, name: String, read: () -> ByteArray) {
        val placeholderId = "local-" + randomBytes(8).toHex()
        store.upsertMessage(ChatMessage(placeholderId, peer, true, mediaType(mime), ctx.getString(R.string.uploading),
            null, Event.now(), MsgStatus.SENDING))
        try {
            val bytes = read()
            if (bytes.size > MAX_MEDIA) throw IOException(ctx.getString(R.string.err_file_too_big, (MAX_MEDIA / 1024 / 1024).toInt()))
            val enc = media.encrypt(bytes)
            val url = media.upload(enc.data)
            val m = Media(url, mime, enc.key.toHex(), enc.nonce.toHex(), sha256(enc.data).toHex(), bytes.size.toLong(), durationMs, name)
            store.removeMessage(peer, placeholderId)
            sendMediaRumor(peer, m)
        } catch (e: Exception) {
            store.removeMessage(peer, placeholderId)
            throw e
        }
    }

    private fun sendMediaRumor(peer: String, m: Media) {
        val (to, base) = targets(peer)
        val tags = base.toMutableList()
        tags.addAll(listOf(
            listOf("file-type", m.mime),
            listOf("encryption-algorithm", "aes-gcm"),
            listOf("decryption-key", m.keyHex),
            listOf("decryption-nonce", m.nonceHex),
            listOf("x", m.sha256),
            listOf("size", m.size.toString()),
        ))
        if (m.durationMs > 0) tags.add(listOf("duration", m.durationMs.toString()))
        if (m.name.isNotEmpty()) tags.add(listOf("name", m.name))
        val rumor = GiftWrap.rumor(authorFor(peer), GiftWrap.KIND_FILE, tags, m.url)
        store.upsertMessage(ChatMessage(rumor.id, peer, true, mediaType(m.mime), "", m, rumor.createdAt, MsgStatus.SENDING))
        publishRumor(rumor, to, peer, rumor.id)
    }

    /**
     * Löscht Nachrichten. „Für mich“: nur auf deinen Geräten – die Löschung geht verschlüsselt nur an dich
     * selbst, damit sie auch auf anderen Geräten und nach einer Neuanmeldung gilt. „Für alle“: zusätzlich an
     * den Chatpartner, dessen App sie ebenfalls entfernt. Für alle löschbar sind nur eigene, gesendete Nachrichten.
     */
    suspend fun deleteMessages(peer: String, msgs: List<ChatMessage>, forEveryone: Boolean) = withContext(Dispatchers.Default) {
        if (msgs.isEmpty()) return@withContext
        val (local, real) = msgs.partition { !HEX64.matches(it.id) }
        local.forEach { store.removeMessage(peer, it.id) }
        if (real.isEmpty()) return@withContext
        store.deleteMessages(peer, real.map { it.id }, onlyFromPeer = false)
        real.forEach { msg ->
            msg.media?.let { media.deleteCached(it) }
            outbox.remove(msg.id)
        }
        val group = isGroupChat(peer)
        fun publishDelete(ids: List<String>, to: String) = ids.chunked(MAX_IDS_PER_EVENT).forEach { chunk ->
            val base = if (group) listOf(listOf("g", gidOf(peer))) else listOf(listOf("p", peer))
            val tags = base + chunk.map { listOf("e", it) }
            val rumor = GiftWrap.rumor(authorFor(peer), GiftWrap.KIND_DELETE, tags, "")
            relays.publish(wrapFor(rumor, to))
        }
        publishDelete(real.map { it.id }, identity.pubHex)
        // In Gruppen löscht nur ein Admin – und zwar die ganze Gruppe (siehe GroupService.deleteForAll).
        if (forEveryone && !group) {
            val mine = real.filter { it.fromMe && it.status.rank >= MsgStatus.SENT.rank }.map { it.id }
            if (mine.isNotEmpty()) publishDelete(mine, peer)
        }
    }

    private suspend fun sendSignal(peer: String, payload: JSONObject) = withContext(Dispatchers.Default) {
        val rumor = GiftWrap.rumor(identity.pubHex, GiftWrap.KIND_SIGNAL, listOf(listOf("p", peer)), payload.toString())
        relays.publish(wrapFor(rumor, peer, GiftWrap.fuzzyExpiration(120, 180)))
    }

    // ------------------------------------------------------------------ Kontakte & Konto (dezentral)

    fun addContact(pubHex: String, name: String) {
        store.upsertContact(Contact(pubHex, name.ifBlank { Npub.short(pubHex) }, true))
        scheduleAccountPublish()
    }

    fun acceptContact(pubHex: String, name: String) = addContact(pubHex, name)

    fun removeContact(pubHex: String) {
        store.removeContact(pubHex)
        dropSession(pubHex)
        scheduleAccountPublish()
    }

    /**
     * Chat löschen (Chatliste): Alle Nachrichten werden auf deinen Geräten entfernt und als gelöscht vermerkt,
     * damit sie bei der nächsten Synchronisierung nicht zurückkommen. Zwischengespeicherte Medien (verschlüsselt
     * und entschlüsselt) werden gelöscht, ebenso unversendete Kopien im Speicher. Eigene Schlüssel für 1:1-Chats
     * gibt es nicht (sie werden bei Bedarf aus deinem Schlüssel berechnet). Auf den Relays bleiben die
     * verschlüsselten Kopien liegen – lesbar nur mit deinem Schlüssel.
     */
    suspend fun deleteChat(peer: String, alsoContact: Boolean) {
        if (isGroupChat(peer)) {
            // Gruppe: Der Ersteller löscht sie für alle, alle anderen verlassen sie (und entfernen sie bei sich).
            val gid = gidOf(peer)
            val e = store.groups.value[gid] ?: return
            withContext(Dispatchers.Default) {
                if (e.state.creator in identity.allPubs && !e.removed) groups.deleteForAll(gid) else groups.leave(gid)
            }
            return
        }
        val msgs = store.messages.value[peer].orEmpty()
        deleteMessages(peer, msgs, forEveryone = false)
        pendingAcks.entries.removeIf { it.value.first == peer }
        Notifier.cancelMessage(ctx, peer)
        if (alsoContact) removeContact(peer)
    }

    fun renameLocal(peer: String, name: String) = store.setAlias(peer, name)

    /** Blockieren: Chat wird entfernt, weitere Nachrichten werden ignoriert. Bleibt nur verschlüsselt bei dir. */
    fun block(pubHex: String) {
        store.block(pubHex)
        dropSession(pubHex)
        scheduleAccountPublish()
    }

    fun unblock(pubHex: String) {
        store.unblock(pubHex)
        scheduleAccountPublish()
    }

    /**
     * Kontaktliste und 2FA-Geheimnis liegen verschlüsselt (NIP-44, nur für dich lesbar) als
     * ersetzbares Event (Kind 30078) auf den Relays – so funktioniert das Konto auf jedem Gerät.
     */
    /**
     * Liefert null nur, wenn mindestens ein Relay die Abfrage vollständig beantwortet hat und es
     * wirklich kein Konto-Event gibt. Ohne Antwort wird abgebrochen: Sonst würde ein Login im
     * Flugmodus die 2FA überspringen und „Konto erstellen“ das bestehende Konto (Kontakte, 2FA)
     * mit einem leeren Konto überschreiben.
     */
    suspend fun fetchAccount(id: Identity = identity): JSONObject? {
        val filter = JSONObject()
            .put("kinds", JSONArray().put(30078))
            .put("authors", JSONArray().put(id.pubHex))
            .put("#d", JSONArray().put(accountTag(id.privKey)))
        val res = relays.queryWithEose(listOf(filter), timeoutMs = 12_000)
        if (res.eoseCount == 0) {
            throw IOException(ctx.getString(R.string.err_no_relay_answer))
        }
        val latest = res.events.filter { it.pubkey == id.pubHex }.maxByOrNull { it.createdAt }
            ?: return null
        return try {
            val selfKey = Nip44.conversationKey(id.privKey, id.pubHex.hexToBytes())
            JSONObject(Nip44.decrypt(latest.content, selfKey))
        } catch (e: Exception) {
            throw IOException(ctx.getString(R.string.err_account_data))
        }
    }

    /** Übernimmt Konto-Daten vom Netzwerk. Liefert das 2FA-Geheimnis (falls aktiv). */
    fun applyAccount(acc: JSONObject?): String? {
        if (acc == null) return store.totpSecret
        acc.optJSONArray("contacts")?.objects()?.forEach { o ->
            val c = Contact.fromJson(o)
            if (store.contacts.value[c.pubHex]?.accepted != true) store.upsertContact(c)
        }
        acc.optJSONArray("groups")?.strings()?.let { groups.markAcceptedElsewhere(it) }
        acc.optJSONArray("blocked")?.strings()?.filter { HEX64.matches(it) }?.let { store.mergeBlocked(it) }
        acc.optJSONObject("moved")?.let { store.mergeMoved(it) }
        val totp = acc.optString("totp").takeIf { it.isNotEmpty() }
        store.setTotp(totp)
        _totpSecret.value = totp
        return totp
    }

    fun scheduleAccountPublish() {
        synchronized(this) {
            accountPublishJob?.cancel()
            accountPublishJob = scope.launch {
                delay(1500)
                publishAccount()
            }
        }
    }

    fun publishAccount() = publishAccountAs(identity, accountJson(identity.previousKeys))

    /**
     * Konto-Daten. [previous]: frühere Schlüssel nach einem Kontoumzug – nur verschlüsselt für die eigene ID, damit
     * ein neues Gerät auch Nachrichten an die alte ID und Gruppen weiter lesen kann.
     */
    private fun accountJson(previous: List<ByteArray>): JSONObject = JSONObject()
        .put("v", 1)
        .put("totp", store.totpSecret ?: "")
        .put("contacts", JSONArray().apply {
            store.contacts.value.values.filter { it.accepted }.forEach { put(it.toJson()) }
        })
        .put("blocked", JSONArray(store.blocked.value.toList()))
        .put("groups", JSONArray(groups.acceptedGroups()))
        .put("moved", store.movedJson())
        .apply { if (previous.isNotEmpty()) put("prev", JSONArray(previous.map { it.toHex() })) }

    private fun publishAccountAs(id: Identity, acc: JSONObject) {
        val selfKey = Nip44.conversationKey(id.privKey, id.pubHex.hexToBytes())
        val ev = Event.sign(id.privKey, 30078, listOf(listOf("d", accountTag(id.privKey))), Nip44.encrypt(acc.toString(), selfKey))
        relays.publish(ev)
    }

    /**
     * Kontoumzug auf eine neue ID (H1 für Konten mit alter Schlüsselableitung bzw. schwachem Passwort):
     *  1. Forward Secrecy zurückziehen – die Sessions gehören zur alten ID.
     *  2. Allen angenommenen Kontakten die neue ID melden (signiert von alter und neuer ID).
     *  3. Konto-Event der neuen ID mit den Kontakten und den früheren Schlüsseln veröffentlichen.
     *  4. Im Konto-Event der alten ID den Umzug vermerken: Eine Anmeldung mit den alten Zugangsdaten weist darauf hin.
     * Liefert die neue Identität samt früheren Schlüsseln; damit startet der Aufrufer einen neuen Messenger.
     */
    suspend fun migrateTo(newId: Identity): Identity = withContext(Dispatchers.IO) {
        require(newId.pubHex !in identity.allPubs) { "Neue ID gleicht der alten" }
        if (settings.forwardSecrecy || RatchetStore.peers(ctx).isNotEmpty()) {
            withdrawForwardSecrecy()
            RatchetStore.peers(ctx).forEach { dropSession(it) }
        }
        val sig = AccountMove.sign(newId.privKey, identity.pubHex)
        store.contacts.value.values
            .filter { it.accepted && !isGroupChat(it.pubHex) && !store.isBlocked(it.pubHex) }
            .forEach { c ->
                val tags = listOf(listOf("p", c.pubHex), listOf("moved", newId.pubHex), listOf("sig", sig))
                relays.publish(GiftWrap.wrap(GiftWrap.rumor(identity.pubHex, GiftWrap.KIND_MOVED, tags, ""), identity.privKey, c.pubHex))
            }
        val moved = Identity(newId.privKey, newId.username, newId.kdf, listOf(identity.privKey) + identity.previousKeys)
        publishAccountAs(moved, accountJson(moved.previousKeys))
        publishAccountAs(identity, accountJson(emptyList()).put("movedTo", newId.pubHex))
        delay(3_000) // Relays Zeit zum Senden geben, bevor der Messenger neu startet
        moved
    }

    fun setTotp(secret: String?) {
        store.setTotp(secret)
        _totpSecret.value = secret
        publishAccount()
    }

    companion object {
        private const val TAG = "Messenger"
        const val MAX_MEDIA = 50L * 1024 * 1024
        private const val MAX_RUMOR_BYTES = 40_000
        /** Höchstens so weit (Sekunden) darf der Zeitstempel einer Nachricht in der Zukunft liegen. */
        private const val MAX_FUTURE_S = 10 * 60L
        /** Ersetzbares Event für App-Daten (NIP-78): Konto und PreKey-Bundle. */
        private const val KIND_APP_DATA = 30078
        /** One-Time PreKeys im Bundle: Zielzahl und Untergrenze fürs Auffüllen. */
        private const val OTK_COUNT = 50
        private const val OTK_MIN = 20
        /** Signed PreKey wöchentlich erneuern (der vorherige bleibt eine weitere Woche gültig). */
        private const val SPK_ROTATION_S = 7 * 24 * 3600L
        private const val BUNDLE_RETRY_MS = 60 * 60_000L
        private const val BUNDLE_REFRESH_MS = 12 * 60 * 60_000L
        private const val RESET_INTERVAL_MS = 60 * 60_000L
        private const val MAX_IDS_PER_EVENT = 100
        /** Spam-Schutz: höchstens so viele offene Nachrichtenanfragen und Nachrichten je Anfrage. */
        const val MAX_PENDING_REQUESTS = 30
        const val MAX_REQUEST_MESSAGES = 20
        private val HEX64 = Regex("^[0-9a-f]{64}$")
        /** Herzschlag: im Vordergrund schnell (Anrufe), im Hintergrund selten (Akku, Funkmodul darf schlafen). */
        private const val HEARTBEAT_FG_MS = 30_000L
        private const val HEARTBEAT_BG_MS = 240_000L
    }
}
