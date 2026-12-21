package com.kg.merapaisa.sync

import com.kg.merapaisa.data.base64UrlDecode
import com.kg.merapaisa.data.base64UrlEncode
import com.kg.merapaisa.sync.crypto.newRandomId
import com.kg.merapaisa.sync.crypto.randomBytes
import com.kg.merapaisa.sync.crypto.sealFor
import com.kg.merapaisa.sync.pairing.InviteKind
import com.kg.merapaisa.sync.pairing.InviteState
import com.kg.merapaisa.sync.pairing.Invited
import com.kg.merapaisa.sync.pairing.NotHere
import com.kg.merapaisa.sync.pairing.PairLink
import com.kg.merapaisa.sync.pairing.at
import com.kg.merapaisa.sync.pairing.connectingUntil
import com.kg.merapaisa.sync.pairing.other
import com.kg.merapaisa.sync.relay.FakeRelay
import com.kg.merapaisa.sync.relay.PretendNetwork
import com.kg.merapaisa.sync.relay.RelayClient
import com.kg.merapaisa.sync.relay.RelayRefused
import com.kg.merapaisa.sync.rules.Compared
import com.kg.merapaisa.sync.rules.Dispute
import com.kg.merapaisa.sync.rules.Stage
import com.kg.merapaisa.sync.rules.remove
import com.kg.merapaisa.sync.store.InviteRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Connecting two whole phones by QR or link, with everything that can get in between. */
abstract class PairingChecks {

    private val relay = FakeRelay(System.currentTimeMillis())
    protected val network = PretendNetwork(relay)

    abstract fun handset(name: String): Handset

    private val you by lazy { handset("Parth") }
    private val asha by lazy { handset("Asha") }
    private val ashaHere by lazy { you.add("Asha") }
    private val youThere by lazy { asha.add("Parth") }

    private fun Handset.makes(personId: Long, kind: InviteKind = InviteKind.Link, again: Boolean = false): Invited =
        home.run { (engine.pair { invite(it, personId, kind, name, again) } as Stepped.Done).value }

    private fun Handset.link(personId: Long, kind: InviteKind = InviteKind.Link, again: Boolean = false): PairLink =
        (makes(personId, kind, again) as Invited.Ok).link

    private fun Handset.opens(link: PairLink, personId: Long, again: Boolean = false): NotHere? =
        home.run { (engine.pair { join(it, link, personId, name, again) } as Stepped.Done).value }

    private fun Handset.answers(yes: Boolean) {
        val asked = invites().single { it.at == InviteState.Asking }
        home.run { engine.pair { answer(it, asked.inviteId, yes) } }
    }

    private fun Handset.invites(): List<InviteRow> = home.run { dao.invites() }
    private fun Handset.looks() = home.run { engine.look() }

    /** Edit person keeps this person's currency as it is, because a connection with them is being made. */
    private fun Handset.holdsCurrency(personId: Long) = invites().any { it.personId == personId && (it.connectingUntil() ?: 0) > relay.now }
    private fun Handset.connections() = home.load().sides.values.filter { !it.ended }

    private fun together(a: Handset, personOfA: Long, b: Handset, personOfB: Long) {
        everyoneCatchesUp(a, b)
        val sides = listOf(a.connections().single { it.personId == personOfA }, b.connections().single { it.personId == personOfB })
        assertEquals(listOf(Stage.Active, Stage.Active), sides.map { it.stage })
        assertEquals("on one and the same", 1, sides.map { it.channelId }.toSet().size)
        assertEquals(emptyList<InviteRow>(), a.invites() + b.invites())
        val (here, there) = a.balance(personOfA) to b.balance(personOfB)
        a.records(personOfA, 12_300, "Tea")
        everyoneCatchesUp(a, b)
        assertEquals(here + 12_300 to there - 12_300, a.balance(personOfA) to b.balance(personOfB))
    }

