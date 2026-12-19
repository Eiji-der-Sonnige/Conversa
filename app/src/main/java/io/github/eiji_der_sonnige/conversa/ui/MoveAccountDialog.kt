package io.github.eiji_der_sonnige.conversa.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.eiji_der_sonnige.conversa.MainViewModel
import io.github.eiji_der_sonnige.conversa.R

/**
 * Kontoumzug auf eine neue ID mit neuem Passwort (H1 für Bestandskonten). Passwörter wie beim Login nur in
 * TextFieldState (N1), beim Schließen geleert.
 */
@Composable
fun MoveAccountDialog(vm: MainViewModel, username: String, onDismiss: () -> Unit) {
    val busy by vm.busy.collectAsState()
    val pw = remember { TextFieldState() }
    val pw2 = remember { TextFieldState() }
    DisposableEffect(Unit) {
        onDispose {
            pw.clearText()
            pw2.clearText()
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.move_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.move_text), style = MaterialTheme.typography.bodySmall)
                OutlinedSecureTextField(pw, Modifier.fillMaxWidth(), enabled = !busy,
                    label = { Text(stringResource(R.string.new_password)) },
                    textObfuscationMode = TextObfuscationMode.Hidden)
                OutlinedSecureTextField(pw2, Modifier.fillMaxWidth(), enabled = !busy,
                    label = { Text(stringResource(R.string.password_repeat)) },
                    textObfuscationMode = TextObfuscationMode.Hidden)
                if (pw.text.isNotEmpty()) {
                    val problem = passwordProblem(pw, username)?.let { stringResource(it) }
                    Text(
                        problem ?: stringResource(R.string.password_ok),
                        color = if (problem == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (busy) CircularProgressIndicator()
            }
        },
        confirmButton = {
            TextButton(
                { vm.migrateAccount(pw.toCharArray(), pw2.toCharArray()) { ok -> if (ok) onDismiss() } },
                enabled = !busy && pw.text.isNotEmpty() && pw2.text.isNotEmpty()
            ) { Text(stringResource(R.string.move_confirm)) }
        },
        dismissButton = { TextButton(onDismiss, enabled = !busy) { Text(stringResource(R.string.cancel)) } }
    )
}
