package io.github.eiji_der_sonnige.conversa

import io.github.eiji_der_sonnige.conversa.crypto.KdfVersion
import io.github.eiji_der_sonnige.conversa.R
import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.eiji_der_sonnige.conversa.core.ConnectionService
import io.github.eiji_der_sonnige.conversa.core.Messenger
import io.github.eiji_der_sonnige.conversa.core.Session
import io.github.eiji_der_sonnige.conversa.crypto.Identity
import io.github.eiji_der_sonnige.conversa.crypto.KeyDerivation
import io.github.eiji_der_sonnige.conversa.crypto.Npub
import io.github.eiji_der_sonnige.conversa.crypto.Secp256k1
import io.github.eiji_der_sonnige.conversa.crypto.hexToBytes
import io.github.eiji_der_sonnige.conversa.data.strings
import io.github.eiji_der_sonnige.conversa.crypto.Totp
import io.github.eiji_der_sonnige.conversa.data.AppSettings
import io.github.eiji_der_sonnige.conversa.data.AuthLimits
import io.github.eiji_der_sonnige.conversa.data.ChatMessage
import io.github.eiji_der_sonnige.conversa.data.SecureFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

sealed interface Screen {
    data object Loading : Screen
    data object Login : Screen
    /** 2FA-Abfrage beim Login bzw. App-Start (Sperre). */
    data class TotpVerify(val secret: String, val newSession: Boolean) : Screen
    data object Chats : Screen
    data class Chat(val peer: String) : Screen
    data object Settings : Screen
    data class TotpSetup(val secret: String) : Screen
    data class GroupInfo(val gid: String) : Screen
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx = app.applicationContext

    private val _screen = MutableStateFlow<Screen>(Screen.Loading)
    val screen: StateFlow<Screen> = _screen
    private val _messenger get() = Session.messenger
    val messenger: StateFlow<Messenger?> = Session.messenger
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error
    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings

    // Fehlversuche: dauerhaft gespeichert (N4), beim Start geladen, Änderungen im Hintergrund geschrieben.
    @Volatile private var loginLimit = AuthLimits.Limit()
    @Volatile private var totpLimit = AuthLimits.Limit()

    companion object {
        private const val MAX_LOGIN_ATTEMPTS = 5
        private const val LOGIN_LOCKOUT_MS = 5 * 60 * 1000L
        private const val MAX_TOTP_ATTEMPTS = 5
        private const val TOTP_LOCKOUT_BASE_MS = 30_000L
        /** Längste 2FA-Sperre: 30 s · 2^6 = 32 min. */
        private const val TOTP_LOCKOUT_MAX_MS = TOTP_LOCKOUT_BASE_MS shl 6
        private const val KEY_LOGIN = "login"
        private const val KEY_TOTP = "totp"
    }

    private fun setLoginLimit(l: AuthLimits.Limit) {
        loginLimit = l
        viewModelScope.launch(Dispatchers.IO) { AuthLimits.save(ctx, KEY_LOGIN, l) }
    }

    private fun setTotpLimit(l: AuthLimits.Limit) {
        totpLimit = l
        viewModelScope.launch(Dispatchers.IO) { AuthLimits.save(ctx, KEY_TOTP, l) }
    }

    init {
        viewModelScope.launch(Dispatchers.IO) {
            loginLimit = AuthLimits.load(ctx, KEY_LOGIN)
            totpLimit = AuthLimits.load(ctx, KEY_TOTP)
            _settings.value = AppSettings.load(ctx)
            // Läuft der Hintergrunddienst schon, wird dessen Verbindung übernommen.
            var m = Session.restore(ctx)
            // Sitzung erst nach dem Entsperren lesbar (M6): kurz auf den Start durch Session.onUnlocked warten.
            if (m == null && Session.waitingForUnlock) {
                Session.onUnlocked(ctx)
                m = withTimeoutOrNull(15_000) { Session.messenger.filterNotNull().first() }
            }
            if (m == null) {
                _screen.value = Screen.Login
                return@launch
            }
            m.activeChat = null
            val totp = m.store.totpSecret
            _screen.value = if (totp != null) Screen.TotpVerify(totp, newSession = false) else Screen.Chats
            if (_settings.value.background) ConnectionService.start(ctx)
        }
    }

    fun clearError() {
        _error.value = null
    }

    private fun startMessenger(identity: Identity): Messenger = Session.start(ctx, identity, _settings.value)

