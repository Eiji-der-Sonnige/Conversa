package io.github.eiji_der_sonnige.conversa

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import io.github.eiji_der_sonnige.conversa.core.Session
import io.github.eiji_der_sonnige.conversa.ui.ConversaRoot
import io.github.eiji_der_sonnige.conversa.ui.theme.ConversaTheme

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Verhindert Screenshots, Bildschirmaufnahmen und Vorschau im App-Umschalter.
        // Nur in Debug-Builds (nicht veröffentlicht) abgeschaltet, damit automatisierte UI-Tests möglich sind.
        val debuggable = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (!debuggable) {
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        }
        enableEdgeToEdge()
        setContent {
            ConversaTheme {
                ConversaRoot(vm)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        vm.setForeground(true)
        Session.onUnlocked(this) // Wartendes aus der Zeit der Gerätesperre nachholen (M6)
    }

    override fun onStop() {
        vm.setForeground(false)
        super.onStop()
    }
}
