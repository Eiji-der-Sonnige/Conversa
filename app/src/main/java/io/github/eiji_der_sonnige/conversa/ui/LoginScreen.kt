package io.github.eiji_der_sonnige.conversa.ui

import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import io.github.eiji_der_sonnige.conversa.R
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.TextButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.eiji_der_sonnige.conversa.MainViewModel
import io.github.eiji_der_sonnige.conversa.crypto.KeyDerivation

@Composable
fun LoginScreen(vm: MainViewModel) {
    val busy by vm.busy.collectAsState()
    var user by remember { mutableStateOf("") }
    // Passwörter nicht als String-State (N1): TextFieldState lässt sich leeren, und die sichere Variante des
    // Textfelds verbietet Kopieren und Vorschläge. Bewusst nicht rememberSaveable (kein Passwort im Bundle).
    val pw = remember { TextFieldState() }
    val pw2 = remember { TextFieldState() }
    DisposableEffect(Unit) {
        onDispose {
            pw.clearText()
            pw2.clearText()
        }
    }
    var newAccount by remember { mutableStateOf(false) }
    var show by remember { mutableStateOf(false) }
    var accepted by remember { mutableStateOf(false) }
    var legal by remember { mutableStateOf<Pair<String, String>?>(null) }
    legal?.let { (title, path) -> AssetTextDialog(title, path) { legal = null } }
    val obfuscation = if (show) TextObfuscationMode.Visible else TextObfuscationMode.Hidden

    Column(
        Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Spacer(Modifier.height(24.dp))
        Image(painterResource(R.drawable.conversa_logo), stringResource(R.string.logo), Modifier.size(120.dp))
        Text("Conversa", style = MaterialTheme.typography.headlineLarge)
        Text(
            stringResource(R.string.tagline),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            user, { user = it }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.username)) }, singleLine = true, enabled = !busy
        )
        OutlinedSecureTextField(
            pw, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.password)) }, enabled = !busy,
            textObfuscationMode = obfuscation,
            trailingIcon = {
                IconButton({ show = !show }) {
                    Icon(if (show) Icons.Default.VisibilityOff else Icons.Default.Visibility, stringResource(R.string.show))
                }
            }
        )
        if (newAccount) {
            OutlinedSecureTextField(
                pw2, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.password_repeat)) }, enabled = !busy,
                textObfuscationMode = obfuscation,
            )
            val problem = if (pw.text.isEmpty()) null else passwordProblem(pw, user)?.let { stringResource(it) }
            Text(
                problem ?: stringResource(R.string.password_ok),
                color = if (problem == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        } else if (pw.text.isNotEmpty() && passwordProblem(pw, user) != null) {
            // Sicherheitsfund H1: bei der Anmeldung warnen, wenn das Passwort offline erratbar wäre.
            Text(
                stringResource(R.string.pw_weak_warning),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.new_account), Modifier.weight(1f))
            Switch(newAccount, { newAccount = it }, enabled = !busy)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(accepted, { accepted = it }, enabled = !busy)
            Text(
                stringResource(R.string.accept_terms),
                style = MaterialTheme.typography.bodySmall
            )
        }
        Row {
            val termsTitle = stringResource(R.string.terms)
            val privacyTitle = stringResource(R.string.privacy)
            TextButton({ legal = termsTitle to "legal/nutzungsbedingungen.txt" }) { Text(termsTitle) }
            TextButton({ legal = privacyTitle to "legal/datenschutz.txt" }) { Text(stringResource(R.string.privacy_short)) }
        }
        Button(
            onClick = {
                vm.login(user, pw.toCharArray(), if (newAccount) pw2.toCharArray() else null, newAccount)
            },
            enabled = !busy && user.isNotBlank() && pw.text.isNotEmpty() && accepted,
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                Spacer(Modifier.size(12.dp))
                Text(stringResource(R.string.computing_key))
            } else {
                Text(stringResource(if (newAccount) R.string.create_account else R.string.login))
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Text(
                stringResource(R.string.login_info),
                Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

/** Inhalt als CharArray, ohne einen String zu erzeugen. Der Empfänger muss das Array danach leeren. */
internal fun TextFieldState.toCharArray(): CharArray = text.let { t -> CharArray(t.length) { t[it] } }

/** Passwortprüfung auf einer Kopie, die gleich wieder geleert wird. */
internal fun passwordProblem(state: TextFieldState, user: String): Int? {
    val chars = state.toCharArray()
    return try { KeyDerivation.passwordProblem(chars, user) } finally { chars.fill('\u0000') }
}