    fun setForeground(fg: Boolean) {
        Session.setForeground(fg)
    }

    // ---------------------------------------------------------------- Anmeldung

    /** Die übergebenen Passwort-Puffer gehören danach dem ViewModel und werden in jedem Fall geleert (N1). */
    fun login(username: String, password: CharArray, confirm: CharArray?, newAccount: Boolean) {
        fun wipe() {
            password.fill('\u0000')
            confirm?.fill('\u0000')
        }
        if (_busy.value) return wipe()
        val locked = AuthLimits.remainingMs(loginLimit, System.currentTimeMillis(), LOGIN_LOCKOUT_MS)
        if (locked > 0) {
            _error.value = ctx.getString(R.string.err_too_many, (locked / 1000 + 1).toInt())
            return wipe()
        }
        val user = KeyDerivation.normalizeUsername(username)
        if (user.length < 3) {
            _error.value = ctx.getString(R.string.err_username)
            return wipe()
        }
        if (newAccount) {
            KeyDerivation.passwordProblem(password, user)?.let { _error.value = ctx.getString(it); return wipe() }
            if (confirm == null || !password.contentEquals(confirm)) {
                _error.value = ctx.getString(R.string.err_pw_mismatch)
                return wipe()
            }
        }
        confirm?.fill('\u0000')
        _busy.value = true
        viewModelScope.launch {
            try {
                val (identity, m, account) = try {
                    openAccount(user, password, newAccount)
                } finally {
                    password.fill('\u0000')
                }
                // Kontoumzug (H1): Mit den alten Zugangsdaten nicht mehr anmelden, sondern auf die neue ID hinweisen.
                if (account?.has("movedTo") == true) {
                    withContext(Dispatchers.IO) { Session.stop() }
                    _screen.value = Screen.Login
                    _error.value = ctx.getString(R.string.err_account_moved)
                    return@launch
                }
                // Sicherheitsfund H1: Ein Tippfehler im Passwort (bzw. falscher Benutzername) ergibt einen anderen
                // Schlüssel und damit ein leeres „Konto“. Statt still eine leere Sitzung anzulegen, eindeutig melden.
                if (!newAccount && account == null) {
                    withContext(Dispatchers.IO) { Session.stop() }
                    _screen.value = Screen.Login
                    _error.value = ctx.getString(R.string.err_unknown_account)
                    // Falsches Passwort zählt als Fehlversuch (bisher wurden nur Netzwerkfehler gezählt).
                    recordFailedLogin(isNewAccount = false)
                    return@launch
                }
                val totp = m.applyAccount(account)
                if (newAccount && account == null) m.publishAccount()
                if (totp != null) {
                    _screen.value = Screen.TotpVerify(totp, newSession = true)
                } else {
                    finishLogin(identity)
                }
            } catch (e: Exception) {
                // Halb angemeldeten Zustand nicht weiterlaufen lassen (keine Sitzung gespeichert).
                withContext(Dispatchers.IO) { Session.stop() }
                _error.value = ctx.getString(R.string.err_login, e.message ?: "")
                recordFailedLogin(newAccount)
            } finally {
                _busy.value = false
            }
        }
    }

    private fun recordFailedLogin(isNewAccount: Boolean) {
        if (isNewAccount) return
        val fails = loginLimit.fails + 1
        if (fails >= MAX_LOGIN_ATTEMPTS) {
            setLoginLimit(AuthLimits.Limit(fails, System.currentTimeMillis() + LOGIN_LOCKOUT_MS))
            _error.value = ctx.getString(R.string.err_too_many, (LOGIN_LOCKOUT_MS / 1000).toInt())
        } else {
            setLoginLimit(loginLimit.copy(fails = fails))
        }
    }