    private fun nothingIsLeft(vararg phones: Handset) {
        phones.forEach {
            it.turn()
            assertEquals("$it", emptyList<InviteRow>(), it.invites())
            assertFalse("$it keeps no keys", it.keys.hasKeys())
            assertEquals(Ending.Nobody, it.turn())
        }
        assertEquals(0, relay.counts.getValue("devices"))
        assertEquals(0, relay.counts.getValue("channels"))
    }

    @Test
    fun aLinkConnectsTwoPhonesOnceBothHaveSaidYes() {
        you.records(ashaHere, 500, "Chai")
        val link = you.link(ashaHere)
        assertEquals("Parth" to "INR", link.name to link.currency)
        assertEquals(relay.now + 24 * 60 * 60_000L, link.expiresAt)
        assertNull(asha.opens(link, youThere))
        assertEquals(InviteState.Waiting, asha.invites().single().at)
        assertEquals("nobody is connected before the second yes", 0, you.connections().size + asha.connections().size)

        you.looks()
        assertEquals("Asha", you.invites().single().other!!.name)
        assertEquals(0, you.connections().size)
        you.answers(yes = true)
        asha.looks()
        together(you, ashaHere, asha, youThere)
    }

    @Test
    fun aCurrencyChangedBeforeTheYesEndsIt() {
        you.records(ashaHere, 500, "Chai")
        val link = you.link(ashaHere)
        assertNull(asha.opens(link, youThere))
        you.looks()
        assertTrue(you.home.run { you.home.ledger.convertCurrency(ashaHere, "USD", 0.012, "INR") })
        you.answers(yes = true)
        notConnectedInTwoCurrencies()
        assertEquals("what was converted stays", 6L, you.balance(ashaHere))
    }

    @Test
    fun aCurrencyChangedWhileWaitingForTheYesEndsIt() {
        val link = you.link(ashaHere)
        assertNull(asha.opens(link, youThere))
        asha.records(youThere, 500, "Chai")
        assertTrue(asha.home.run { asha.home.ledger.convertCurrency(youThere, "USD", 0.012, "INR") })
        you.looks()
        you.answers(yes = true)
        notConnectedInTwoCurrencies()
        assertEquals(6L, asha.balance(youThere))
    }

    @Test
    fun theCurrencyIsHeldOnBothPhonesWhileConnecting() {
        you.link(ashaHere, InviteKind.Qr)
        assertTrue("a QR that can be opened", you.holdsCurrency(ashaHere))
        relay.now += 10 * 60_000L + 1
        assertFalse("not once it has stopped working, before anything else is heard", you.holdsCurrency(ashaHere))

        val link = you.link(ashaHere)
        assertTrue("a link that can be opened", you.holdsCurrency(ashaHere))
        assertNull(asha.opens(link, youThere))
        assertTrue("opened there and waiting", asha.holdsCurrency(youThere))
        you.looks()
        assertTrue("asked here", you.holdsCurrency(ashaHere))
        you.answers(yes = true)
        asha.looks()
        together(you, ashaHere, asha, youThere)
        assertFalse("connected, the connection holds it instead", you.holdsCurrency(ashaHere) || asha.holdsCurrency(youThere))
    }

    @Test
    fun stoppingLetsTheCurrencyChange() {
        val qr = you.link(ashaHere, InviteKind.Qr)
        you.home.run { you.engine.pair { withdraw(it, qr.inviteId) } }
        assertFalse("Stop showing it", you.holdsCurrency(ashaHere))

        val link = you.link(ashaHere)
        assertNull(asha.opens(link, youThere))
        asha.home.run { asha.engine.pair { drop(it, link.inviteId) } }
        assertFalse("Stop waiting", asha.holdsCurrency(youThere))
        you.looks()
        assertTrue(you.holdsCurrency(ashaHere))
        you.answers(yes = false)
        assertFalse("Don't connect", you.holdsCurrency(ashaHere))
    }

