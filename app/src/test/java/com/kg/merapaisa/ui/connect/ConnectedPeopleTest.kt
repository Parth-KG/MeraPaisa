package com.kg.merapaisa.ui.connect

import com.kg.merapaisa.data.Person
import com.kg.merapaisa.data.PersonWithBalance
import com.kg.merapaisa.sync.rules.Side
import com.kg.merapaisa.sync.rules.Stage
import com.kg.merapaisa.sync.rules.TalkingPhones
import com.kg.merapaisa.sync.rules.askToCompare
import com.kg.merapaisa.sync.rules.dispute
import com.kg.merapaisa.sync.store.ChannelRow
import com.kg.merapaisa.sync.store.NOBODY
import com.kg.merapaisa.ui.dialogs.WhatLeaves
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings' Connected people, and What leaves this phone. */
class ConnectedPeopleTest : TalkingPhones() {

    private fun person(id: Long, name: String) = PersonWithBalance(Person(id = id, name = name), 0)

    private fun channel(id: String, personId: Long?, name: String) = ChannelRow(
        channelId = id, personId = personId, personUid = "", inviter = true, stage = Stage.Active.name,
        peerDeviceId = "", peerSignKey = "", peerName = name, currency = "INR", wrappedKey = "", createdAt = 0
    )

    @Test
    fun `someone's line says what both phones have, and what is open between you`() {
        connect("r")
        assertEquals("No entries together yet", ConnectedWords.line(side("parth", "r").copy(heardAt = 0), clock))
        records("parth", row("a", 200))
        talk()
        assertTrue(ConnectedWords.line(side("parth", "r"), clock).startsWith("1 entry on both phones"))
        records("rondu", row("b", 100))
        talk()
        tap("parth") { dispute(1, "b", true, around) }
        assertTrue(ConnectedWords.line(side("parth", "r"), clock).startsWith("1 entry on both phones, 1 disputed"))
        change("parth", "r") { askToCompare(around) }
        assertEquals("The two phones are comparing", ConnectedWords.line(side("parth", "r"), clock))
    }

    @Test
    fun `whoever is connected is listed in the order of Balances, and what nobody belongs to apart`() {
        connect("r")
        connect("s")
        val phone = phones.getValue("parth").let { it.copy(sides = it.sides + ("x" to Side("x", NOBODY, inviter = true, stage = Stage.Active))) }
        val channels = listOf(channel("r", 1, "Rondu"), channel("s", 2, "Sasti"), channel("x", null, "Asha"))
        val shown = connectedPeopleOf(phone, channels, listOf(person(3, "Diya"), person(2, "Sasti"), person(1, "Rondu")), clock)
        assertEquals(listOf("Sasti", "Rondu"), shown.people.map { it.person.name })
        assertEquals(listOf(Nameless("x", "Asha", "INR")), shown.nameless)
        assertFalse(shown.isEmpty)
        assertEquals("Sasti and Rondu. Say who Asha is.", ConnectedWords.summary(shown))
        assertTrue(connectedPeopleOf(null, emptyList(), listOf(person(3, "Diya")), clock).isEmpty)
    }

    @Test
    fun `the row in Settings stays a line, however many there are`() {
        fun people(n: Int) = ConnectedPeople(List(n) { ConnectedPerson(person(it.toLong(), "Person ${it + 1}"), "") })
        assertEquals("Person 1", ConnectedWords.summary(people(1)))
        assertEquals("Person 1, Person 2 and 8 more", ConnectedWords.summary(people(10)))
        val two = List(2) { Nameless("$it", "A$it", "INR") }
        assertEquals("Say who 2 of them are.", ConnectedWords.summary(ConnectedPeople(nameless = two)))
    }

    @Test
    fun `what leaves this phone names every way out, and what the relay sees`() {
        val all = (listOf(WhatLeaves.FIRST) + WhatLeaves.sections.flatMap { listOf(it.first) + it.second }).joinToString(" ")
        for (named in listOf("Cloudflare", "Google account", "Frankfurter", "GitHub", "30 days", "7 days", "two phones are connected")) assertTrue(named, named in all)
        for (never in listOf("server", "sync", "cloud ", "\u2014", "!")) assertFalse(never, never in all)
    }
}
