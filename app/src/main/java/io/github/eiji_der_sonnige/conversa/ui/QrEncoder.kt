package io.github.eiji_der_sonnige.conversa.ui

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter

/**
 * QR-Code mit Selbstprüfung. ZXing findet einen kleinen Teil der Codes (bei Kontakt-IDs etwa 0,3–1 %) in der
 * automatisch gewählten Maske nicht wieder, weil zufällige Datenmuster den Suchmarkierungen ähneln. Deshalb wird
 * jeder Code probehalber gelesen und bei Bedarf mit einer anderen Maske neu erzeugt – Inhalt und Lesbarkeit für
 * andere Scanner bleiben gleich, nur das Füllmuster ändert sich.
 */
object QrEncoder {
    fun encode(text: String, size: Int): BitMatrix {
        val base = mapOf<EncodeHintType, Any>(EncodeHintType.MARGIN to 1)
        val auto = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, base)
        if (readable(auto, text, size)) return auto
        for (mask in 0..7) {
            val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, base + (EncodeHintType.QR_MASK_PATTERN to mask))
            if (readable(m, text, size)) return m
        }
        return auto
    }

    private fun readable(m: BitMatrix, text: String, size: Int): Boolean {
        val luminance = ByteArray(size * size) { i -> if (m.get(i % size, i / size)) 0 else 255.toByte() }
        return QrDecoder.decode(QrDecoder.reader(), luminance, size, size, size) == text
    }
}
