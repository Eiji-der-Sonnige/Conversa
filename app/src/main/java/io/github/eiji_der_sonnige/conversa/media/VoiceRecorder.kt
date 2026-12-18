package io.github.eiji_der_sonnige.conversa.media

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import io.github.eiji_der_sonnige.conversa.core.AppLog
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream

/**
 * Nimmt Sprachnachrichten als AAC (M4A) auf: von praktisch allen Geräten und Nostr-Clients abspielbar,
 * rund 360 KB pro Minute.
 *
 * Die Aufnahme landet in einer anonymen Datei im Arbeitsspeicher (memfd), nie auf dem Datenträger (N7): Auch nach
 * einem Absturz bleibt nichts Unverschlüsseltes zurück. MPEG-4 braucht eine Ausgabe mit Seek, ein Pipe ginge nicht.
 */
class VoiceRecorder(private val ctx: Context) {
    private var recorder: MediaRecorder? = null
    private var fd: FileDescriptor? = null
    private var startedAt = 0L

    val isRecording: Boolean get() = recorder != null

    /** Laufzeit der aktuellen Aufnahme in ms. */
    fun elapsedMs(): Long = if (recorder != null) SystemClock.elapsedRealtime() - startedAt else 0L

    /** Startet die Aufnahme; [onMaxReached] wird aufgerufen, wenn die Höchstdauer erreicht ist. */
    fun start(onMaxReached: () -> Unit) {
        cancel()
        File(ctx.cacheDir, "voice_tmp").deleteRecursively() // Reste älterer Versionen (Aufnahme als Datei)
        val out = Os.memfd_create("conversa-voice", OsConstants.MFD_CLOEXEC)
        val r = MediaRecorder(ctx).apply {
            setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION) // mit Echo-/Rauschunterdrückung
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioChannels(1)
            setAudioSamplingRate(44_100)
            setAudioEncodingBitRate(48_000)
            setMaxDuration(MAX_DURATION_MS.toInt())
            setOutputFile(out)
            setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) onMaxReached()
            }
        }
        try {
            r.prepare()
            r.start()
        } catch (e: Exception) {
            r.release()
            closeQuietly(out)
            throw e
        }
        recorder = r
        fd = out
        startedAt = SystemClock.elapsedRealtime()
    }

    /** Beendet die Aufnahme. Liefert die Audiodaten und die Dauer, oder null, wenn sie zu kurz/leer war. */
    fun stop(): Pair<ByteArray, Long>? {
        val r = recorder ?: return null
        val out = fd ?: return null
        val elapsed = elapsedMs()
        recorder = null
        fd = null
        val ok = try {
            r.stop()
            true
        } catch (e: RuntimeException) {
            false // stop() direkt nach start(): keine Audiodaten
        } finally {
            r.release()
        }
        val data = try {
            if (ok) readAll(out) else null
        } catch (e: Exception) {
            AppLog.w(TAG, "Aufnahme nicht lesbar: ${e.javaClass.simpleName}")
            null
        } finally {
            closeQuietly(out)
        }
        if (data == null || data.isEmpty() || elapsed < MIN_DURATION_MS) return null
        return data to (measureDuration(data) ?: elapsed).coerceAtMost(MAX_DURATION_MS)
    }

    fun cancel() {
        val r = recorder ?: return
        recorder = null
        try { r.stop() } catch (_: RuntimeException) {}
        r.release()
        fd?.let { closeQuietly(it) }
        fd = null
    }

    private fun readAll(f: FileDescriptor): ByteArray {
        Os.lseek(f, 0, OsConstants.SEEK_SET)
        // Der Stream schließt den Deskriptor nicht (Konstruktor mit FileDescriptor); das übernimmt closeQuietly.
        return FileInputStream(f).readBytes()
    }

    private fun closeQuietly(f: FileDescriptor) {
        try { Os.close(f) } catch (_: Exception) {}
    }

    private fun measureDuration(data: ByteArray): Long? = try {
        MediaPlayer().run {
            try {
                setDataSource(ByteArrayMediaSource(data))
                prepare()
                duration.toLong().takeIf { it > 0 }
            } finally {
                release()
            }
        }
    } catch (e: Exception) {
        AppLog.w(TAG, "Dauer nicht ermittelbar: ${e.message}")
        null
    }

    companion object {
        private const val TAG = "VoiceRecorder"
        const val MIME = "audio/mp4"
        const val MAX_DURATION_MS = 5L * 60 * 1000
        private const val MIN_DURATION_MS = 700L
    }
}