    private fun notConnectedInTwoCurrencies() {
        asha.looks()
        everyoneCatchesUp(you, asha)
        you.looks()
        asha.looks()
        everyoneCatchesUp(you, asha)
        assertEquals("nobody stays connected", 0, you.connections().size + asha.connections().size)
        assertTrue("it is over on both", (you.invites() + asha.invites()).all { it.at.over })
    }

    @Test
    fun aQrIsTheSameLinkForTenMinutes() {
        val link = you.link(ashaHere, InviteKind.Qr)
        assertEquals(relay.now + 10 * 60_000L, link.expiresAt)
        asha.opens(link, youThere)
        you.looks()
        you.answers(yes = true)
        together(you, ashaHere, asha, youThere)
    }

    @Test
    fun itWorksOnce() {
        val link = you.link(ashaHere)
        val sasti = handset("Sasti")
        val youAtSasti = sasti.add("Parth")
        asha.opens(link, youThere)
        assertNull(sasti.opens(link, youAtSasti))
        assertEquals(InviteState.Used, sasti.invites().single().at)
        you.looks()
        you.answers(yes = true)
        assertNull("nor once they are connected", sasti.opens(link, youAtSasti))
        assertEquals(InviteState.Used, sasti.invites().single().at)
        together(you, ashaHere, asha, youThere)
        sasti.home.run { sasti.engine.pair { forget(link.inviteId) } }
        sasti.turn()
        assertFalse(sasti.keys.hasKeys())
    }

    @Test
    fun itStopsWorkingInTime() {
        val link = you.link(ashaHere, InviteKind.Qr)
        relay.now += 10 * 60_000L + 1
        asha.opens(link, youThere)
        assertEquals(InviteState.Late, asha.invites().single().at)
        asha.home.run { asha.engine.pair { forget(link.inviteId) } }
        nothingIsLeft(you, asha)
    }

    @Test
    fun oneThatNobodyOpensLeavesNothingBehind() {
        you.link(ashaHere)
        assertEquals("it waits", Ending.CaughtUp, you.turn())
        assertTrue(you.keys.hasKeys())
        relay.now += 25 * 60 * 60_000L
        nothingIsLeft(you)
        assertEquals(1, you.isAlone)
    }

    @Test
    fun aNewOneTakesThePlaceOfTheLast() {
        val first = you.link(ashaHere, InviteKind.Qr)
        val second = you.link(ashaHere)
        asha.opens(first, youThere)
        assertEquals(InviteState.Cancelled, asha.invites().single().at)
        assertNull(asha.opens(second, youThere))
        you.looks()
        you.answers(yes = true)
        together(you, ashaHere, asha, youThere)
    }

    @Test
    fun closingTheQrEndsIt() {
        val link = you.link(ashaHere, InviteKind.Qr)
        assertEquals(Stepped.Done(true), you.home.run { you.engine.pair { withdraw(it, link.inviteId) } })
        asha.opens(link, youThere)
        assertEquals(InviteState.Cancelled, asha.invites().single().at)
        asha.home.run { asha.engine.pair { forget(link.inviteId) } }
        nothingIsLeft(you, asha)
    }

    @Test
    fun whoeverHasJustOpenedItIsAnsweredFirst() {
        val link = you.link(ashaHere, InviteKind.Qr)
        asha.opens(link, youThere)
        assertEquals("closing the QR comes too late", Stepped.Done(false), you.home.run { you.engine.pair { withdraw(it, link.inviteId) } })
        assertEquals(InviteState.Asking, you.invites().single().at)
        assertEquals(Invited.AnswerFirst, you.makes(ashaHere))
        you.answers(yes = false)
        assertTrue(you.makes(ashaHere) is Invited.Ok)
    }

    @Test
    fun aLinkIsYourOwnEvenOnceItIsUsed() {
        val link = you.link(ashaHere)
        assertTrue(you.home.run { you.engine.isOwn(link) })
        asha.opens(link, youThere)
        you.looks()
        you.answers(yes = true)
        asha.looks()
        assertEquals("the invite has gone with it", 0, you.invites().size)
        assertTrue(you.home.run { you.engine.isOwn(link) })
        assertTrue(!asha.home.run { asha.engine.isOwn(link) })
    }

