package io.github.eiji_der_sonnige.conversa.data

import android.content.Context
import io.github.eiji_der_sonnige.conversa.nostr.Event
import org.json.JSONArray
import org.json.JSONObject

/**
 * Eingangspuffer für die Zeit, in der das Gerät gesperrt ist (Sicherheitsfund M6): Der Verlauf ist dann nicht
 * speicherbar, deshalb werden eingehende Gift Wraps unverändert hier abgelegt. Sie sind ohnehin Ende-zu-Ende-
 * verschlüsselt; die Datei liegt zusätzlich unter dem Empfangsschlüssel. Nach dem Entsperren übernimmt der
 * Messenger sie in den Verlauf (auch nach einem Neustart der App) und leert den Puffer.
 */
object Inbox {
    private const val MAX_EVENTS = 1000
    private const val MAX_BYTES = 4 * 1024 * 1024

    @Synchronized
    fun append(ctx: Context, wrap: Event) {
        val arr = SecureFiles.read(ctx, SecureFiles.INBOX)?.let { try { JSONArray(String(it)) } catch (e: Exception) { null } } ?: JSONArray()
        val json = wrap.toJson()
        val size = arr.toString().length + json.toString().length
        if (arr.length() >= MAX_EVENTS || size > MAX_BYTES) return // Relays liefern den Rest beim nächsten Abgleich
        arr.put(json)
        SecureFiles.write(ctx, SecureFiles.INBOX, arr.toString().toByteArray())
    }

    @Synchronized
    fun read(ctx: Context): List<Event> {
        val arr = SecureFiles.read(ctx, SecureFiles.INBOX)?.let { try { JSONArray(String(it)) } catch (e: Exception) { null } }
            ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            try { Event.fromJson(arr.getJSONObject(i) as JSONObject) } catch (e: Exception) { null }
        }
    }

    @Synchronized
    fun clear(ctx: Context) = SecureFiles.delete(ctx, SecureFiles.INBOX)
}
