package com.kg.merapaisa.notify

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.service.notification.StatusBarNotification
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kg.merapaisa.data.AppDatabase
import com.kg.merapaisa.sync.Handset
import com.kg.merapaisa.sync.TestTime
import com.kg.merapaisa.sync.connect
import com.kg.merapaisa.sync.databaseHome
import com.kg.merapaisa.sync.emptyDatabase
import com.kg.merapaisa.sync.everyoneCatchesUp
import com.kg.merapaisa.sync.relay.FakeRelay
import com.kg.merapaisa.sync.relay.PretendNetwork
import com.kg.merapaisa.sync.rules.Dispute
import com.kg.merapaisa.sync.rules.News
import com.kg.merapaisa.sync.rules.Told
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** What is really in the notification shade after somebody else has done something, and what its button does. */
@RunWith(AndroidJUnit4::class)
class NotificationsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val shade = context.getSystemService(NotificationManager::class.java)
    private val network = PretendNetwork(FakeRelay(System.currentTimeMillis()))
    private val databases = ArrayList<AppDatabase>()
    private val asha = phone("Asha")
    private val you = phone("Parth")
    private var lockOn = false
    private val notifications = Notifications(context, databases[1]) { lockOn }
    private var ashaHere = 0L
    private var youThere = 0L

    private fun phone(name: String): Handset {
        val db = emptyDatabase().also { databases += it }
        val around = TestTime(network)
        return Handset(name, databaseHome(db, around), db.syncDao(), network, around)
    }

    @Before
    fun connected() {
        assumeTrue("notifications are off for this app", notifications.areAllowed)
        shade.cancelAll()
        ashaHere = you.add("Asha")
        youThere = asha.add("Parth")
        connect(asha, youThere, you, ashaHere, network)
        everyoneCatchesUp(asha, you)
        you.news.clear()
    }

    @After
    fun tidy() {
        shade.cancelAll()
        databases.forEach { it.close() }
    }

    /** Everyone's turns, and then what they bring. */
    private fun sync() {
        everyoneCatchesUp(asha, you)
        runBlocking { notifications.tell(you.news.toList()) }
        you.news.clear()
    }

    /** What is shown, without the line that holds each person's together. Android takes a moment over it. */
    private fun shown(count: Int): List<StatusBarNotification> {
        fun now() = shade.activeNotifications.filter { it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 }
        repeat(50) { if (now().size == count) return now().sortedBy { it.postTime } else Thread.sleep(40) }
        return now().also { assertEquals(it.map { one -> one.text }.toString(), count, it.size) }
    }

    private val StatusBarNotification.text get() = notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
    private val StatusBarNotification.title get() = notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
    private fun StatusBarNotification.buttons() = notification.actions.orEmpty().map { it.title.toString() }
    private fun awaits(text: String): StatusBarNotification {
        repeat(50) { shown(1).single().let { if (it.text == text) return it }; Thread.sleep(40) }
        return shown(1).single().also { assertEquals(text, it.text) }
    }

    @Test
    fun anEntryHasOneNotificationWhichLaterChangesReplace() {
        asha.records(youThere, 20_000, "lunch")
        sync()
        val first = awaits("Asha recorded ₹200 you owe them: lunch")
        assertEquals("Asha" to listOf("Dispute"), first.title to first.buttons())
        asha.home.run { asha.home.ledger.editTransaction(asha.home.people.getTransactionsForPersonNow(youThere).single().copy(amountMinor = 25_000)) }
        sync()
        awaits("Asha changed lunch from ₹200 to ₹250.")
        asha.records(youThere, 1_000, "tea")
        sync()
        assertEquals(2, shown(2).size)
    }

    @Test
    fun aLockedScreenThatHidesThingsShowsNoNameAndNoAmount() {
        asha.records(youThere, 20_000, "lunch")
        sync()
        val seen = shown(1).single().notification
        assertEquals(Notification.VISIBILITY_PRIVATE, seen.visibility)
        val public = seen.publicVersion
        assertEquals("Mera Paisa", public.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("1 update", public.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertNull(public.actions)
    }

    @Test
    fun withTheAppLockOnThereIsOnlyACount() {
        lockOn = true
        asha.records(youThere, 20_000, "lunch")
        sync()
        assertEquals("Mera Paisa", awaits("1 update").title)
        asha.records(youThere, 1_000, "tea")
        asha.records(youThere, 2_000, "cake")
        sync()
        val counted = awaits("3 updates")
        assertEquals(emptyList<String>(), counted.buttons())
        assertEquals("not even the summary names anyone", 1, shade.activeNotifications.size)
        notifications.inFront = true
        shown(0)
        notifications.inFront = false
        asha.records(youThere, 3_000, "juice")
        sync()
        awaits("1 update")
    }

    @Test
    fun someoneQuietIsOnlyHeardWhenTheyDispute() {
        you.records(ashaHere, 20_000, "cab")
        sync()
        you.home.run { you.dao.setNotify(ashaHere, false) }
        asha.records(youThere, 1_000, "tea")
        sync()
        shown(0)
        val cab = asha.side(youThere).shown.entries.values.single { it.now.row?.note == "cab" }.uid
        asha.home.run { asha.home.gate.dispute(youThere, cab, whole = true) }
        sync()
        assertEquals(emptyList<String>(), awaits("Asha disputes ₹200 for cab, so it doesn't count now.").buttons())
    }

    @Test
    fun nothingIsShownForAHistoryThatIsOpen() {
        asha.records(youThere, 20_000, "lunch")
        sync()
        shown(1)
        notifications.reading(ashaHere, true)
        shown(0)
        asha.records(youThere, 1_000, "tea")
        sync()
        shown(0)
        // The connection, opened over the history and closed again.
        notifications.reading(ashaHere, true)
        notifications.reading(ashaHere, false)
        asha.records(youThere, 1_500, "juice")
        sync()
        shown(0)
        notifications.reading(ashaHere, false)
        asha.records(youThere, 2_000, "cake")
        sync()
        awaits("Asha recorded ₹20 you owe them: cake")
    }

    @Test
    fun aQuestionIsAskedInTheAppWhileItIsOpen() {
        val asking = News(ashaHere, Told.Asking, uid = "an invite")
        notifications.inFront = true
        runBlocking { notifications.tell(listOf(asking)) }
        shown(0)
        notifications.inFront = false
        runBlocking { notifications.tell(listOf(asking)) }
        awaits("Someone has opened your link or QR for Asha. Open Mera Paisa to answer.")
    }

    @Test
    fun manyAtOnceAreOneLine() {
        repeat(12) { asha.records(youThere, 1_000, "tea $it") }
        sync()
        awaits("Asha recorded or changed 12 entries. You now owe them ₹120.")
    }

    @Test
    fun disputingFromTheNotification() {
        asha.records(youThere, 20_000, "lunch")
        everyoneCatchesUp(asha, you)
        val news = you.news.single()
        val offer = Offer(ashaHere, news.uid, news.seq, Dispute.Entry, deleted = false)
        sync()
        runBlocking { notifications.dispute(offer, you.home.gate, phoneIsLocked = true) { error("sent from a locked phone") } }
        assertEquals("it can be tried again", listOf("Dispute"), awaits("Unlock your phone first, then tap Dispute.").buttons())
        assertEquals(-20_000, you.balance(ashaHere))
        runBlocking { notifications.dispute(offer, you.home.gate, phoneIsLocked = false) { false } }
        assertEquals(emptyList<String>(), awaits("Disputed. Asha hears of it once you're online.").buttons())
        assertEquals(0, you.balance(ashaHere))
        runBlocking { notifications.dispute(offer, you.home.gate, phoneIsLocked = false) { error("sent twice") } }
        awaits("Disputed. Asha hears of it once you're online.")
        sync()
        assertEquals("and it got there", 0, asha.balance(youThere))
    }

    @Test
    fun theLockWentOnAfterItWasShown() {
        asha.records(youThere, 20_000, "lunch")
        everyoneCatchesUp(asha, you)
        val news = you.news.single()
        sync()
        shown(1)
        lockOn = true
        runBlocking { notifications.dispute(Offer(ashaHere, news.uid, news.seq, Dispute.Entry, deleted = false), you.home.gate, false) { true } }
        shown(0)
        assertEquals(-20_000, you.balance(ashaHere))
    }

    @Test
    fun aButtonKeepsWhatItIsAbout() {
        val offer = Offer(7, "a uid", 12, Dispute.Change, deleted = true)
        assertEquals(offer, Offer.read(offer.intent(context)))
        assertEquals(false, offer.intent(context).filterEquals(offer.copy(uid = "another").intent(context)))
    }
}
