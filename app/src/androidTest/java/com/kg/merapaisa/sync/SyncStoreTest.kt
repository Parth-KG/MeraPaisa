package com.kg.merapaisa.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kg.merapaisa.data.AppDatabase
import com.kg.merapaisa.data.Person
import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.sync.rules.Agreed
import com.kg.merapaisa.sync.rules.By
import com.kg.merapaisa.sync.rules.Phone
import com.kg.merapaisa.sync.rules.Shared
import com.kg.merapaisa.sync.rules.Side
import com.kg.merapaisa.sync.rules.Simulator
import com.kg.merapaisa.sync.rules.Stage
import com.kg.merapaisa.sync.rules.Version
import com.kg.merapaisa.sync.store.Book
import com.kg.merapaisa.sync.store.ChannelRow
import com.kg.merapaisa.sync.store.OutboxRow
import com.kg.merapaisa.sync.store.SyncStore
import com.kg.merapaisa.sync.store.toRow
import com.kg.merapaisa.sync.store.writeOp
import com.kg.merapaisa.sync.wire.HistoryEntry
import com.kg.merapaisa.sync.wire.Kind
import com.kg.merapaisa.sync.wire.Op
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Connections in the real database.
 *
 * The three simulated phones do here what they do on the Mac, each with a database of its own, and die in
 * the middle of things just as often. `-e simulatorRuns` and `-e simulatorSeed` choose how many and which.
 */
