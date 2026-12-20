package com.kg.merapaisa.sync

import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.sync.crypto.ChannelBox
import com.kg.merapaisa.sync.relay.FakeRelay
import com.kg.merapaisa.sync.relay.PretendNetwork
import com.kg.merapaisa.sync.relay.Reply
import com.kg.merapaisa.sync.rules.Compared
import com.kg.merapaisa.sync.rules.Dispute
import com.kg.merapaisa.sync.rules.Phone
import com.kg.merapaisa.sync.rules.Stage
import com.kg.merapaisa.sync.rules.remove
import com.kg.merapaisa.sync.store.Book
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Two whole phones and a relay between them: what the rules decide gets from one to the other, whatever the
 * network and the phones do meanwhile. The rules themselves have the simulator.
 */
abstract class EngineChecks {

    private val start = System.currentTimeMillis()
    protected open val relay = FakeRelay(start)
    protected val network by lazy { PretendNetwork(relay) }

    abstract fun handset(name: String): Handset

    private val you by lazy { handset("Parth") }
    private val rondu by lazy { handset("Rondu") }
    private var ronduHere = 0L
    private var youThere = 0L

    private fun connected(): String {
        ronduHere = you.add("Rondu")
        youThere = rondu.add("Parth")
        return connect(you, ronduHere, rondu, youThere, network).also { everyoneCatchesUp(you, rondu) }
    }

    private fun bothAgree(minor: Long) {
        assertEquals("on yours", minor, you.balance(ronduHere))
        assertEquals("on Rondu's", -minor, rondu.balance(youThere))
        assertEquals(Stage.Active, you.side(ronduHere).stage)
        assertEquals(Stage.Active, rondu.side(youThere).stage)
        assertFalse(you.side(ronduHere).wantsCompare || rondu.side(youThere).wantsCompare)
        assertEquals("nothing is left to send", 0, you.side(ronduHere).outbox.size + rondu.side(youThere).outbox.size)
    }

    @Test
    fun aPhoneConnectedWithNobodyAsksNobodyAnything() {
        val friend = you.add("Friend")
        you.records(friend, 500)
        assertEquals(Ending.Nobody, you.turn())
        assertEquals(Ending.Nobody, you.turn(ifWaiting = true))
        assertEquals(emptyList<String>(), network.asked)
        assertFalse(you.keys.hasKeys())
        assertEquals(500, you.balance(friend))
    }

    @Test
    fun whatOneRecordsCountsOnBothOnceItArrives() {
        connected()
        you.records(ronduHere, 20_000, "Lunch")
        assertEquals(20_000L to 0L, you.balance(ronduHere) to rondu.balance(youThere))
        assertEquals(Ending.CaughtUp, you.turn(ifWaiting = true))
        rondu.turn()
        bothAgree(20_000)
        assertEquals(listOf("Lunch"), rondu.side(youThere).rows.values.map { it.note })
    }

    @Test
    fun aDisputeAndTheAnswerToItGetAcross() {
        connected()
        you.records(ronduHere, 20_000, "Lunch")
        you.records(ronduHere, 300, "Chai")
        everyoneCatchesUp(you, rondu)
        val lunch = rondu.side(youThere).rows.values.single { it.note == "Lunch" }.uid
        assertEquals(Outcome.Done, rondu.home.run { rondu.home.gate.dispute(youThere, lunch, whole = true) })
        everyoneCatchesUp(rondu, you)
        bothAgree(300)
        assertEquals(Dispute.Entry, you.side(ronduHere).shown.entries.getValue(lunch).dispute)
        assertEquals(Outcome.Done, you.home.run { you.home.gate.withdraw(ronduHere, lunch) })
        everyoneCatchesUp(you, rondu)
        bothAgree(300)
        assertFalse(lunch in rondu.side(youThere).shown.entries)
    }

    @Test
    fun whatOnlyOneOfThemHadCountsOnBothOnceTheyHaveCompared() {
        ronduHere = you.add("Rondu")
        youThere = rondu.add("Parth")
        you.records(ronduHere, 10_000, "Cab", at = start - 5_000)
        rondu.records(youThere, -10_000, "Cab", at = start - 4_000)
        rondu.records(youThere, 3_000, "Tea", at = start - 3_000)
        connect(you, ronduHere, rondu, youThere, network)
        everyoneCatchesUp(you, rondu)
        bothAgree(7_000)
        assertEquals(Compared(matched = 1, theirs = 1), you.side(ronduHere).compared)
        assertEquals(Compared(matched = 1, mine = 1), rondu.side(youThere).compared)
        assertEquals(Outcome.Done, you.home.run { you.home.gate.comparedRead(ronduHere) })
        assertEquals(null, you.restarted().side(ronduHere).compared)
    }

