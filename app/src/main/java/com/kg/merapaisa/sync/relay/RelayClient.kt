package com.kg.merapaisa.sync.relay

import com.kg.merapaisa.data.JsonObject
import com.kg.merapaisa.data.JsonString
import com.kg.merapaisa.data.json
import com.kg.merapaisa.data.jsonArray
import com.kg.merapaisa.data.jsonObject
import com.kg.merapaisa.data.parseJson
import com.kg.merapaisa.data.writeCompactJson
import com.kg.merapaisa.sync.crypto.DeviceKeys
import com.kg.merapaisa.sync.crypto.requestHeaders
import java.io.IOException

/** One request to the relay, signed and ready to go. */
class Request(val method: String, val path: String, val headers: Map<String, String>, val body: ByteArray)

class Reply(val status: Int, val body: String)

/** Takes a request to the relay and brings back its answer. Throws [IOException] when it can't get there. */
fun interface Carrier {
    fun carry(request: Request): Reply
}

/** The relay won't do it, and the word it gave. They are listed with its routes, in `relay/src`. */
class RelayRefused(val status: Int, val error: String) : Exception("$status $error")

/** Something answered, and it wasn't the relay. [fullToday] is Cloudflare saying that the day's requests are used up. */
class NotTheRelay(val fullToday: Boolean) : IOException("not the relay")

/** A sealed message on its way out. */
data class Posting(val id: String, val body: String)

/** A numbered one on its way in. This phone's own come without a [body]. */
data class Envelope(val seq: Long, val id: String, val body: String?)

/** One connection at the relay: its highest number, whether someone has left it, and what is new. */
data class Synced(val last: Long, val closed: Boolean, val envelopes: List<Envelope>)

data class SyncAnswer(val channels: Map<String, Synced>, val gone: List<String>, val more: Boolean)

/** What has become of a QR or link. The joiner's part of it is only told to whoever made it. */
data class InviteSeen(
    val state: String,
    val expiresAt: Long? = null,
    val joiner: String? = null,
    val channel: String? = null,
    val blob: String? = null
)

/**
 * The relay's routes, as calls. Each one waits for the network, so never from the main thread.
 *
 * Asking for the same thing twice does nothing the second time, so whoever didn't get an answer asks again.
 */
class RelayClient(
    private val keys: DeviceKeys,
    private val carrier: Carrier,
    /** What Firebase calls this phone, where it can be woken. */
    private val wakeId: () -> String? = { null },
    private val clock: () -> Long = System::currentTimeMillis
) {
    /** How far this phone's clock is from the relay's, once the relay has said so. */
    private var drift = 0L

    fun register() {
        val push = wakeId()?.let { listOf("push" to howToWake(it)) }.orEmpty()
        ask("POST", "/v1/devices", jsonObject("key" to keys.signingKey.json(), *push.toTypedArray()), registers = false)
    }

    /** From now on the relay can wake this phone by [id] when something waits for it. */
    fun wakeBy(id: String) {
        ask("PUT", "/v1/devices/me/push", jsonObject("push" to howToWake(id)))
    }

    private fun howToWake(id: String) = jsonObject("kind" to "fcm".json(), "token" to id.json())

    /** Leaves every connection, and the relay forgets this phone. */
    fun unregister() {
        ask("DELETE", "/v1/devices/me", registers = false)
    }

    fun invite(id: String, seconds: Int): InviteSeen =
        ask("POST", "/v1/invites", jsonObject("id" to id.json(), "seconds" to seconds.json())).invite()

    fun look(id: String): InviteSeen = ask("GET", "/v1/invites/$id").invite()

    fun join(id: String, channel: String, blob: String): InviteSeen =
        ask("POST", "/v1/invites/$id/join", jsonObject("channel" to channel.json(), "blob" to blob.json())).invite()

    fun accept(id: String): InviteSeen = ask("POST", "/v1/invites/$id/accept").invite()

    fun decline(id: String): InviteSeen = ask("POST", "/v1/invites/$id/decline").invite()

    fun cancel(id: String): InviteSeen = ask("POST", "/v1/invites/$id/cancel").invite()

    /**
     * The relay numbers them in this order. The numbers come back with [sync], like everyone else's. [urgent] is for
     * something a person did, which gets the other phone out of its sleep.
     */
    fun post(channel: String, messages: List<Posting>, urgent: Boolean = false) {
        val envelopes = jsonArray(messages.map { jsonObject("id" to it.id.json(), "body" to it.body.json()) })
        ask("POST", "/v1/channels/$channel/envelopes", jsonObject("envelopes" to envelopes, "urgent" to urgent.json()))
    }

    fun sync(cursors: Map<String, Long>): SyncAnswer {
        val said = ask("POST", "/v1/sync", jsonObject("cursors" to JsonObject(cursors.mapValues { it.value.json() })))
        val channels = said["channels"] as? JsonObject ?: throw NotTheRelay(fullToday = false)
        return SyncAnswer(
            channels = channels.fields.mapValues { (_, value) ->
                val channel = value as? JsonObject ?: throw NotTheRelay(fullToday = false)
                Synced(
                    last = channel.long("last") ?: 0,
                    closed = channel.bool("closed") == true,
                    envelopes = channel.objects("envelopes").orEmpty().map {
                        Envelope(it.long("seq") ?: 0, it.string("id").orEmpty(), it.string("body"))
                    }
                )
            },
            gone = said.array("gone").orEmpty().mapNotNull { (it as? JsonString)?.value },
            more = said.bool("more") == true
        )
    }

    fun leave(channel: String) {
        ask("POST", "/v1/channels/$channel/leave", registers = false)
    }

    private fun JsonObject.invite() =
        InviteSeen(string("state").orEmpty(), long("expiresAt"), string("joiner"), string("channel"), string("blob"))

    /** [registers] for a phone the relay doesn't know: one that is new, or that it forgot after a week alone. */
    private fun ask(method: String, path: String, body: JsonObject? = null, registers: Boolean = true): JsonObject {
        val bytes = body?.let { writeCompactJson(it).toByteArray(Charsets.UTF_8) } ?: ByteArray(0)
        var knowsTheTime = false
        var registered = false
        while (true) {
            val now = clock()
            val reply = carrier.carry(Request(method, path, keys.requestHeaders(method, path, now + drift, bytes), bytes))
            val said = parseJson(reply.body) as? JsonObject ?: throw NotTheRelay(fullToday = reply.status == 429)
            if (reply.status == 200) return said
            val error = said.string("error") ?: throw NotTheRelay(fullToday = false)
            val relayTime = said.long("now")
            when {
                error == "wrong_time" && relayTime != null && !knowsTheTime -> {
                    drift = relayTime - now
                    knowsTheTime = true
                }
                error == "unknown_device" && registers && !registered -> {
                    register()
                    registered = true
                }
                else -> throw RelayRefused(reply.status, error)
            }
        }
    }
}
