package com.kg.merapaisa.sync.relay

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** Reaches the relay at [address] over HTTPS, the way the app asks for exchange rates. */
class HttpCarrier(private val address: String, private val version: String) : Carrier {

    override fun carry(request: Request): Reply {
        val connection = (URL(address + request.path).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = false
            requestMethod = request.method
            // Cloudflare turns away some of the names that libraries give themselves.
            setRequestProperty("User-Agent", "MeraPaisa/$version")
            request.headers.forEach { (name, value) -> setRequestProperty(name, value) }
        }
        try {
            // Everything but a deletion has a body, and its signature covers it.
            if (request.method == "POST" || request.method == "PUT") {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setFixedLengthStreamingMode(request.body.size)
                connection.outputStream.use { it.write(request.body) }
            }
            val status = connection.responseCode
            val stream = if (status < 400) connection.inputStream else connection.errorStream
            return Reply(status, stream?.use { it.readUpTo(MAX_REPLY_BYTES) }.orEmpty())
        } finally {
            connection.disconnect()
        }
    }

    /** Anything longer than the relay ever sends isn't from it, and reads as nothing. */
    private fun InputStream.readUpTo(max: Int): String {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(16_384)
        while (true) {
            val n = read(buffer)
            if (n < 0) return bytes.toString("UTF-8")
            bytes.write(buffer, 0, n)
            if (bytes.size() > max) return ""
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 20_000

        /** The relay hands over at most 256 KB of messages at a time, or one large one, and their ids. */
        const val MAX_REPLY_BYTES = 1_048_576
    }
}
