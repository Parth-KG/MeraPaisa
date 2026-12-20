package com.kg.merapaisa.sync.relay

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/** What really goes over the network, which the pretend relay never sees. */
class HttpCarrierTest {
    private val heard = ArrayList<Pair<String, String>>()
    private val server = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
    private val listening = thread(isDaemon = true) {
        while (!server.isClosed) {
            val socket = try { server.accept() } catch (e: Exception) { break }
            socket.use {
                val input = DataInputStream(it.getInputStream().buffered())
                fun line(): String {
                    val text = StringBuilder()
                    while (true) {
                        val b = input.read()
                        if (b < 0 || b == '\n'.code) return text.toString().trimEnd('\r')
                        text.append(b.toChar())
                    }
                }
                val method = line().substringBefore(' ')
                var length = 0
                while (true) {
                    val header = line()
                    if (header.isEmpty()) break
                    if (header.startsWith("content-length:", ignoreCase = true)) length = header.substringAfter(':').trim().toInt()
                }
                val body = ByteArray(length).also(input::readFully).toString(Charsets.UTF_8)
                synchronized(heard) { heard += method to body }
                val answer = """{"ok":true}"""
                it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${answer.length}\r\nConnection: close\r\n\r\n$answer".toByteArray())
            }
        }
    }
    private val carrier = HttpCarrier("http://127.0.0.1:${server.localPort}", "test")

    @After
    fun stop() = server.close()

    @Test
    fun `every request that has a body sends it`() {
        for (method in listOf("POST", "PUT", "DELETE")) {
            val body = if (method == "DELETE") "" else """{"said":"$method"}"""
            assertEquals(200, carrier.carry(Request(method, "/v1/x", emptyMap(), body.toByteArray())).status)
        }
        assertEquals(listOf("POST" to """{"said":"POST"}""", "PUT" to """{"said":"PUT"}""", "DELETE" to ""), synchronized(heard) { heard.toList() })
    }
}
