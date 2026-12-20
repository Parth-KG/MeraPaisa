package com.kg.merapaisa.sync.relay

import com.kg.merapaisa.data.JsonNumber
import com.kg.merapaisa.data.JsonObject
import com.kg.merapaisa.data.JsonValue
import com.kg.merapaisa.data.base64UrlDecode
import com.kg.merapaisa.data.json
import com.kg.merapaisa.data.jsonArray
import com.kg.merapaisa.data.jsonObject
import com.kg.merapaisa.data.parseJson
import com.kg.merapaisa.data.writeCompactJson
import com.kg.merapaisa.sync.crypto.deviceIdOf
import com.kg.merapaisa.sync.crypto.signedBy
import com.kg.merapaisa.sync.crypto.signedRequest
import java.io.IOException
import kotlin.math.abs

/** Takes requests to a [FakeRelay] as the network takes them to the real one, and checks who signed them. */
class PretendNetwork(val relay: FakeRelay) : Carrier {
    private val signKeys = HashMap<String, String>()

    /** What was asked, as "POST /v1/sync". */
    val asked = ArrayList<String>()

    /** No signal, for everyone. */
    var down = false

    /** Runs before the relay hears of it, and can keep it from getting there by throwing. */
    var onTheWay: (Request) -> Unit = {}

    /** Runs once the relay has done what it was asked, and can lose the answer by throwing. */
    var onTheWayBack: (Request) -> Unit = {}

    /** Something else that answers instead of the relay. */
    var instead: Reply? = null

    override fun carry(request: Request): Reply {
        if (down) throw IOException("no signal")
        asked += "${request.method} ${request.path}"
        onTheWay(request)
        instead?.let { return it }
        val reply = try {
            Reply(200, writeCompactJson(answer(request)))
        } catch (e: Refused) {
            val time = if (e.error == "wrong_time") listOf("now" to relay.now.json()) else emptyList()
            Reply(e.status, writeCompactJson(jsonObject("error" to e.error.json(), *time.toTypedArray())))
        }
        onTheWayBack(request)
        return reply
    }

    private fun answer(request: Request): JsonObject {
        val body = if (request.body.isEmpty()) jsonObject() else parseJson(String(request.body, Charsets.UTF_8)) as JsonObject
        val path = request.path.removePrefix("/v1/").split("/")
        val registering = request.method == "POST" && path == listOf("devices")
        val who = whoSigned(request, if (registering) body.string("key") else null)
        val id = path.getOrNull(1).orEmpty()
        return when ("${request.method} ${path[0]} ${path.getOrNull(2).orEmpty()}".trim()) {
            "POST devices" -> jsonObject().also { relay.register(who, body.wakeId()) }
            "PUT devices push" -> jsonObject().also { relay.wakeBy(who, body.wakeId()) }
            "DELETE devices" -> jsonObject().also { relay.unregister(who) }
            "POST invites" -> relay.invite(who, body.string("id")!!, body.long("seconds")!!.toInt()).json()
            "GET invites" -> relay.look(who, id).json()
            "POST invites join" -> relay.join(who, id, body.string("channel")!!, body.string("blob")!!).json()
            "POST invites accept" -> relay.accept(who, id).json()
            "POST invites decline" -> relay.decline(who, id).json()
            "POST invites cancel" -> relay.cancel(who, id).json()
            "POST channels envelopes" -> relay.post(who, id, body.objects("envelopes")!!.map { FakeRelay.Posting(it.string("id")!!, it.string("body")!!) }, body.bool("urgent")!!)
                .let { numbers -> jsonObject("envelopes" to jsonArray(numbers.map { (id, seq) -> jsonObject("id" to id.json(), "seq" to seq.json()) })) }
            "POST channels leave" -> jsonObject().also { relay.leave(who, id) }
            "POST sync" -> relay.sync(who, (body["cursors"] as JsonObject).fields.mapValues { (it.value as JsonNumber).value }).json()
            else -> throw Refused(404, "no_such_route")
        }
    }

    private fun JsonObject.wakeId(): String? = (this["push"] as? JsonObject)?.let { if (it.string("kind") == "fcm") it.string("token") else null }

    private fun whoSigned(request: Request, newKey: String?): String {
        val who = request.headers.getValue("mp-device")
        val time = request.headers.getValue("mp-time").toLong()
        if (abs(time - relay.now) > 5 * FakeRelay.MINUTE) throw Refused(401, "wrong_time")
        val key = newKey?.takeIf { deviceIdOf(it) == who } ?: signKeys[who] ?: throw Refused(401, "unknown_device")
        val signature = base64UrlDecode(request.headers.getValue("mp-signature"))!!
        val text = signedRequest(request.method, request.path, time, request.body).toByteArray()
        if (!signedBy(base64UrlDecode(key)!!, signature, text)) throw Refused(401, "bad_signature")
        signKeys[who] = key
        return who
    }

    private fun FakeRelay.InviteSeen.json() = some("state" to state.json(), "joiner" to joiner?.json(), "channel" to channel?.json(), "blob" to blob?.json(), "expiresAt" to expiresAt?.json())

    private fun FakeRelay.Answer.json() = jsonObject(
        "channels" to JsonObject(channels.mapValues { (_, c) ->
            jsonObject(
                "last" to c.last.json(), "closed" to c.closed.json(),
                "envelopes" to jsonArray(c.envelopes.map { some("seq" to it.seq.json(), "id" to it.id.json(), "body" to it.body?.json()) })
            )
        }),
        "gone" to jsonArray(gone.map { it.json() }),
        "more" to more.json()
    )

    private fun some(vararg fields: Pair<String, JsonValue?>) =
        JsonObject(fields.mapNotNull { (name, value) -> value?.let { name to it } }.toMap())
}
