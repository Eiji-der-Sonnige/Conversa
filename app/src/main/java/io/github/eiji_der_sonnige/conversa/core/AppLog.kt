package io.github.eiji_der_sonnige.conversa.core

import android.util.Log
import io.github.eiji_der_sonnige.conversa.BuildConfig

/**
 * Logausgaben nur in Debug-Builds (Sicherheitsfund N6). Im Release landen keine Relay-Adressen, Fehlermeldungen
 * oder Ablaufdetails im System-Log, das per ADB auslesbar wäre. R8 kann Log-Aufrufe hier nicht entfernen, weil die
 * Optimierung abgeschaltet ist (siehe proguard-rules.pro) – deshalb diese Weiche.
 */
object AppLog {
    private val enabled = BuildConfig.DEBUG

    fun i(tag: String, msg: String) {
        if (enabled) Log.i(tag, msg)
    }

    fun w(tag: String, msg: String, e: Throwable? = null) {
        if (enabled) Log.w(tag, msg, e)
    }

    fun e(tag: String, msg: String, e: Throwable? = null) {
        if (enabled) Log.e(tag, msg, e)
    }
}