    @Test
    fun aLongHistoryGoesAcrossInPieces() {
        ronduHere = you.add("Rondu")
        youThere = rondu.add("Parth")
        val words = List(1_500) { "Entry $it, ${(it * 7919L).toString(36)} ${"and some more to say about it ".repeat(it % 12)}" }
        you.home.run {
            you.home.people.insertTransactions(words.mapIndexed { i, note -> Transaction(personId = ronduHere, amountMinor = 100L + i, note = note, timestamp = start - i * 60_000L) })
        }
        connect(you, ronduHere, rondu, youThere, network)
        everyoneCatchesUp(you, rondu)
        assertEquals(Compared(theirs = words.size), rondu.side(youThere).compared)
        bothAgree(words.indices.sumOf { 100L + it })
    }

    @Test
    fun anAnswerThatGetsLostIsNotSentTwice() {
        connected()
        you.records(ronduHere, 5_000, "Chai")
        network.onTheWayBack = { if (it.path.endsWith("/envelopes")) throw IOException("the answer is lost") }
        assertEquals(Ending.Offline, you.turn())
        assertEquals(Ending.Offline, you.turn())
        network.onTheWayBack = {}
        everyoneCatchesUp(you, rondu)
        assertEquals(1, rondu.side(youThere).rows.size)
        bothAgree(5_000)
    }

    @Test
    fun aPhoneThatDiesAtAnyStepGoesOnFromThere() {
        connected()
        repeat(12) { died ->
            you.records(ronduHere, 1_000, "Entry $died")
            rondu.records(youThere, 70, "Theirs $died")
            for (phone in listOf(you, rondu, you)) {
                phone.home.book.dies = true
                repeat(1 + died % 3) { try { phone.turn() } catch (_: Died) { } }
                phone.home.book.dies = false
                phone.turn()
            }
        }
        everyoneCatchesUp(rondu, you)
        bothAgree(12 * (1_000L - 70))
    }

    @Test
    fun aWrongClockIsPutRight() {
        connected()
        you.clockOff = -3 * 60 * 60_000L
        rondu.clockOff = 40 * 60_000L
        you.records(ronduHere, 700)
        assertEquals(Ending.CaughtUp, you.turn())
        assertEquals(Ending.CaughtUp, rondu.turn())
        assertEquals(-700, rondu.balance(youThere))
    }

    @Test
    fun nothingIsLostWhileOfflineOrWhileTheRelayIsBusyOrUsedUp() {
        connected()
        you.records(ronduHere, 900, "Samosa")
        network.down = true
        assertEquals(Ending.Offline, you.turn())
        network.down = false
        for ((answer, ending) in listOf(
            Reply(429, "<html>error code: 1027</html>") to Ending.FullToday,
            Reply(200, "<html>Sign in to this Wi-Fi</html>") to Ending.Offline,
            Reply(503, """{"error":"try_later"}""") to Ending.Busy,
            Reply(429, """{"error":"slow_down","retryAfter":60}""") to Ending.Busy
        )) {
            network.instead = answer
            assertEquals(ending, you.turn())
            assertEquals(1, you.side(ronduHere).outbox.size)
        }
        network.instead = null
        everyoneCatchesUp(you, rondu)
        bothAgree(900)
    }

    @Test
    fun aMessageFromALaterVersionWaitsForTheUpdateAndSoDoesAllAfterIt() {
        val channel = connected()
        val secret = you.keys.existing()!!.unwrap(you.home.run { you.dao.channel(channel)!!.wrappedKey }, channel)!!
        val later = ChannelBox(channel, secret).seal("""{"v":99,"n":50,"t":"dance"}""".toByteArray(), you.keys.existing()!!)!!
        relay.post(you.keys.existing()!!.deviceId, channel, listOf(FakeRelay.Posting("later-1", later)))
        you.records(ronduHere, 800)
        everyoneCatchesUp(you, rondu)
        assertTrue(rondu.side(youThere).newer)
        assertEquals("nothing after it is read either", 0, rondu.balance(youThere))
        val before = network.asked.size
        assertEquals(Ending.CaughtUp, rondu.turn())
        assertTrue("it doesn't ask over and over", network.asked.size - before <= 2)
    }

