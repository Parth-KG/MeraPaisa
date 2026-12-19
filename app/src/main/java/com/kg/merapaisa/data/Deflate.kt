package com.kg.merapaisa.data

import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

internal fun deflate(input: ByteArray): ByteArray {
    val deflater = Deflater(Deflater.BEST_COMPRESSION)
    try {
        deflater.setInput(input)
        deflater.finish()
        val out = ByteArrayOutputStream(input.size / 2 + 32)
        val buffer = ByteArray(4096)
        while (!deflater.finished()) {
            val n = deflater.deflate(buffer)
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    } finally {
        deflater.end()
    }
}

/**
 * Null if the bytes are not valid deflate, or if they expand past [maxBytes].
 *
 * The cap is the one that matters: a few hundred bytes of crafted link can otherwise inflate to
 * gigabytes, and this runs on someone's phone because they tapped a message in a chat.
 */
internal fun inflate(input: ByteArray, maxBytes: Int): ByteArray? {
    val inflater = Inflater()
    try {
        inflater.setInput(input)
        val out = ByteArrayOutputStream(minOf(input.size * 3 + 32, maxBytes))
        val buffer = ByteArray(4096)
        while (!inflater.finished()) {
            val n = try {
                inflater.inflate(buffer)
            } catch (e: DataFormatException) {
                return null
            }
            // Nothing came out and it is not finished: truncated input, not a pause. Without
            // this the loop would spin forever on a clipped link.
            if (n == 0 && !inflater.finished()) return null
            if (out.size() + n > maxBytes) return null
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    } finally {
        inflater.end()
    }
}