    @Test
    fun aNoIsTold() {
        val link = you.link(ashaHere)
        asha.opens(link, youThere)
        you.looks()
        you.answers(yes = false)
        asha.looks()
        assertEquals(InviteState.Declined, asha.invites().single().at)
        asha.home.run { asha.engine.pair { forget(link.inviteId) } }
        nothingIsLeft(you, asha)
        assertEquals("the ledgers are as they were", 0, you.home.load().sides.size + asha.home.load().sides.size)
    }

    @Test
    fun anAnswerThatNeverComes() {
        val link = you.link(ashaHere)
        asha.opens(link, youThere)
        repeat(8) {
            relay.now += FakeRelay.DAY
            relay.cleanup()
        }
        asha.looks()
        assertEquals(InviteState.Unanswered, asha.invites().single().at)
        you.looks()
        assertEquals("a yes after that comes to nothing", InviteState.Asking, you.invites().singleOrNull()?.at ?: InviteState.Asking)
        asha.home.run { asha.engine.pair { forget(link.inviteId) } }
        nothingIsLeft(you, asha)
    }

    @Test
    fun notForEveryone() {
        val link = you.link(ashaHere)
        assertEquals(NotHere.Own, you.opens(link, you.add("Someone")))
        assertEquals(NotHere.OtherCurrency, asha.opens(link, asha.add("Parth in the US", "USD")))
        val gone = asha.add("Gone").also { id -> asha.home.run { asha.home.people.deletePersonWithHistory(asha.home.people.getPersonNow(id)!!) } }
        assertEquals(NotHere.PersonGone, asha.opens(link, gone))
        assertNull(asha.opens(link, youThere))
        you.looks()
        you.answers(yes = true)
        together(you, ashaHere, asha, youThere)

        val sasti = handset("Sasti")
        assertEquals(NotHere.PersonConnected, asha.opens(sasti.link(sasti.add("Asha")), youThere))
        val again = you.link(you.add("Asha from work"))
        assertEquals("one connection in each currency with the same phone", NotHere.SamePhone, asha.opens(again, asha.add("Parth from work")))
        val dollars = you.link(you.add("Asha abroad", "USD"))
        assertNull(asha.opens(dollars, asha.add("Parth abroad", "USD")))
        assertEquals(Invited.NotNow, you.makes(ashaHere))
    }

    @Test
    fun whoCannotShowTheyReadItIsNeverAskedAbout() {
        val thief = handset("Nobody you know")
        fun RelayClient.joins(link: PairLink, sealedFor: String, about: String, vararg says: Pair<String, String>) {
            val text = says.joinToString(",", "{\"v\":1,", "}") { (name, value) -> "\"$name\":\"$value\"" }
            join(link.inviteId, newRandomId(), base64UrlEncode(sealFor(sealedFor, text.toByteArray(), about)!!))
        }
        val keys = thief.keys.getOrCreate()
        val key = base64UrlEncode(randomBytes(32))
        val client = RelayClient(keys, network, clock = { relay.now }).also { it.register() }
        val honest = { link: PairLink -> arrayOf("secret" to link.secret, "key" to key, "from" to keys.signingKey, "name" to "Asha", "currency" to "INR") }
        val ways = listOf<(PairLink) -> Unit>(
            { client.join(it.inviteId, newRandomId(), "nonsense") },
            { client.joins(it, it.agreementKey, it.inviteId, *honest(it).also { said -> said[0] = "secret" to base64UrlEncode(randomBytes(32)) }) },
            { client.joins(it, it.agreementKey, it.inviteId, *honest(it).drop(1).toTypedArray()) },
            { client.joins(it, it.agreementKey, "another invite", *honest(it)) },
            { client.joins(it, it.agreementKey, it.inviteId, *honest(it).also { said -> said[2] = "from" to asha.keys.getOrCreate().signingKey }) },
            { client.joins(it, it.agreementKey, it.inviteId, *honest(it).also { said -> said[1] = "key" to "c2hvcnQ" }) },
            { client.joins(it, it.agreementKey, it.inviteId, *honest(it).also { said -> said[3] = "name" to " " }) },
            { client.joins(it, it.agreementKey, it.inviteId, *honest(it).also { said -> said[4] = "currency" to "USD" }) }
        )
        for ((i, way) in ways.withIndex()) {
            val link = you.link(ashaHere)
            way(link)
            you.looks()
            assertEquals("way $i", emptyList<InviteRow>(), you.invites())
            assertEquals("way $i", "no_invite", assertThrows(RelayRefused::class.java) { client.look(link.inviteId) }.error)
        }
        val link = you.link(ashaHere)
        client.joins(link, link.agreementKey, link.inviteId, *honest(link))
        you.looks()
        assertEquals("and the same with nothing wrong is", InviteState.Asking, you.invites().single().at)
    }

