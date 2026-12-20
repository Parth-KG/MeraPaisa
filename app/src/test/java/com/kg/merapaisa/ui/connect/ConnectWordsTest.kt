package com.kg.merapaisa.ui.connect

import com.kg.merapaisa.sync.Ending
import com.kg.merapaisa.sync.pairing.InviteState
import com.kg.merapaisa.sync.pairing.NotHere
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale
import java.util.TimeZone

class ConnectWordsTest {
    private val zone = TimeZone.getDefault()

    @Before
    fun india() = TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))

    @After
    fun putBack() = TimeZone.setDefault(zone)

    /** 20 Dec 2026, 6:40 in the evening. */
    private val now = 1_797_772_200_000L
    private val hour = 60 * 60_000L

    private fun time(at: Long) = ConnectWords.time(at, now, Locale.ENGLISH)

    @Test
    fun aTimeSaysWhichDayUnlessItIsToday() {
        assertEquals("6:40 pm", time(now))
        assertEquals("11:40 pm", time(now + 5 * hour))
        assertEquals("12:40 am tomorrow", time(now + 6 * hour))
        assertEquals("6:40 pm tomorrow", time(now + 24 * hour))
        assertEquals("11:40 pm yesterday", time(now - 19 * hour))
        assertEquals("6:40 pm on 17 Dec", time(now - 72 * hour))
        assertEquals("6:40 pm on 20 Dec 2025", time(now - 365 * 24 * hour))
    }

    @Test
    fun theMessageIsAFriendsAndEndsWithTheLink() {
        val message = ConnectWords.message("Asha", "https://parth-kg.github.io/MeraPaisa/p#abc", now + 24 * hour, now)
        assertTrue(message, message.startsWith("Hi Asha, let's keep the same record on Mera Paisa. Open this link and choose Connect. It works once, until "))
        assertTrue(message, message.endsWith(" tomorrow.\n\nhttps://parth-kg.github.io/MeraPaisa/p#abc"))
    }

    @Test
    fun whatTheyGetIsCounted() {
        assertNull(ConnectWords.gets("Asha", 0))
        assertEquals("Asha gets the one entry you have together, its note included.", ConnectWords.gets("Asha", 1))
        assertEquals("Asha gets both entries you have together, notes included.", ConnectWords.gets("Asha", 2))
        assertEquals("Asha gets all 14 entries you have together, notes included.", ConnectWords.gets("Asha", 14))
        assertNull(ConnectWords.theyGet(0))
        assertEquals("They get both entries you have with them, notes included.", ConnectWords.theyGet(2))
        assertEquals("They get all 14 entries you have with them, notes included.", ConnectWords.theyGet(14))
    }

    @Test
    fun aLinkThatHasStoppedSaysWhenAndOnlyIfItHas() {
        assertEquals("It stopped at ${ConnectWords.time(now - hour, now)}. Ask Parth for a new one.", ConnectWords.over(InviteState.Late, "Parth", now - hour, now).second)
        // This phone's clock runs behind the relay's, so the time in the link would read as one to come.
        assertEquals("Ask Parth for a new one.", ConnectWords.over(InviteState.Late, "Parth", now + hour, now).second)
    }

    @Test
    fun whenTheDayIsUsedUpItSaysWhenInThePhonesOwnTime() = assertEquals(
        "Mera Paisa has passed on all it can for today, so there's no link yet. Try again after ${ConnectWords.time(nextDay(now), now)}.",
        ConnectWords.problem(ConnectProblem.Relay(Ending.FullToday), "there's no link yet", now)
    )

    @Test
    fun everySentenceIsPlainAndEnds() {
        val problems = Ending.entries.map { ConnectProblem.Relay(it) } + NotHere.entries.map { ConnectProblem.Refused(it) } +
            ConnectProblem.TooManyToday + ConnectProblem.TooManyConnections
        val said = problems.map { ConnectWords.problem(it, "there's no link yet") } +
            InviteState.entries.filter { it.over }.flatMap { ConnectWords.over(it, "Asha", now, now).toList().drop(1) } +
            BadLink.entries.map { ConnectWords.unreadable(it).second } + ConnectWords.what("Asha")
        for (words in said) {
            assertTrue(words, words.endsWith("."))
            for (banned in listOf("\u2014", "!", "sync", "pair", "server", "relay", "invite", "Oops", "invalid")) assertFalse("$banned in: $words", words.contains(banned, ignoreCase = true))
        }
        assertEquals("each state has words of its own", InviteState.entries.count { it.over }, InviteState.entries.filter { it.over }.map { ConnectWords.over(it, "Asha", now, now).first }.toSet().size)
    }
}
