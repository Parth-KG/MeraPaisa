package com.kg.merapaisa.sync.relay

import com.kg.merapaisa.data.JsonArray
import com.kg.merapaisa.data.JsonNumber
import com.kg.merapaisa.data.JsonObject
import com.kg.merapaisa.data.JsonString
import com.kg.merapaisa.data.parseJson
import com.kg.merapaisa.sync.relay.FakeRelay.Companion.DAY
import com.kg.merapaisa.sync.relay.FakeRelay.Companion.MINUTE
import com.kg.merapaisa.sync.sharedCases
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The simulator is only worth something if its relay does what the real one does. */
class FakeRelayTest {

    @Test
    fun `it does what the real relay does`() {
        val cases = (parseJson(sharedCases("relay-cases.json")) as JsonArray).items.map { it as JsonObject }
        assertTrue("the shared cases are there", cases.size >= 23)
        cases.forEach { run(it) }
    }

    private fun run(case: JsonObject) {
        val start = 1_800_000_000_000L
        val relay = FakeRelay(start)
        case.objects("steps")!!.forEachIndexed { index, step ->
            step.long("minute")?.let { relay.now = start + it * MINUTE }
            step.long("day")?.let { relay.now = start + it * DAY }
            val label = "${case.string("name")}, step ${index + 1}: ${step.string("do")}"
            val refused = try {
                act(relay, step, label)
                null
            } catch (e: Refused) {
                e
            }
            assertEquals(label, step.long("status") ?: 200L, (refused?.status ?: 200).toLong())
            assertEquals(label, step.string("error"), refused?.error)
        }
        (case["left"] as? JsonObject)?.fields?.forEach { (table, count) ->
            assertEquals("${case.string("name")}, $table left", (count as JsonNumber).value, relay.counts.getValue(table).toLong())
        }
    }

    private fun act(relay: FakeRelay, step: JsonObject, label: String) {
        val who = step.string("who").orEmpty()
        val invite = step.string("invite") ?: "invite"
        val channel = step.string("channel").orEmpty()
        when (val what = step.string("do")) {
            "cleanup" -> relay.cleanup()
            "register" -> relay.register(who)
            "unregister" -> relay.unregister(who)
            "connect" -> {
                val with = step.string("with")!!
                relay.register(who)
                relay.register(with)
                relay.invite(who, invite, 600)
                relay.join(with, invite, channel, "sealed $invite")
                relay.accept(who, invite)
            }
            "invite" -> check(step, label, relay.invite(who, invite, step.long("seconds")!!.toInt()))
            "look" -> check(step, label, relay.look(who, invite))
            "join" -> check(step, label, relay.join(who, invite, channel, "sealed $invite"))
            "accept" -> check(step, label, relay.accept(who, invite))
            "decline" -> check(step, label, relay.decline(who, invite))
            "cancel" -> check(step, label, relay.cancel(who, invite))
            "leave" -> relay.leave(who, channel)
            "post" -> {
                val names = step.array("send")!!.map { (it as JsonString).value }
                val numbers = relay.post(who, channel, names.map { FakeRelay.Posting(it, "sealed $it") })
                assertEquals(label, step.array("numbers")!!.map { (it as JsonNumber).value }, names.map { numbers[it] })
            }
            "sync" -> {
                val answer = relay.sync(who, (step["from"] as JsonObject).fields.mapValues { (it.value as JsonNumber).value })
                val wanted = (step["channels"] as JsonObject).fields.mapValues { (_, c) ->
                    c as JsonObject
                    Triple(c.long("last"), c.bool("closed") ?: false, c.array("got")!!.map { (it as JsonString).value })
                }
                assertEquals(label, wanted, answer.channels.mapValues { (_, c) ->
                    Triple(c.last, c.closed, c.envelopes.map { "${it.seq} ${it.id}${if (it.body == null) " mine" else ""}" })
                })
                assertEquals(label, step.array("gone").orEmpty().map { (it as JsonString).value }, answer.gone)
                answer.channels.values.flatMap { it.envelopes }.forEach { if (it.body != null) assertEquals(label, "sealed ${it.id}", it.body) }
                assertEquals(label, false, answer.more)
            }
            else -> error("no such step: $what")
        }
    }

    private fun check(step: JsonObject, label: String, seen: FakeRelay.InviteSeen) {
        step.string("state")?.let { assertEquals(label, it, seen.state) }
        step.string("joiner")?.let {
            assertEquals(label, it, seen.joiner)
            assertEquals(label, "sealed ${step.string("invite")}", seen.blob)
        }
        if (seen.channel != null) assertEquals(label, step.string("channel"), seen.channel)
    }
}