    @Test
    fun eachOpensTheOthers() {
        val yours = you.link(ashaHere)
        val hers = asha.link(youThere)
        assertNull("opening hers closes yours", you.opens(hers, ashaHere))
        assertNull(asha.opens(yours, youThere).takeIf { it != NotHere.AnswerFirst })
        everyoneCatchesUp(asha, you)
        asha.answers(yes = true)
        you.looks()
        together(asha, youThere, you, ashaHere)
        assertEquals(1, relay.counts.getValue("channels"))
    }

    @Test
    fun anAnswerThatGetsLostChangesNothing() = whateverHappens { fails -> network.onTheWayBack = { if (fails()) throw IOException("the answer is lost") } }

    @Test
    fun aRequestThatNeverGetsThereChangesNothing() = whateverHappens { fails -> network.onTheWay = { if (fails()) throw IOException("no signal") } }

    /** The whole of it over and over, with one request after another going wrong. */
    private fun whateverHappens(arrange: (fails: () -> Boolean) -> Unit) {
        var last = 0
        do {
            val at = last++
            var asked = 0
            arrange { asked++ == at }
            val a = handset("Parth")
            val b = handset("Asha")
            val hers = a.add("Asha")
            val his = b.add("Parth")
            fun <T> untilDone(step: () -> Stepped<T>): T {
                repeat(3) { (step() as? Stepped.Done)?.let { return it.value } }
                throw AssertionError("it never got there, with request $at going wrong")
            }
            val link = (untilDone { a.home.run { a.engine.pair { invite(it, hers, InviteKind.Link, "Parth") } } } as Invited.Ok).link
            untilDone { b.home.run { b.engine.pair { join(it, link, his, "Asha") } } }
            repeat(2) { b.looks() }
            assertEquals("request $at", InviteState.Waiting, b.invites().single().at)
            repeat(2) { a.looks() }
            a.answers(yes = true)
            together(a, hers, b, his)
        } while (asked > at)
        assertTrue("$last requests were tried", last > 12)
        network.onTheWayBack = {}
        network.onTheWay = {}
    }

    @Test
    fun aPhoneThatDiesAtTheYesGoesOnWithIt() {
        val link = you.link(ashaHere)
        asha.opens(link, youThere)
        you.looks()
        you.home.book.dies = true
        try { you.answers(yes = true) } catch (_: Died) { }
        assertEquals(InviteState.Accepting, you.invites().single().at)
        you.home.book.dies = false
        together(you, ashaHere, asha, youThere)
    }

    @Test
    fun stoppingToWaitEndsItEvenIfTheYesComesLater() {
        val link = you.link(ashaHere)
        asha.opens(link, youThere)
        asha.home.run { asha.engine.pair { drop(it, link.inviteId) } }
        assertEquals(InviteState.Dropping, asha.invites().single().at)
        you.looks()
        you.answers(yes = true)
        everyoneCatchesUp(asha, you)
        assertEquals(Stage.Gone, you.side(ashaHere).stage)
        assertEquals(0, asha.home.load().sides.size)
        nothingIsLeft(you, asha)
    }