    /**
     * Findet das Konto zu den Zugangsdaten. Bestehende Konten nutzen die alte Schlüsselableitung (V1), neue Konten
     * ab 1.4 die stärkere (V2). Da es keinen Server gibt, der die Version kennt, wird zuerst V1 versucht (alle
     * bisherigen Konten), dann V2. Gibt es keins von beiden, entsteht beim Erstellen ein neues V2-Konto; bei
     * einer reinen Anmeldung bleibt es wie bisher bei V1 (z. B. falls die Relays das Konto-Event gelöscht haben).
     */
    private suspend fun openAccount(user: String, password: CharArray, newAccount: Boolean): Triple<Identity, Messenger, JSONObject?> {
        val v1 = withContext(Dispatchers.Default) { KeyDerivation.derive(user, password, KdfVersion.V1) }
        val m1 = withContext(Dispatchers.IO) { startMessenger(v1) }
        val acc1 = withContext(Dispatchers.IO) { m1.fetchAccount() }
        if (acc1 != null) return withPrevious(v1, m1, acc1)
        val v2 = withContext(Dispatchers.Default) { KeyDerivation.derive(user, password, KdfVersion.V2) }
        val m2 = withContext(Dispatchers.IO) { startMessenger(v2) }
        val acc2 = withContext(Dispatchers.IO) { m2.fetchAccount() }
        // Den nicht gewählten Schlüssel überschreiben (N1); sein Messenger ist bereits beendet.
        if (acc2 != null || newAccount) return withPrevious(v2, m2, acc2).also { v1.wipe() }
        val m = withContext(Dispatchers.IO) { startMessenger(v1) }
        v2.wipe()
        return Triple(v1, m, null)
    }

    /**
     * Nach einem Kontoumzug stehen die früheren Schlüssel verschlüsselt im Konto-Event. Mit ihnen kommen Nachrichten
     * an die alte ID weiter an, und Gruppen funktionieren. Dann den Messenger mit allen Schlüsseln neu starten.
     */
    private suspend fun withPrevious(id: Identity, m: Messenger, acc: JSONObject?): Triple<Identity, Messenger, JSONObject?> {
        val prev = acc?.optJSONArray("prev")?.strings().orEmpty()
            .filter { Regex("^[0-9a-f]{64}$").matches(it) }.map { it.hexToBytes() }.filter { Secp256k1.isValidPrivKey(it) }
        if (prev.isEmpty()) return Triple(id, m, acc)
        val full = Identity(id.privKey, id.username, id.kdf, prev)
        return Triple(full, withContext(Dispatchers.IO) { startMessenger(full) }, acc)
    }

    /**
     * Kontoumzug auf eine neue ID (H1): gleicher Benutzername, neues Passwort, stärkere Schlüsselableitung. Die
     * Passwort-Puffer werden in jedem Fall geleert. [onDone] meldet, ob der Umzug geklappt hat.
     */
    fun migrateAccount(newPassword: CharArray, confirm: CharArray, onDone: (Boolean) -> Unit) {
        fun wipe() {
            newPassword.fill('\u0000')
            confirm.fill('\u0000')
        }
        val m = _messenger.value ?: return wipe()
        if (_busy.value) return wipe()
        val user = m.identity.username
        KeyDerivation.passwordProblem(newPassword, user)?.let { _error.value = ctx.getString(it); return wipe() }
        if (!newPassword.contentEquals(confirm)) {
            _error.value = ctx.getString(R.string.err_pw_mismatch)
            return wipe()
        }
        confirm.fill('\u0000')
        _busy.value = true
        viewModelScope.launch {
            try {
                val newId = try {
                    withContext(Dispatchers.Default) { KeyDerivation.derive(user, newPassword, KdfVersion.V2) }
                } finally {
                    newPassword.fill('\u0000')
                }
                if (newId.pubHex in m.identity.allPubs) {
                    newId.wipe()
                    _error.value = ctx.getString(R.string.err_move_same)
                    return@launch onDone(false)
                }
                if (withContext(Dispatchers.IO) { m.fetchAccount(newId) } != null) {
                    newId.wipe()
                    _error.value = ctx.getString(R.string.err_move_exists)
                    return@launch onDone(false)
                }
                val moved = m.migrateTo(newId)
                withContext(Dispatchers.IO) {
                    Session.save(ctx, moved)
                    startMessenger(moved)
                }
                _error.value = ctx.getString(R.string.move_ok)
                onDone(true)
            } catch (e: Exception) {
                _error.value = ctx.getString(R.string.err_move, e.message ?: "")
                onDone(false)
            } finally {
                _busy.value = false
            }
        }
    }

    private suspend fun finishLogin(identity: Identity) {
        withContext(Dispatchers.IO) {
            Session.save(ctx, identity)
        }
        setLoginLimit(AuthLimits.Limit())
        _screen.value = Screen.Chats
        if (_settings.value.background) ConnectionService.start(ctx)
    }

