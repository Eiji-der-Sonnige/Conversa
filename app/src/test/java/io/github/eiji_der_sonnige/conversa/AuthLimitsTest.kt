package io.github.eiji_der_sonnige.conversa

import io.github.eiji_der_sonnige.conversa.data.AuthLimits
import org.junit.Assert.assertEquals
import org.junit.Test

/** N4: Sperre nach Fehlversuchen – Restzeit, auch bei zurückgestellter Uhr begrenzt. */
class AuthLimitsTest {
    private val max = 5 * 60_000L

    @Test
    fun remainingLockTime() {
        val now = 1_000_000L
        assertEquals(0, AuthLimits.remainingMs(AuthLimits.Limit(), now, max))
        assertEquals(0, AuthLimits.remainingMs(AuthLimits.Limit(5, now - 1), now, max)) // abgelaufen
        assertEquals(60_000, AuthLimits.remainingMs(AuthLimits.Limit(5, now + 60_000), now, max))
        // Uhr um eine Woche zurückgestellt: höchstens die längste mögliche Sperre, nicht eine Woche
        assertEquals(max, AuthLimits.remainingMs(AuthLimits.Limit(5, now + 7 * 24 * 3600_000L), now, max))
    }
}