    @Test
    fun whoIsDeletedMeanwhileIsNotConnected() {
        val link = you.link(ashaHere)
        asha.opens(link, youThere)
        you.looks()
        you.home.run { you.home.people.deletePersonWithHistory(you.home.people.getPersonNow(ashaHere)!!) }
        assertEquals("the question goes with them", emptyList<InviteRow>(), you.invites())
        asha.home.run { asha.home.people.deletePersonWithHistory(asha.home.people.getPersonNow(youThere)!!) }
        nothingIsLeft(you, asha)
    }

    @Test
    fun connectingAgainKeepsWhatIsDisputed() {
        asha.opens(you.link(ashaHere), youThere)
        you.looks()
        you.answers(yes = true)
        together(you, ashaHere, asha, youThere)
        you.records(ashaHere, 700, "Auto")
        everyoneCatchesUp(you, asha)
        val auto = asha.side(youThere).rows.values.single { it.note == "Auto" }.uid
        asha.home.run { asha.home.gate.dispute(youThere, auto, whole = true) }
        everyoneCatchesUp(asha, you)
        val first = you.side(ashaHere).channelId
        you.home.run { you.home.book.change { it.remove(first, ThisPhone) } }
        everyoneCatchesUp(you, asha)
        assertEquals(12_300L to -12_300L, you.balance(ashaHere) to asha.balance(youThere))

        // The other way round this time.
        you.opens(asha.link(youThere), ashaHere)
        asha.looks()
        asha.answers(yes = true)
        together(asha, youThere, you, ashaHere)
        assertTrue(first != you.side(ashaHere).channelId)
        assertEquals("what both have counts once", 0L, you.balance(ashaHere))
        for (side in listOf(you.side(ashaHere), asha.side(youThere))) assertEquals(Dispute.Entry, side.shown.entries.getValue(auto).dispute)
        assertEquals(Outcome.Done, asha.home.run { asha.home.gate.accept(youThere, auto) })
        everyoneCatchesUp(asha, you)
        assertEquals(700L to -700L, you.balance(ashaHere) to asha.balance(youThere))
    }

    /** Connected, with an entry that Asha disputes and one that hasn't been sent. */
    private fun connectedWithSomethingOpen(): String {
        asha.opens(you.link(ashaHere), youThere)
        you.looks()
        you.answers(yes = true)
        together(you, ashaHere, asha, youThere)
        you.records(ashaHere, 700, "Auto")
        everyoneCatchesUp(you, asha)
        val auto = asha.side(youThere).rows.values.single { it.note == "Auto" }.uid
        asha.home.run { asha.home.gate.dispute(youThere, auto, whole = true) }
        everyoneCatchesUp(asha, you)
        you.records(ashaHere, 50, "Chai")
        return auto
    }

    private fun carriedOn(auto: String, theirs: Handset) {
        val here = you.side(ashaHere)
        val there = theirs.side(youThere)
        assertEquals("what both have counts once", 12_350L to -12_350L, here.balanceMinor to there.balanceMinor)
        for (side in listOf(here, there)) assertEquals(Dispute.Entry, side.shown.entries.getValue(auto).dispute)
        assertEquals(emptyList<InviteRow>(), you.invites() + theirs.invites())
        assertEquals(Outcome.Done, theirs.home.run { theirs.home.gate.accept(youThere, auto) })
        everyoneCatchesUp(theirs, you)
        assertEquals(13_050L to -13_050L, you.balance(ashaHere) to theirs.balance(youThere))
    }