    @Test
    fun aConnectionThatWaitsForAnUpdateCanStillBeRemoved() {
        val channel = connected()
        you.records(ronduHere, 500)
        everyoneCatchesUp(you, rondu)
        val secret = you.keys.existing()!!.unwrap(you.home.run { you.dao.channel(channel)!!.wrappedKey }, channel)!!
        val later = ChannelBox(channel, secret).seal("""{"v":99,"n":50,"t":"dance"}""".toByteArray(), you.keys.existing()!!)!!
        relay.post(you.keys.existing()!!.deviceId, channel, listOf(FakeRelay.Posting("later-1", later)))
        everyoneCatchesUp(rondu)
        assertTrue(rondu.side(youThere).newer)
        rondu.home.run { rondu.home.gate.remove(youThere) }
        everyoneCatchesUp(rondu, you)
        assertNull("it is over, and nothing is left to settle", rondu.home.load().sides[channel])
        assertEquals(Stage.PeerLeft, you.side(ronduHere).stage)
        assertEquals(500L to -500L, you.balance(ronduHere) to rondu.balance(youThere))
    }

    @Test
    fun removingItEndsItOnBothPhonesAndLeavesNothingAnywhere() {
        val channel = connected()
        you.records(ronduHere, 1_500, "Auto")
        everyoneCatchesUp(you, rondu)
        rondu.home.run { rondu.home.book.change { it.remove(channel, ThisPhone) } }
        everyoneCatchesUp(rondu, you)

        assertEquals("both keep their ledgers", 1_500L to -1_500L, you.balance(ronduHere) to rondu.balance(youThere))
        assertNull("nothing is left to say on the phone that removed it", rondu.home.load().sides[channel])
        assertEquals(Stage.PeerLeft, you.side(ronduHere).stage)
        assertEquals(mapOf("devices" to 0, "invites" to 0, "channels" to 0, "members" to 0, "envelopes" to 0), relay.counts)
        assertEquals(1 to 1, you.isAlone to rondu.isAlone)
        assertFalse(you.keys.hasKeys() || rondu.keys.hasKeys())
        assertEquals(Ending.Nobody, you.turn())
        you.records(ronduHere, 500)
        assertEquals("an entry counts at once again", 2_000, you.balance(ronduHere))
    }

    @Test
    fun whatIsStillDisputedStaysMarkedOnBothPhonesAfterItWent() {
        val channel = connected()
        you.records(ronduHere, 1_500, "Auto")
        everyoneCatchesUp(you, rondu)
        val auto = rondu.side(youThere).rows.keys.single()
        rondu.home.run { rondu.home.gate.dispute(youThere, auto, whole = true) }
        everyoneCatchesUp(rondu, you)
        you.home.run { you.home.book.change { it.remove(channel, ThisPhone) } }
        everyoneCatchesUp(you, rondu)
        assertEquals(0L to 0L, you.balance(ronduHere) to rondu.balance(youThere))
        assertEquals(listOf(setOf(auto), setOf(auto)), listOf(you.side(ronduHere), rondu.side(youThere)).map { it.shown.entries.keys })
        assertFalse("the relay has been told all the same", you.keys.hasKeys())
        you.home.run { you.home.gate.settleHere(ronduHere, auto, count = true) }
        assertEquals("for this phone alone", 1_500L to 0L, you.balance(ronduHere) to rondu.balance(youThere))
    }

    @Test
    fun whoDidNotRemoveItIsToldUntilTheyHaveReadIt() {
        val channel = connected()
        you.records(ronduHere, 1_500, "Auto", at = 4_000)
        everyoneCatchesUp(you, rondu)
        rondu.home.run { rondu.home.gate.remove(youThere) }
        assertTrue("nothing is said of it before the relay knows", rondu.side(youThere).leaving && !you.side(ronduHere).ended)
        everyoneCatchesUp(rondu, you)
        assertTrue(you.side(ronduHere).endUnread)
        assertEquals("an update link would start after what both have", listOf(4_000L, 4_000L), listOf(you to ronduHere, rondu to youThere).map { (it, person) -> it.lastShared(person) })
        assertEquals(Outcome.Done, you.home.run { you.home.gate.endRead(ronduHere) })
        assertNull("read, and nothing is left to settle", you.home.load().sides[channel])
        assertEquals(1_500, you.balance(ronduHere))
    }

