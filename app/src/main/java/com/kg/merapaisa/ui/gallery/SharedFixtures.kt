package com.kg.merapaisa.ui.gallery

import com.kg.merapaisa.data.PersonWithBalance
import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.sync.Ending
import com.kg.merapaisa.sync.rules.Agreed
import com.kg.merapaisa.sync.rules.By
import com.kg.merapaisa.sync.rules.Compared
import com.kg.merapaisa.sync.rules.Dispute
import com.kg.merapaisa.sync.rules.Outgoing
import com.kg.merapaisa.sync.rules.Own
import com.kg.merapaisa.sync.rules.Phone
import com.kg.merapaisa.sync.rules.Row
import com.kg.merapaisa.sync.rules.Shared
import com.kg.merapaisa.sync.rules.Side
import com.kg.merapaisa.sync.rules.Stage
import com.kg.merapaisa.sync.rules.Undone
import com.kg.merapaisa.sync.rules.Version
import com.kg.merapaisa.sync.store.toTransaction
import com.kg.merapaisa.sync.wire.Kind
import com.kg.merapaisa.sync.wire.Line
import com.kg.merapaisa.sync.wire.Op
import com.kg.merapaisa.sync.wire.What
import com.kg.merapaisa.ui.connect.SharedHistory
import com.kg.merapaisa.ui.connect.historyOf

/** A phone connected with Asha, with one of everything that can be between two people. */
object SharedFixtures {

    private const val HOUR = 60 * 60 * 1000L
    private const val DAY = 24 * HOUR
    private val now = System.currentTimeMillis()

    private fun row(uid: String, amountMinor: Long, ago: Long, note: String, moveId: String = "") =
        Row(uid, amountMinor, now - ago, note, if (moveId.isEmpty()) Kind.Plain else Kind.Move, moveId)

    private fun shared(
        row: Row, maker: By, to: Row? = row, by: By = maker, dispute: Dispute = Dispute.None, fixed: Boolean = false, held: Boolean? = null
    ) = Shared(
        row.uid, row.uid, row.kind, maker, now = Version(by, 2, to), before = if (to === row) null else Version(maker, 1, row), dispute = dispute, fixed = fixed,
        held = held, turn = if (row.moveId.isEmpty() || maker != By.Me) "" else "${row.moveId}@${row.timestamp}"
    )

    private fun side(
        person: PersonWithBalance, entries: List<Shared>, alone: List<Row> = emptyList(), compared: Compared? = null, outbox: List<Outgoing> = emptyList(),
        undone: List<Undone> = emptyList(), stage: Stage = Stage.Active
    ): Side {
        val side = Side(
            "with-${person.id}", person.id, inviter = true, stage = stage, agreed = Agreed(entries.associateBy { it.uid }),
            outbox = outbox, undone = undone, compared = compared
        )
        return side.copy(rows = side.shown.rows + alone.associateBy { it.uid })
    }

    private fun history(person: PersonWithBalance, phone: Phone): Pair<List<Transaction>, SharedHistory> {
        val rows = phone.sideOf(person.id)?.rows ?: phone.ledgers[person.id].orEmpty()
        val entries = rows.values.sortedByDescending { it.timestamp }.mapIndexed { i, row -> row.toTransaction(person.id, i + 1) }
        return entries to historyOf(person, entries, phone, Ending.Offline, Fixtures.mixedPeople.associate { it.id to it.name }, now)
    }

    private val asha = Fixtures.asha

    private val disputed: List<Shared> = run {
        val groceries = row("groceries", 200_00, 26 * HOUR, "Groceries")
        val chai = row("chai", -60_00, 27 * HOUR, "Chai")
        val tickets = row("tickets", 900_00, 3 * HOUR, "Movie tickets")
        listOf(
            shared(row("dinner", -450_00, 2 * HOUR, "Dinner at the new place near the station"), By.Them),
            shared(tickets, By.Me, dispute = Dispute.Entry),
            shared(row("cab", -1_200_50, 5 * HOUR, "Cab to the airport"), By.Them, dispute = Dispute.Entry),
            shared(groceries, By.Them, to = groceries.copy(amountMinor = 250_00), dispute = Dispute.Change),
            shared(chai, By.Them, to = null),
            shared(row("gift", -300_00, 28 * HOUR, "Gift for Jo"), By.Them, dispute = Dispute.Entry, fixed = true)
        )
    }

    /** Both kinds of dispute, a fix and a delete, and one of theirs with nothing wrong. */
    val disputes: Pair<List<Transaction>, SharedHistory> by lazy { history(asha, Phone(mapOf("a" to side(asha, disputed)))) }

    /** For the walkthrough's page on connecting: one of yours that Asha disputes, and one of Asha's. */
    val connecting: Pair<List<Transaction>, SharedHistory> by lazy {
        val entries = listOf(
            shared(row("tickets", 900_00, 2 * HOUR, "Movie tickets"), By.Me, dispute = Dispute.Entry),
            shared(row("dinner", -450_00, 3 * HOUR, "Dinner"), By.Them)
        )
        history(asha, Phone(mapOf("a" to side(asha, entries))))
    }

    /** What isn't a dispute: not gone yet, recorded twice, only here, and what is said above it all. */
    val others: Pair<List<Transaction>, SharedHistory> by lazy {
        val lunch = row("lunch", 180_00, HOUR, "Lunch")
        val put = Op.Change("c1", What.Add, 0, listOf(Line.Put(lunch.uid, lunch.amountMinor, lunch.timestamp, lunch.note)))
        val side = side(
            asha,
            entries = listOf(
                shared(row("mine", -500_00, 6 * HOUR, "Electricity"), By.Me),
                shared(row("theirs", -500_00, 4 * HOUR, "Light bill"), By.Them),
                shared(row("old", 640_00, 25 * HOUR, "Birthday cake"), By.Nobody)
            ),
            alone = listOf(lunch, row("kept", -40_00, 31 * DAY, "")),
            compared = Compared(matched = 12, theirs = 3, mine = 1),
            outbox = listOf(Outgoing("e1", put, Own(rows = mapOf(lunch.uid to lunch)))),
            undone = listOf(Undone("u1", What.Edit, "old", now))
        )
        history(asha, Phone(mapOf("a" to side)))
    }

    /** Asha's debt to this person moved to Bilal, and Bilal says no. */
    val move: Pair<List<Transaction>, SharedHistory> by lazy {
        val from = row("from", -300_00, 2 * HOUR, "Moved to Bilal", moveId = "m")
        val to = from.copy(uid = "to", amountMinor = 300_00, note = "Moved from Asha")
        history(asha, Phone(mapOf(
            "a" to side(asha, listOf(shared(from, By.Me, held = false), shared(row("dinner", 640_00, 26 * HOUR, "Dinner"), By.Nobody))),
            "b" to side(Fixtures.bilal, listOf(shared(to, By.Me, dispute = Dispute.Entry, held = false)))
        )))
    }

    /** The same disputes once the connection is gone, which each settles alone. */
    val ended: Pair<List<Transaction>, SharedHistory> by lazy { over(Stage.PeerLeft) }

    /** This person has a new phone, and the connection stayed on the one before. */
    val cut: Pair<List<Transaction>, SharedHistory> by lazy { over(Stage.Cut) }

    private fun over(stage: Stage) = history(asha, Phone(mapOf("a" to side(asha, disputed.filter { it.open }, stage = stage))))
}