    @Test
    fun anotherPhoneOfTheirsTakesThePlaceOfTheOneYouAreConnectedWith() {
        val auto = connectedWithSomethingOpen()
        val first = you.side(ashaHere).channelId
        val moved = asha.movedTo("Asha")
        assertEquals(Ending.KeysGone, moved.turn())
        val link = moved.link(youThere)
        assertEquals("not without saying so", NotHere.PersonConnected, you.opens(link, ashaHere))
        assertEquals(null, you.opens(link, ashaHere, again = true))
        assertEquals("until both have said yes the old one goes on", first, you.side(ashaHere).channelId)
        moved.looks()
        moved.answers(yes = true)
        repeat(3) { you.turn(); moved.turn() }
        assertTrue(first != you.side(ashaHere).channelId)
        assertEquals(listOf(you.side(ashaHere).channelId), you.home.load().sides.keys.toList())
        everyoneCatchesUp(you, moved)
        carriedOn(auto, moved)
        // The phone she had never asks again, so the relay lets go of the old one after a month.
        relay.now += 31 * FakeRelay.DAY
        relay.cleanup()
        assertEquals(1, relay.counts.getValue("channels"))
    }

    @Test
    fun theSameFromYourOwnPhone_andTheirOldOneHearsThatItIsOver() {
        connectedWithSomethingOpen()
        val fresh = handset("Asha's new phone")
        val youOnIt = fresh.add("Parth")
        assertEquals(Invited.NotNow, you.makes(ashaHere))
        fresh.opens(you.link(ashaHere, again = true), youOnIt)
        you.looks()
        assertEquals(InviteState.Asking, you.invites().single().at)
        everyoneCatchesUp(you, asha)
        assertEquals("the old one still goes on", 12_350L to -12_350L, you.balance(ashaHere) to asha.balance(youThere))
        you.answers(yes = true)
        everyoneCatchesUp(you, fresh, asha)
        assertEquals(Stage.Gone, asha.side(youThere).stage)
        assertEquals("and keeps its ledger", -12_350, asha.balance(youThere))
        assertEquals("everything counts on a phone that had nothing", Compared(theirs = 2), fresh.side(youOnIt).compared)
        assertEquals(12_350L to -12_350L, you.balance(ashaHere) to fresh.balance(youOnIt))
    }

    @Test
    fun aNoLeavesTheConnectionYouHaveAsItWas() {
        connectedWithSomethingOpen()
        val first = you.side(ashaHere).channelId
        val fresh = handset("Someone else")
        fresh.opens(you.link(ashaHere, again = true), fresh.add("Parth"))
        you.looks()
        you.answers(yes = false)
        everyoneCatchesUp(you, asha)
        assertEquals(first, you.side(ashaHere).channelId)
        assertEquals(12_350L to -12_350L, you.balance(ashaHere) to asha.balance(youThere))
    }

    @Test
    fun keysThatCannotBeReadAreReplacedOnlyWhenSomeoneConnects_andWhatTheyHadIsOver() {
        val auto = connectedWithSomethingOpen()
        val restarted = asha.restarted()
        asha.keys.unreadable = true
        assertEquals(Ending.KeysGone, restarted.turn())
        assertEquals(Stage.Active, asha.side(youThere).stage)
        val link = restarted.link(youThere, again = true)
        assertEquals(Stage.Cut, asha.side(youThere).stage)
        assertEquals(null, you.opens(link, ashaHere, again = true))
        restarted.looks()
        restarted.answers(yes = true)
        repeat(3) { you.turn(); restarted.turn() }
        everyoneCatchesUp(you, restarted)
        carriedOn(auto, restarted)
    }

    @Test
    fun theSecretIsNeverStoredOrSentAsItIs() {
        val sent = ArrayList<String>()
        network.onTheWay = { sent += it.path + String(it.body) }
        val link = you.link(ashaHere)
        asha.opens(link, youThere)
        you.looks()
        you.answers(yes = true)
        together(you, ashaHere, asha, youThere)
        network.onTheWay = {}
        assertTrue(sent.none { link.secret in it || "Asha" in it || "Parth" in it || "Tea" in it })
        assertEquals(32, base64UrlDecode(link.secret)!!.size)
    }
}