    fun verifyTotp(code: String) {
        val st = _screen.value as? Screen.TotpVerify ?: return
        val now = System.currentTimeMillis()
        val locked = AuthLimits.remainingMs(totpLimit, now, TOTP_LOCKOUT_MAX_MS)
        if (locked > 0) {
            _error.value = ctx.getString(R.string.err_too_many, (locked / 1000 + 1).toInt())
            return
        }
        if (checkTotp(st.secret, code)) {
            setTotpLimit(AuthLimits.Limit())
            val m = _messenger.value ?: return
            viewModelScope.launch {
                if (st.newSession) finishLogin(m.identity) else _screen.value = Screen.Chats
            }
        } else {
            val fails = totpLimit.fails + 1
            val until = if (fails >= MAX_TOTP_ATTEMPTS) {
                now + (TOTP_LOCKOUT_BASE_MS shl minOf(fails - MAX_TOTP_ATTEMPTS, 6))
            } else totpLimit.lockedUntil
            setTotpLimit(AuthLimits.Limit(fails, until))
            _error.value = ctx.getString(R.string.err_wrong_code) + clockHint()
        }
    }

    fun logout() {
        viewModelScope.launch(Dispatchers.IO) {
            _messenger.value?.beforeLogout()
            ConnectionService.stop(ctx)
            Session.stop()
            SecureFiles.wipeAll(ctx)
            _settings.value = AppSettings()
            _screen.value = Screen.Login
        }
    }

    /** Prüft mit Netzwerkzeit (Relays) und zusätzlich mit der Geräteuhr. */
    private fun checkTotp(secret: String, code: String): Boolean =
        Totp.verify(secret, code, io.github.eiji_der_sonnige.conversa.core.NetworkTime.now()) || Totp.verify(secret, code)

    private fun clockHint(): String {
        val nt = io.github.eiji_der_sonnige.conversa.core.NetworkTime
        val off = nt.offsetMillis / 1000
        return when {
            !nt.hasSamples -> ctx.getString(R.string.hint_no_net_time)
            kotlin.math.abs(off) >= 30 -> ctx.getString(R.string.hint_clock_off, off.toInt())
            else -> ""
        }
    }

    // ---------------------------------------------------------------- 2FA-Einrichtung

    fun startTotpSetup() {
        _screen.value = Screen.TotpSetup(Totp.newSecret())
    }

    fun confirmTotpSetup(secret: String, code: String) {
        if (!checkTotp(secret, code)) {
            _error.value = ctx.getString(R.string.err_invalid_code) + clockHint()
            return
        }
        _messenger.value?.setTotp(secret)
        _screen.value = Screen.Settings
    }

    fun disableTotp(code: String): Boolean {
        val m = _messenger.value ?: return false
        val secret = m.totpSecret.value ?: return true
        if (!checkTotp(secret, code)) {
            _error.value = ctx.getString(R.string.err_wrong_code) + clockHint()
            return false
        }
        m.setTotp(null)
        return true
    }

    // ---------------------------------------------------------------- Navigation & Chat

    fun navigate(s: Screen) {
        _messenger.value?.activeChat = (s as? Screen.Chat)?.peer
        _screen.value = s
    }

    fun addContact(input: String, name: String): Boolean {
        val pub = Npub.parse(input)
        val m = _messenger.value ?: return false
        if (pub == null) {
            _error.value = ctx.getString(R.string.err_invalid_id)
            return false
        }
        if (pub == m.identity.pubHex) {
            _error.value = ctx.getString(R.string.err_own_id)
            return false
        }
        m.addContact(pub, name.trim())
        return true
    }

    fun sendText(peer: String, text: String) {
        val m = _messenger.value ?: return
        viewModelScope.launch {
            try { m.sendText(peer, text) } catch (e: Exception) { _error.value = e.message }
        }
    }

    fun sendMedia(peer: String, uri: Uri) {
        val m = _messenger.value ?: return
        viewModelScope.launch {
            try { m.sendMedia(peer, uri) } catch (e: Exception) { _error.value = ctx.getString(R.string.err_send, e.message ?: "") }
        }
    }

    fun resend(msg: ChatMessage) {
        val m = _messenger.value ?: return
        viewModelScope.launch { m.resend(msg) }
    }

    fun sendVoice(peer: String, audio: ByteArray, durationMs: Long) {
        val m = _messenger.value ?: return
        viewModelScope.launch {
            try { m.sendVoice(peer, audio, durationMs) } catch (e: Exception) { _error.value = ctx.getString(R.string.err_voice, e.message ?: "") }
        }
    }

