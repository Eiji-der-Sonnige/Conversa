package io.github.eiji_der_sonnige.conversa.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class AppSettings(
    val relays: List<String> = DEFAULT_RELAYS,
    val blossomServers: List<String> = DEFAULT_BLOSSOM,
    /**
     * STUN-Server für Anrufe (N9). Erfahren bei jedem Anruf IP-Adresse und Zeitpunkt. Leer = kein STUN (dann nur
     * direkte Verbindung im selben Netz bzw. über TURN).
     */
    val stunServers: List<String> = DEFAULT_STUN,
    val turnUrl: String = "",
    val turnUser: String = "",
    val turnPass: String = "",
    val relayOnlyCalls: Boolean = false,
    val useTor: Boolean = false,
    /** Lesebestätigungen senden (und die der anderen anzeigen) – wie bei gängigen Messengern gegenseitig. */
    val readReceipts: Boolean = true,
    /** Hintergrunddienst: bleibt mit den Relays verbunden, auch wenn die App nicht geöffnet ist. */
    val background: Boolean = false,
    /** Bilder und Sprachnachrichten angenommener Kontakte sofort laden. Aus: erst nach Tippen. */
    val autoLoadMedia: Boolean = true,
    /**
     * Forward Secrecy (Double Ratchet, H2) – gilt nur für dieses Gerät. Nur sinnvoll, wenn das Konto auf genau
     * einem Gerät genutzt wird: Per Ratchet verschlüsselte Nachrichten kann nur dieses Gerät lesen.
     */
    val forwardSecrecy: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("relays", JSONArray(relays))
        .put("blossom", JSONArray(blossomServers))
        .put("stun", JSONArray(stunServers))
        .put("turnUrl", turnUrl).put("turnUser", turnUser).put("turnPass", turnPass)
        .put("relayOnly", relayOnlyCalls).put("tor", useTor)
        .put("receipts", readReceipts).put("background", background)
        .put("autoMedia", autoLoadMedia)
        .put("fs", forwardSecrecy)

    companion object {
        val DEFAULT_RELAYS = listOf(
            "wss://relay.damus.io",
            "wss://nos.lol",
            "wss://relay.primal.net",
            "wss://nostr.mom",
            "wss://relay.snort.social",
        )
        // Nur Server, die verschlüsselte (nicht erkennbare) Dateien annehmen – getestet am 21.11.2026.
        val DEFAULT_BLOSSOM = listOf(
            "https://nostr.download",
            "https://blossom.yakihonne.com",
            "https://files.sovbit.host",
        )
        // Voreinstellung bis v1.2.0 – diese Server lehnen verschlüsselte Dateien ab (HTTP 415).
        private val OLD_DEFAULT_BLOSSOM = listOf("https://blossom.primal.net", "https://blossom.band")
        val DEFAULT_STUN = listOf("stun:stun.l.google.com:19302", "stun:stun.cloudflare.com:3478")
        const val FILE = "settings.json"

        fun load(ctx: Context): AppSettings {
            val o = SecureFiles.readJson(ctx, FILE) ?: return AppSettings()
            return AppSettings(
                relays = o.optJSONArray("relays")?.strings()?.takeIf { it.isNotEmpty() } ?: DEFAULT_RELAYS,
                blossomServers = o.optJSONArray("blossom")?.strings()
                    ?.takeIf { it.isNotEmpty() && it != OLD_DEFAULT_BLOSSOM } ?: DEFAULT_BLOSSOM,
                // Fehlt der Eintrag (ältere Einstellungen): Voreinstellung. Leere Liste bleibt leer (= STUN aus).
                stunServers = o.optJSONArray("stun")?.strings() ?: DEFAULT_STUN,
                turnUrl = o.optString("turnUrl"),
                turnUser = o.optString("turnUser"),
                turnPass = o.optString("turnPass"),
                relayOnlyCalls = o.optBoolean("relayOnly"),
                useTor = o.optBoolean("tor"),
                readReceipts = o.optBoolean("receipts", true),
                background = o.optBoolean("background", false),
                autoLoadMedia = o.optBoolean("autoMedia", true),
                forwardSecrecy = o.optBoolean("fs", false),
            )
        }

        fun save(ctx: Context, s: AppSettings) = SecureFiles.writeJson(ctx, FILE, s.toJson())
    }
}
