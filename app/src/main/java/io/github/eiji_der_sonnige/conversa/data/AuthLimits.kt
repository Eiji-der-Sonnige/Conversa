package io.github.eiji_der_sonnige.conversa.data

import android.content.Context
import org.json.JSONObject

/**
 * Fehlversuche bei Anmeldung und 2FA, verschlüsselt gespeichert (Sicherheitsfund N4): Ein Neustart der App setzt
 * die Sperre nicht mehr zurück. Abmelden löscht alle lokalen Daten und damit auch diese Zähler – danach ist aber
 * ohnehin wieder das Passwort nötig.
 */
object AuthLimits {
    data class Limit(val fails: Int = 0, val lockedUntil: Long = 0)

    @Synchronized
    fun load(ctx: Context, key: String): Limit = try {
        SecureFiles.readJson(ctx, SecureFiles.LIMITS)?.optJSONObject(key)
            ?.let { Limit(it.optInt("fails"), it.optLong("until")) } ?: Limit()
    } catch (e: Exception) {
        Limit()
    }

    @Synchronized
    fun save(ctx: Context, key: String, limit: Limit) {
        val o = try { SecureFiles.readJson(ctx, SecureFiles.LIMITS) } catch (e: Exception) { null } ?: JSONObject()
        o.put(key, JSONObject().put("fails", limit.fails).put("until", limit.lockedUntil))
        SecureFiles.writeJson(ctx, SecureFiles.LIMITS, o)
    }

    /**
     * Verbleibende Sperre in Millisekunden. Wurde die Uhr zurückgestellt, wird höchstens [maxLockMs] gewartet,
     * statt einer unbegrenzten Sperre.
     */
    fun remainingMs(limit: Limit, now: Long, maxLockMs: Long): Long =
        (limit.lockedUntil - now).coerceIn(0, maxLockMs)
}