    fun deleteMessages(peer: String, msgs: List<ChatMessage>, forEveryone: Boolean) {
        val m = _messenger.value ?: return
        viewModelScope.launch {
            try { m.deleteMessages(peer, msgs, forEveryone) } catch (e: Exception) { _error.value = ctx.getString(R.string.err_delete, e.message ?: "") }
        }
    }

    fun deleteChat(peer: String, alsoContact: Boolean) {
        val m = _messenger.value ?: return
        viewModelScope.launch {
            try { m.deleteChat(peer, alsoContact) } catch (e: Exception) { _error.value = ctx.getString(R.string.err_delete, e.message ?: "") }
        }
    }

    /** Liest npub-Eingaben (eine pro Zeile/Komma); null bei einer ungültigen ID (Fehler wird angezeigt). */
    private fun parseIds(input: String): Set<String>? {
        val out = mutableSetOf<String>()
        for (raw in input.split(Regex("[\\s,;]+")).filter { it.isNotBlank() }) {
            val pub = Npub.parse(raw) ?: run { _error.value = ctx.getString(R.string.err_invalid_ids, raw.take(24)); return null }
            out.add(pub)
        }
        return out
    }

    fun createGroup(name: String, selected: Set<String>, extraIds: String): Boolean {
        val m = _messenger.value ?: return false
        if (name.isBlank()) { _error.value = ctx.getString(R.string.err_group_name); return false }
        val extra = parseIds(extraIds) ?: return false
        viewModelScope.launch {
            try {
                val gid = withContext(Dispatchers.Default) { m.groups.create(name, selected + extra) }
                navigate(Screen.Chat(io.github.eiji_der_sonnige.conversa.data.groupChatKey(gid)))
            } catch (e: Exception) {
                _error.value = ctx.getString(R.string.err_group_action, e.message ?: "")
            }
        }
        return true
    }

    fun inviteToGroup(gid: String, selected: Set<String>, extraIds: String): Boolean {
        val extra = parseIds(extraIds) ?: return false
        val all = (selected + extra) - (_messenger.value?.identity?.pubHex ?: "")
        if (all.isEmpty()) return true
        groupAction { g -> all.forEach { g.addMember(gid, it) } }
        return true
    }

    /** Gruppenaktionen signieren und verschlüsseln (rechenintensiv) – daher im Hintergrund. */
    fun groupAction(block: (io.github.eiji_der_sonnige.conversa.core.GroupService) -> Unit) {
        val m = _messenger.value ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) { block(m.groups) }
            } catch (e: Exception) {
                _error.value = ctx.getString(R.string.err_group_action, e.message ?: "")
            }
        }
    }

    fun showError(msg: String) {
        _error.value = msg
    }

    /** Einstellungen ohne Netzwerkbezug: werden sofort übernommen, ohne die Verbindungen neu aufzubauen. */
    fun saveLocalSettings(
        readReceipts: Boolean,
        background: Boolean,
        autoLoadMedia: Boolean = _settings.value.autoLoadMedia,
        forwardSecrecy: Boolean = _settings.value.forwardSecrecy,
    ) {
        val old = _settings.value
        val s = old.copy(readReceipts = readReceipts, background = background, autoLoadMedia = autoLoadMedia,
            forwardSecrecy = forwardSecrecy)
        viewModelScope.launch(Dispatchers.IO) {
            AppSettings.save(ctx, s)
            _settings.value = s
            _messenger.value?.settings = s
            if (old.forwardSecrecy != s.forwardSecrecy) _messenger.value?.onForwardSecrecyChanged(s.forwardSecrecy)
            if (s.background) ConnectionService.start(ctx) else ConnectionService.stop(ctx)
        }
    }

    fun saveSettings(input: AppSettings) {
        val s = input.copy(
            relays = input.relays.ifEmpty { AppSettings.DEFAULT_RELAYS },
            blossomServers = input.blossomServers.ifEmpty { AppSettings.DEFAULT_BLOSSOM },
        )
        viewModelScope.launch(Dispatchers.IO) {
            AppSettings.save(ctx, s)
            _settings.value = s
            // Messenger mit neuen Netzwerkeinstellungen neu starten.
            _messenger.value?.let { startMessenger(it.identity) }
        }
    }

    override fun onCleared() {
        // Mit Hintergrundempfang läuft die Verbindung weiter, sonst wird sie beim Schließen der App beendet.
        if (!_settings.value.background) Session.stop()
    }
}