    @Test
    fun comparingAgainWhenAskedLeavesBothAsTheyWere() {
        connected()
        you.records(ronduHere, 1_500, "Auto")
        everyoneCatchesUp(you, rondu)
        assertFalse(you.side(ronduHere).comparing)
        you.home.run { you.home.gate.compare(ronduHere) }
        assertTrue(you.side(ronduHere).comparing)
        val before = you.side(ronduHere).start
        everyoneCatchesUp(you, rondu)
        assertFalse(you.side(ronduHere).comparing || rondu.side(youThere).comparing)
        assertTrue("they did compare", you.side(ronduHere).start > before)
        bothAgree(1_500)
    }

    @Test
    fun whatIsSettledLastEndsItForGood() {
        val channel = connected()
        you.records(ronduHere, 1_500, "Auto")
        everyoneCatchesUp(you, rondu)
        val auto = rondu.side(youThere).rows.keys.single()
        rondu.home.run { rondu.home.gate.dispute(youThere, auto, whole = true) }
        rondu.home.run { rondu.home.gate.remove(youThere) }
        everyoneCatchesUp(rondu, you)
        rondu.home.run { rondu.home.gate.settleHere(youThere, auto, count = false) }
        assertNull(rondu.home.load().sides[channel])
        you.home.run { you.home.gate.endRead(ronduHere) }
        assertEquals("it still has to be settled here", setOf(auto), you.side(ronduHere).shown.entries.keys)
        you.home.run { you.home.gate.settleHere(ronduHere, auto, count = true) }
        assertNull(you.home.load().sides[channel])
        assertEquals(1_500L to 0L, you.balance(ronduHere) to rondu.balance(youThere))
    }

    @Test
    fun aLedgerThatCameToAnotherPhoneWithoutTheKeysIsWhole_andItsConnectionsAreOver() {
        val channel = connected()
        you.records(ronduHere, 1_500, "Auto")
        everyoneCatchesUp(you, rondu)
        you.records(ronduHere, 200, "Chai")
        val moved = you.movedTo("Parth's new phone")
        val asked = network.asked.size
        assertEquals(Ending.KeysGone, moved.turn())
        assertEquals(Stage.Cut, moved.side(ronduHere).stage)
        assertEquals("what hadn't been sent is here as well", 1_700, moved.balance(ronduHere))
        assertEquals(listOf("", 1), listOf(moved.home.run { moved.dao.channel(channel)!!.wrappedKey }, moved.isAlone))
        assertEquals("from then on nobody is asked anything", Ending.Nobody, moved.turn())
        assertEquals(asked, network.asked.size)
        moved.records(ronduHere, 300)
        assertEquals("and an entry counts as it always did", 2_000, moved.balance(ronduHere))
    }

    @Test
    fun keysThatCannotBeReadJustNowEndNothing() {
        connected()
        val fresh = rondu.restarted()
        rondu.keys.unreadable = true
        assertEquals(Ending.KeysGone, fresh.turn())
        assertEquals(Stage.Active, rondu.side(youThere).stage)
        you.records(ronduHere, 1_500, "Auto")
        you.turn()
        rondu.keys.unreadable = false
        assertEquals(Ending.CaughtUp, fresh.turn())
        bothAgree(1_500)
    }

    @Test
    fun oneConnectionGoesWhileAnotherStays() {
        val sasti = handset("Sasti")
        val channel = connected()
        val sastiHere = you.add("Sasti")
        connect(you, sastiHere, sasti, sasti.add("Parth"), network)
        everyoneCatchesUp(you, sasti, rondu)
        you.home.run { you.home.book.change { it.remove(channel, ThisPhone) } }
        everyoneCatchesUp(you, rondu, sasti)
        assertTrue(you.keys.hasKeys())
        assertEquals(0, you.isAlone)
        you.records(sastiHere, 300)
        everyoneCatchesUp(you, sasti)
        assertEquals(-300L, sasti.home.load().sides.values.single().balanceMinor)
    }
}

/** A rule, applied the way the gate applies one. */
suspend fun Book.change(rule: (Phone) -> Phone) = transaction {
    val before = load()
    save(before, rule(before))
}
