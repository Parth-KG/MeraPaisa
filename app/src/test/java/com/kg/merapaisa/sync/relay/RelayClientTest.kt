package com.kg.merapaisa.sync.relay

import com.kg.merapaisa.data.JsonArray
import com.kg.merapaisa.data.JsonNumber
import com.kg.merapaisa.data.JsonObject
import com.kg.merapaisa.data.JsonString
import com.kg.merapaisa.data.parseJson
import com.kg.merapaisa.sync.crypto.newRandomId
import com.kg.merapaisa.sync.newKeys
import com.kg.merapaisa.sync.relay.FakeRelay.Companion.DAY
import com.kg.merapaisa.sync.relay.FakeRelay.Companion.MINUTE
import com.kg.merapaisa.sync.sharedCases
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The shared cases again, this time asked the way the app asks: signed, as JSON, through [RelayClient].
 *
 * Set `RELAY` to an address, and those that don't need the clock moved are asked of a real relay there.
 */
class RelayClientTest {

    private val cases = (parseJson(sharedCases("relay-cases.json")) as JsonArray).items.map { it as JsonObject }

    @Test
    fun `the pretend relay answers the app as it should`() = cases.forEach { case ->
        val relay = FakeRelay(1_800_000_000_000L)
        // Nobody in a case is registered by the way, so that it says what the relay did.
        Run(case, PretendNetwork(relay), relay).play()
    }

    @Test
    fun `and so does a real one`() {
        val address = System.getenv("RELAY")
        assumeTrue("no real relay to ask", !address.isNullOrEmpty())
        val askable = cases.filter { case -> case.objects("steps")!!.none { it["minute"] != null || it["day"] != null || it.string("do") == "cleanup" } }
        assertTrue("there are cases to ask it", askable.size >= 8)
        // It lets in ten new phones a minute, so the cases share theirs.
        val phones = HashMap<String, Pair<String, RelayClient>>()
        askable.forEach { Run(it, HttpCarrier(address, "test"), null, phones).play() }
    }

    @Test
    fun `a phone says how to wake it, and the relay does when something comes for it`() {
        val relay = FakeRelay(1_800_000_000_000L)
        var wakeId: String? = "asha"
        val network = PretendNetwork(relay)
        val asha = RelayClient(newKeys(), network, { wakeId }) { relay.now }
        val you = RelayClient(newKeys(), network, clock = { relay.now })
        val invite = newRandomId()
        val channel = newRandomId()
        asha.register()
        you.register()
        asha.invite(invite, 600)
        you.join(invite, channel, "sealed")
        assertEquals("somebody wants to connect", listOf("asha" to true), relay.woken)
        asha.accept(invite)
        assertEquals("the other one can't be woken yet", 1, relay.woken.size)
        you.wakeBy("you")
        asha.post(channel, listOf(Posting(newRandomId(), "sealed")))
        asha.post(channel, listOf(Posting(newRandomId(), "sealed")), urgent = true)
        assertEquals(listOf("you" to false, "you" to true), relay.woken.drop(1))
        wakeId = null
        asha.register()
        you.post(channel, listOf(Posting(newRandomId(), "sealed")), urgent = true)
        assertEquals("it has forgotten her", 3, relay.woken.size)
    }

    private class Run(
        val case: JsonObject,
        val carrier: Carrier,
        val relay: FakeRelay?,
        val phones: HashMap<String, Pair<String, RelayClient>> = HashMap()
    ) {
        private val start = relay?.now ?: 0L
        private val ids = HashMap<String, String>()

        private fun id(name: String) = ids.getOrPut(name) { newRandomId() }
        private fun nameOf(id: String?) = ids.entries.firstOrNull { it.value == id }?.key
        private fun phone(name: String) = phones.getOrPut(name) {
            val keys = newKeys()
            keys.deviceId to RelayClient(keys, carrier, clock = { relay?.now ?: System.currentTimeMillis() })
        }

        fun play() {
            // Some cases are about a phone the relay doesn't know, and the app's client would introduce it.
            if (case.objects("steps")!!.any { it.string("error") == "unknown_device" }) return
            case.objects("steps")!!.forEachIndexed { index, step ->
                step.long("minute")?.let { relay!!.now = start + it * MINUTE }
                step.long("day")?.let { relay!!.now = start + it * DAY }
                val label = "${case.string("name")}, step ${index + 1}: ${step.string("do")}"
                val refused = try {
                    act(step, label)
                    null
                } catch (e: RelayRefused) {
                    e
                }
                assertEquals(label, step.long("status") ?: 200L, (refused?.status ?: 200).toLong())
                assertEquals(label, step.string("error"), refused?.error)
            }
        }

        private fun act(step: JsonObject, label: String) {
            if (step.string("do") == "cleanup") return relay!!.cleanup()
            val isNew = step.string("who")!! !in phones
            val client = phone(step.string("who")!!).second
            val invite = id("invite " + (step.string("invite") ?: "invite"))
            val channel = id(step.string("channel").orEmpty())
            when (val what = step.string("do")) {
                "register" -> if (isNew) client.register()
                "unregister" -> {
                    client.unregister()
                    phones -= step.string("who")!!
                }
                "connect" -> {
                    val withIsNew = step.string("with")!! !in phones
                    val with = phone(step.string("with")!!).second
                    if (isNew) client.register()
                    if (withIsNew) with.register()
                    client.invite(invite, 600)
                    with.join(invite, channel, "sealed")
                    client.accept(invite)
                }
                "invite" -> check(step, label, client.invite(invite, step.long("seconds")!!.toInt()))
                "look" -> check(step, label, client.look(invite))
                "join" -> check(step, label, client.join(invite, channel, "sealed"))
                "accept" -> check(step, label, client.accept(invite))
                "decline" -> check(step, label, client.decline(invite))
                "cancel" -> check(step, label, client.cancel(invite))
                "leave" -> client.leave(channel)
                "post" -> client.post(channel, step.array("send")!!.map { (it as JsonString).value }.map { Posting(id(it), "sealed $it") })
                "sync" -> {
                    val answer = client.sync((step["from"] as JsonObject).fields.entries.associate { (name, seq) -> id(name) to (seq as JsonNumber).value })
                    val wanted = (step["channels"] as JsonObject).fields.mapValues { (_, c) ->
                        c as JsonObject
                        Triple(c.long("last"), c.bool("closed") ?: false, c.array("got")!!.map { (it as JsonString).value })
                    }
                    assertEquals(label, wanted, answer.channels.entries.associate { (id, c) ->
                        nameOf(id) to Triple(c.last, c.closed, c.envelopes.map { "${it.seq} ${nameOf(it.id)}${if (it.body == null) " mine" else ""}" })
                    })
                    assertEquals(label, step.array("gone").orEmpty().map { (it as JsonString).value }, answer.gone.map { nameOf(it) })
                }
                else -> error("no such step: $what")
            }
        }

        private fun check(step: JsonObject, label: String, seen: InviteSeen) {
            step.string("state")?.let { assertEquals(label, it, seen.state) }
            step.string("joiner")?.let {
                assertEquals(label, phone(it).first, seen.joiner)
                assertEquals(label, "sealed", seen.blob)
            }
            if (seen.channel != null) assertEquals(label, step.string("channel"), nameOf(seen.channel))
        }
    }
}
