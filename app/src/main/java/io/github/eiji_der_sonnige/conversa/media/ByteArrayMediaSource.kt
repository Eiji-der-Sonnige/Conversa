package io.github.eiji_der_sonnige.conversa.media

import android.media.MediaDataSource

/**
 * Spielt entschlüsselte Medien direkt aus dem Arbeitsspeicher ab (MediaPlayer), statt sie dafür unverschlüsselt in
 * eine Datei zu schreiben (N7).
 */
class ByteArrayMediaSource(private val data: ByteArray) : MediaDataSource() {
    override fun getSize(): Long = data.size.toLong()

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position >= data.size) return -1
        val n = minOf(size.toLong(), data.size - position).toInt()
        System.arraycopy(data, position.toInt(), buffer, offset, n)
        return n
    }

    override fun close() {}
}