@RunWith(AndroidJUnit4::class)
class SyncStoreTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val arguments = InstrumentationRegistry.getArguments()
    private val runs = arguments.getString("simulatorRuns")?.toLong() ?: 20L
    private val first = arguments.getString("simulatorSeed")?.toLong() ?: 0L

    private fun simulate(trouble: Boolean) {
        val seen = HashMap<String, Int>()
        for (seed in first until first + runs) {
            val open = ArrayList<AppDatabase>()
            try {
                val run = Simulator(seed, trouble, start = System.currentTimeMillis()) { _, around ->
                    databaseHome(emptyDatabase().also { open += it }, around)
                }
                run.run()
                run.seen.forEach { (what, times) -> seen.merge(what, times, Int::plus) }
            } finally {
                open.forEach { it.close() }
            }
        }
        if (runs < 10) return
        val expected = listOf("died halfway", "records", "settles up", "reverses", "moves", "moved from the group") +
            listOf("disputes an entry", "disputes a change", "disputes a move", "accepts", "withdraws", "refused Disputed")
        val missing = expected.filter { it !in seen }
        assertTrue("never came up: $missing, in ${seen.toSortedMap()}", missing.isEmpty())
    }

    @Test
    fun threePhonesAgreeOverTheRealDatabase() = simulate(trouble = false)

    @Test
    fun theyStillAgreeAfterAMonthAwayAnOldBackupOrAComparing() = simulate(trouble = true)

    // --- What the screens watch --------------------------------------------------------------------

    @Test
    fun theScreensSeeEachChangeAndNothingWithNobodyConnected() = runBlocking {
        val db = emptyDatabase()
        val seen = Channel<Phone?>(Channel.UNLIMITED)
        val watching = launch(Dispatchers.Default) { SyncStore(db).watch().collect { seen.send(it) } }
        suspend fun until(what: String, check: (Phone?) -> Boolean) {
            var last: Phone? = null
            withTimeoutOrNull(10_000) { do last = seen.receive() while (!check(last)) } ?: throw AssertionError("never saw $what, only $last")
        }
        try {
            val home = databaseHome(db, ThisPhone)
            until("nobody connected") { it == null }
            home.people.insertPerson(Person(id = 1, name = "Rondu"))
            home.ledger.recordAmount(1, 500, "Lunch")
            db.syncDao().insertChannel(channel())
            until("the connection, with what was recorded before it") { phone -> phone?.sides?.get("r")?.rows?.size == 1 }
            home.ledger.recordAmount(1, 250, "Cab")
            until("a new entry") { phone -> phone?.sides?.get("r")?.balanceMinor == 750L }
        } finally {
            watching.cancelAndJoin()
            db.close()
        }
    }

    private fun channel() = ChannelRow(
        channelId = "r", personId = 1, personUid = "", inviter = true, stage = Stage.Pairing.name,
        peerDeviceId = "", peerSignKey = "", peerName = "", currency = "INR", wrappedKey = "", createdAt = 0
    )

    // --- Killed midway -----------------------------------------------------------------------------

    private val name = "killed-midway"
    private val copy = "killed-midway-copy"

    @Before
    @After
    fun noFilesAreLeft() = listOf(name, copy).forEach { context.deleteDatabase(it) }

    private fun open(file: String) = Room.databaseBuilder(context, AppDatabase::class.java, file).build()

    /** What is on the flash right now, which is all that is left when the phone goes off. */
    private fun copyTheFiles() {
        context.deleteDatabase(copy)
        listOf("", "-wal", "-shm").map { context.getDatabasePath(name + it) to context.getDatabasePath(copy + it) }
            .filter { (from, _) -> from.exists() }
            .forEach { (from, to) -> from.copyTo(to) }
    }

    /** Copies the files when everything of a step is written and none of it is committed. */
    private inner class CopiesMidway(private val kept: Book) : Book by kept {
        var armed = false
        override suspend fun save(before: Phone, after: Phone) {
            kept.save(before, after)
            if (armed) copyTheFiles()
        }
    }

    private fun inTheCopy(): Phone {
        val db = open(copy)
        return try { databaseHome(db, ThisPhone).load() } finally { db.close() }
    }

    /** A message its own reader refuses could never be sent. Kept, it stopped every turn and every write, for good. */
    @Test
    fun aMessageThatCantBeReadBackHoldsNothingUp() {
        val db = emptyDatabase()
        try {
            val home = databaseHome(db, ThisPhone)
            home.run { home.people.insertPerson(Person(id = 1, name = "Rondu")) }
            home.connect(Side("r", 1, inviter = true))
            val unreadable = writeOp(Op.History(1, 1, 1, listOf(HistoryEntry("", 500, 1_700_000_000_000L, "Lunch")), emptyList(), emptyList()))
            home.run { db.syncDao().insertOutbox(listOf(OutboxRow(channelId = "r", envelopeId = "e1", body = unreadable, urgent = false, createdAt = 1_700_000_000_000L))) }

            assertTrue(home.load().sides.getValue("r").outbox.none { it.envelopeId == "e1" })
            // A write goes through the same reading, and goes on.
            home.run { home.ledger.recordEntries(listOf(Transaction(personId = 1, amountMinor = 100, note = "Chai"))) }
        } finally {
            db.close()
        }
    }

    @Test
    fun aPhoneKilledInTheMiddleOfAStepHasNoneOfIt() {
        val db = open(name)
        try {
            val book = CopiesMidway(SyncStore(db))
            val home = databaseHome(db, ThisPhone, book)
            home.run {
                home.people.insertPerson(Person(id = 1, name = "Rondu"))
                home.people.insertPerson(Person(id = 2, name = "Friend"))
            }
            val both = Transaction(personId = 1, amountMinor = 500, timestamp = 1_700_000_000_000L, note = "Lunch", uid = "a").toRow()
            home.connect(Side("r", 1, inviter = true, rows = mapOf("a" to both)))
            home.run {
                home.book.transaction {
                    val phone = home.book.load()
                    val side = phone.sides.getValue("r")
                    val theirs = Shared("a", "a", Kind.Plain, By.Them, Version(By.Them, 0, both))
                    home.book.save(phone, phone.copy(sides = mapOf("r" to side.copy(stage = Stage.Active, agreed = Agreed(mapOf("a" to theirs))))))
                }
            }

            book.armed = true
            val steps = listOf<suspend () -> Unit>(
                { home.ledger.recordEntries(listOf(1L, 2L).map { Transaction(personId = it, amountMinor = 100, note = "Split") }) },
                { home.ledger.moveDebt(1, 2, 100, youOwe = false) },
                { home.ledger.settle(1) },
                { home.gate.dispute(1, "a", whole = true) },
                { home.gate.accept(1, "a") },
                { home.ledger.deletePerson(home.people.getPersonNow(1)!!) }
            )
            steps.forEachIndexed { i, step ->
                val before = home.load()
                home.run(step)
                val after = home.load()
                assertNotEquals("step $i did something", before, after)
                assertEquals("killed in step $i", before, inTheCopy())
                copyTheFiles()
                assertEquals("killed after step $i", after, inTheCopy())
            }
        } finally {
            db.close()
        }
    }
}
