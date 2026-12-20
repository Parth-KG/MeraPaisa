package com.kg.merapaisa.ui.gallery

import com.kg.merapaisa.data.OPENING_UID_PREFIX
import com.kg.merapaisa.data.BackupSnapshot
import com.kg.merapaisa.data.CurrencySides
import com.kg.merapaisa.data.CurrencyTotal
import com.kg.merapaisa.data.Expense
import com.kg.merapaisa.data.Group
import com.kg.merapaisa.data.GroupSummary
import com.kg.merapaisa.data.ImportOutcome
import com.kg.merapaisa.data.MemberBalance
import com.kg.merapaisa.data.Person
import com.kg.merapaisa.data.PersonWithBalance
import com.kg.merapaisa.data.ReconcileItem
import com.kg.merapaisa.data.ReconcilePlan
import com.kg.merapaisa.data.RestoreCounts
import com.kg.merapaisa.data.RestoreMode
import com.kg.merapaisa.data.RestorePlan
import com.kg.merapaisa.data.SharePayload
import com.kg.merapaisa.data.ShareScope
import com.kg.merapaisa.data.SharedEntry
import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.data.Transfer
import com.kg.merapaisa.sync.rules.Refusal
import com.kg.merapaisa.sync.rules.Row
import com.kg.merapaisa.ui.BackupFlowState
import com.kg.merapaisa.ui.ImportFlowState
import com.kg.merapaisa.ui.MoveDebtFlowState
import com.kg.merapaisa.ui.RestoreSource
import com.kg.merapaisa.ui.ShareFlowState
import com.kg.merapaisa.ui.UpdateFlowState
import com.kg.merapaisa.ui.backup.restoreDoneMessage
import com.kg.merapaisa.ui.connect.ConnectedPeople
import com.kg.merapaisa.ui.connect.ConnectedPerson
import com.kg.merapaisa.ui.connect.FirstConnectionState
import com.kg.merapaisa.ui.connect.Nameless
import com.kg.merapaisa.ui.connect.OfferLine

/**
 * Fake data for previews and the screenshot gallery.
 *
 * Chosen to stress the layout rather than flatter it. A gallery built from "Asha owes 100" proves
 * only that the happy path fits: it is the twelve lakh figure, the sixty character note and the
 * three currencies sitting in one column that show whether the design actually holds.
 *
 * The app itself uses only Asha, Bilal and the group's name, for the walkthrough's sample ledger
 * (`ui/walkthrough/WalkthroughSamples.kt`). R8 keeps those and drops the rest from the release
 * build, because no other release code path reaches it.
 */
object Fixtures {

    /** A link as long as real ones are, which decides how dense its QR is. */
    /** A connection that has been there for a while. */
    val connection = com.kg.merapaisa.ui.connect.ConnectStep.Connected(
        matched = 14, steady = true, onlyHere = 2, disputed = 1, heardAt = System.currentTimeMillis() - 26 * 60 * 60_000L
    )

    val pairLink = com.kg.merapaisa.sync.pairing.PairLink(
        inviteId = "AAECAwQFBgcICQoLDA0ODw", secret = "QEFCQ0RFRkdISUpLTE1OT1BRUlNUVVZXWFlaW1xdXl8",
        signingKey = "gIGCg4SFhoeIiYqLjI2Oj5CRkpOUlZaXmJmam5ydnp8", agreementKey = "wMHCw8TFxsfIycrLzM3Oz9DR0tPU1dbX2Nna29zd3t8",
        name = "Bilal", currency = "INR", expiresAt = 1_800_000_000_000
    )

    // -- people ----------------------------------------------------------------------------

    /** Owed to you, four figures: the ordinary case. */
    val asha = personWith(1, "Asha", "INR", 1_200_00)

    /** You owe them, small: the other direction, and a short amount beside long ones. */
    val bilal = personWith(2, "Bilal", "INR", -40_00)

    /** The width test: a long name and a lakh-grouped amount with paise, in one row. */
    val chaitanya = personWith(3, "Chaitanya Venkataraman", "INR", 12_34_567_50)

    /** A second currency, so a column has to align a wider symbol. */
    val dollarPerson = personWith(4, "Diego Hernández", "USD", 1_050_25)

    /** No decimals at all, so the decimal slot in a column has to stay empty rather than collapse. */
    val yenPerson = personWith(5, "Emi Nakamura", "JPY", -12_000_00)

    /** Exactly zero: no sign, and the word "even". */
    val evenPerson = personWith(6, "Farid Ahmed", "INR", 0)

    /**
     * Squared with Settle up, so at zero and on Even. The stored flag is set, as Settle up still
     * sets it, and must make no difference to how the row looks.
     */
    val settledUpPerson = personWith(7, "Gita Rao", "INR", 0)

    /** The shortest possible name, which tends to break rows built around a wide avatar. */
    val shortName = personWith(8, "Jo", "INR", 75_50)

    /** The set every row and column layout has to survive. */
    val mixedPeople = listOf(asha, bilal, chaitanya, dollarPerson, yenPerson, evenPerson, shortName)

    /** Whole amounts only, so the amount column has no paise to line up with. */
    val wholePeople = listOf(
        asha,
        bilal,
        personWith(3, "Chaitanya Venkataraman", "INR", 12_34_567_00),
        yenPerson,
        evenPerson
    )

    /** Long enough to scroll, with the awkward cases kept at the top where they are visible. */
    val manyPeople: List<PersonWithBalance> = mixedPeople + (9..27).map { i ->
        personWith(i.toLong(), "Person $i", if (i % 5 == 0) "USD" else "INR", (i * 337_00L) - 3_000_00)
    }

    /** One line per currency, never summed together. */
    val totals = listOf(
        CurrencyTotal("INR", 13_36_727_50),
        CurrencyTotal("USD", 1_050_25),
        CurrencyTotal("JPY", -12_000_00)
    )

    val totalsSingle = listOf(CurrencyTotal("INR", 1_200_00))
    val totalsEven = listOf<CurrencyTotal>()

    /** The same ledgers seen from both sides, each netting to the totals above. */
    val sides = listOf(
        CurrencySides("INR", 13_36_767_50, -40_00),
        CurrencySides("JPY", 0, -12_000_00),
        CurrencySides("USD", 1_050_25, 0)
    )
    val sidesSingle = listOf(CurrencySides("INR", 1_500_00, -300_00))

    /** Sixty characters: the note length a row has to truncate gracefully. */
    const val LONG_NOTE = "Dinner at the place near the station, split four ways ok?"

    // -- groups ----------------------------------------------------------------------------

    val groupMembers = listOf(
        Person(id = 1, name = "Asha", currency = "INR"),
        Person(id = 2, name = "Bilal", currency = "INR"),
        Person(id = 3, name = "Chaitanya Venkataraman", currency = "INR"),
        Person(id = 4, name = "Farid", currency = "INR"),
        Person(id = 5, name = "Gita", currency = "INR"),
        Person(id = 6, name = "Jo", currency = "INR")
    )

    /** Deliberately unequal, so the settle-up plan has something real to reduce. */
    val groupExpenses = listOf(
        Expense(id = 1, groupId = 1, description = "Hotel, two nights", amountMinor = 24_000_00, paidByPersonId = 1),
        Expense(id = 2, groupId = 1, description = "Cab from the airport", amountMinor = 2_450_00, paidByPersonId = 2),
        Expense(id = 3, groupId = 1, description = "Dinner", amountMinor = 6_780_50, paidByPersonId = 3),
        Expense(id = 4, groupId = 1, description = "Boat", amountMinor = 3_000_00, paidByPersonId = 1),
        Expense(id = 5, groupId = 1, description = "Breakfast", amountMinor = 940_00, paidByPersonId = 6)
    )

    val groupBalances = listOf(
        MemberBalance(1, 21_838_42),
        MemberBalance(2, -3_711_58),
        MemberBalance(3, 618_92),
        MemberBalance(4, -6_161_58),
        MemberBalance(5, -6_161_58),
        MemberBalance(6, -5_221_58)
    )

    val groupTransfers = listOf(
        Transfer(fromPersonId = 4, toPersonId = 1, amountMinor = 6_161_58),
        Transfer(fromPersonId = 5, toPersonId = 1, amountMinor = 6_161_58),
        Transfer(fromPersonId = 6, toPersonId = 1, amountMinor = 5_221_58),
        Transfer(fromPersonId = 2, toPersonId = 1, amountMinor = 3_711_58)
    )

    val group = Group(id = 1, name = "Goa, October", currency = "INR", createdAt = 1_700_000_000_000)

    val groupSummaries = listOf(
        GroupSummary(group, memberCount = 6, yourBalanceMinor = 21_838_42),
        GroupSummary(
            Group(id = 2, name = "Flat 3B", currency = "INR", createdAt = 1_700_000_000_000),
            memberCount = 3,
            yourBalanceMinor = -1_240_00
        ),
        GroupSummary(
            Group(id = 3, name = "Tokyo", currency = "JPY", createdAt = 1_700_000_000_000),
            memberCount = 4,
            yourBalanceMinor = 0
        )
    )

    // -- what's new -----------------------------------------------------------------------

    /**
     * Three releases skipped at once, the newest with three lines, so the sheet has to choose four
     * and the longest line has to wrap at double type. Made up: no such versions exist yet.
     */
    val skippedReleases = listOf(
        com.kg.merapaisa.ui.whatsnew.ReleaseLines(
            25, "3.8.0",
            listOf(
                "Settings has a new row, How Mera Paisa works: a short tour of the app, with arrows " +
                    "on its real screens.",
                "After an update, this sheet says what's changed, once."
            )
        ),
        com.kg.merapaisa.ui.whatsnew.ReleaseLines(26, "3.9.0", emptyList()),
        com.kg.merapaisa.ui.whatsnew.ReleaseLines(
            27, "3.10.0",
            listOf(
                "A person's history can be searched by note, so an old dinner is easy to find again.",
                "Groups show what each member spent in all.",
                "Reminders can go at a time you pick."
            )
        )
    )

    // -- history ---------------------------------------------------------------------------

    private const val HOUR = 60 * 60 * 1000L
    private const val DAY = 24 * HOUR

    /**
     * Asha's entries, newest first, reaching back far enough for every kind of day heading: today,
     * yesterday, a date this year and one from last year. A long note, an entry with no note (which
     * says its direction in words instead), paise, and a lakh figure for the column to hold.
     *
     * Relative to now, because the headings are. A fixed date would read "12 March 2024" forever
     * and never show what today looks like.
     */
    val ashaHistory: List<Transaction>
        get() {
            val now = System.currentTimeMillis()
            return listOf(
                Transaction(id = 1, personId = 1, amountMinor = 1_200_50, timestamp = now - HOUR, note = LONG_NOTE),
                Transaction(id = 2, personId = 1, amountMinor = -340_00, timestamp = now - 2 * HOUR),
                // Paid by UPI, recorded from Show QR: one with no note, one with its own.
                Transaction(id = 6, personId = 1, amountMinor = -250_00, timestamp = now - 3 * HOUR, paidByUpi = true),
                Transaction(id = 7, personId = 1, amountMinor = -100_00, timestamp = now - 5 * HOUR, note = "Chai", paidByUpi = true),
                Transaction(id = 3, personId = 1, amountMinor = 500_00, timestamp = now - DAY, note = "Cab to the airport"),
                Transaction(id = 4, personId = 1, amountMinor = -2_000_00, timestamp = now - 12 * DAY, note = "Paid back"),
                Transaction(id = 5, personId = 1, amountMinor = 12_34_567_50, timestamp = now - 400 * DAY, note = "Deposit for the flat")
            )
        }

    // -- the first connection --------------------------------------------------------------

    private fun line(id: String, amountMinor: Long, ago: Long, note: String, hereMinor: Long? = null) =
        OfferLine(id, Row(uid = id, amountMinor = amountMinor, timestamp = System.currentTimeMillis() - ago, note = note), hereMinor)

    /** Three to answer: an ordinary one, one with no note, and the same entry with two amounts. */
    val firstConnection: FirstConnectionState
        get() = FirstConnectionState(
            personId = 1, name = "Asha", currency = "INR", matched = 12,
            theirs = listOf(
                line("a", 450_00, 3 * DAY, "Dinner at the new place near the station"),
                line("b", -250_00, 9 * DAY, ""),
                line("c", 300_00, 20 * DAY, "Cab to the airport", hereMinor = 250_00)
            ),
            yours = listOf(line("d", 80_00, 2 * DAY, "Chai").row, line("e", -1_200_50, 30 * DAY, "Paid back").row),
            balanceMinor = 1_200_00, balanceAfterMinor = 1_450_00
        )

    val firstConnectionAgreeing: FirstConnectionState
        get() = FirstConnectionState(
            personId = 1, name = "Asha", currency = "INR", matched = 0,
            theirs = listOf(line("a", 700_00, 3 * DAY, "Everything till now")),
            yours = listOf(line("d", 400_00, 4 * DAY, "Dinner").row, line("e", 300_00, 6 * DAY, "Cab").row),
            balanceMinor = 700_00, balanceAfterMinor = 1_400_00
        )

    // -- moves -----------------------------------------------------------------------------

    /**
     * A ledger of moves, oldest first. Asha's went to the longest name, who has moved debts on since,
     * and to Diego in dollars; Bilal's was taken back; Jo's lost its other half. Their ids are what the
     * cases below look entries up by.
     */
    val moves: List<Transaction> by lazy {
        val now = System.currentTimeMillis()
        fun entry(id: Int, person: Long, amount: Long, hoursAgo: Int, note: String, move: String = "", uid: String = "g$id") =
            Transaction(id = id, personId = person, amountMinor = amount, timestamp = now - hoursAgo * HOUR, note = note, uid = uid, moveId = move)
        listOf(
            entry(40, 1, 12_34_567_50, 200, "Deposit for the flat"),
            entry(41, 1, -1_00_000_00, 60, "Moved to Chaitanya Venkataraman", "m1", "m1"),
            entry(42, 3, 1_00_000_00, 60, "Moved from Asha", "m1"),
            entry(43, 1, -850_00, 50, "Moved to Diego Hernández, ₹850 as $9.21 at the day's rate", "m2", "m2"),
            entry(44, 4, 9_21, 50, "Moved from Asha, ₹850 as $9.21 at the day's rate", "m2"),
            entry(45, 3, -500_00, 40, "Moved to Jo", "m3", "m3"),
            entry(46, 8, 500_00, 40, "Moved from Chaitanya Venkataraman", "m3"),
            entry(47, 1, 340_00, 30, "Cab to the airport"),
            entry(48, 1, -100_00, 26, "Moved to Bilal", "m4", "m4"),
            entry(49, 2, 100_00, 26, "Moved from Asha", "m4"),
            entry(50, 1, 100_00, 4, "Move to Bilal taken back", "m4"),
            entry(51, 2, -100_00, 4, "Move from Asha taken back", "m4"),
            entry(52, 8, -75_00, 3, "Moved to Gita Rao", "m5", "m5")
        )
    }

    /** One person's side of [moves], newest first as their history lists it. */
    fun movesOf(person: PersonWithBalance): List<Transaction> =
        moves.filter { it.personId == person.id }.sortedByDescending { it.timestamp }

    // -- backup ----------------------------------------------------------------------------

    val backupMenu = BackupFlowState.Menu(
        folderName = "Documents",
        lastRun = 1_727_500_000_000,
        lastResult = "Saved a backup. 1 older backup removed."
    )

    /**
     * Replacing from a CSV export: the case with the sharpest edge, where every group is deleted
     * and none comes back, so the warning line has to show.
     */
    val backupReview: BackupFlowState.Reviewing
        get() {
            val incoming = BackupSnapshot(
                persons = mixedPeople.map { it.person },
                transactions = List(38) { i ->
                    Transaction(
                        id = i + 1,
                        personId = (i % 7 + 1).toLong(),
                        amountMinor = i * 137_00L - 900_00,
                        timestamp = 1_700_000_000_000 + i * DAY
                    )
                },
                groups = emptyList(),
                groupMembers = emptyList(),
                expenses = emptyList(),
                expenseShares = emptyList(),
                appliedPayloads = emptyList()
            )
            return BackupFlowState.Reviewing(
                source = RestoreSource.Csv,
                incoming = incoming,
                exportedAt = null,
                appVersion = null,
                mode = RestoreMode.Replace,
                plan = RestorePlan(
                    mode = RestoreMode.Replace,
                    persons = incoming.persons,
                    transactions = incoming.transactions,
                    groups = emptyList(),
                    groupMembers = emptyList(),
                    expenses = emptyList(),
                    expenseShares = emptyList(),
                    appliedPayloads = emptyList(),
                    deletes = RestoreCounts(people = 9, transactions = 61, groups = 3, expenses = 14),
                    alreadyPresent = RestoreCounts()
                )
            )
        }

    /** Adding what is missing from a full backup, where two people already here get their photos. */
    val backupReviewMerge: BackupFlowState.Reviewing
        get() {
            val replace = backupReview
            return replace.copy(
                source = RestoreSource.Json,
                exportedAt = 1_700_000_000_000 + 40 * DAY,
                appVersion = "3.4.0",
                mode = RestoreMode.Merge,
                plan = replace.plan.copy(
                    mode = RestoreMode.Merge,
                    persons = replace.plan.persons.take(2),
                    transactions = replace.plan.transactions.take(5),
                    photosForPeopleAlreadyHere = 2,
                    secondPeople = listOf("Chaitanya Venkataraman"),
                    deletes = RestoreCounts(),
                    alreadyPresent = RestoreCounts(people = 5, transactions = 33)
                )
            )
        }

    /** Replacing the ledger of a phone that is connected with two people, and what it says once that is done. */
    val backupReviewConnected: BackupFlowState.Reviewing
        get() = backupReviewMerge.let {
            it.copy(mode = RestoreMode.Replace, plan = it.plan.copy(mode = RestoreMode.Replace, photosForPeopleAlreadyHere = 0, secondPeople = emptyList()), connected = connected)
        }
    val backupReviewMergeConnected get() = backupReviewMerge.copy(connected = connected)
    val backupDoneConnected: BackupFlowState.Done
        get() = restoreDoneMessage(backupReviewConnected.plan, asked = listOf("Asha"), alone = listOf("Bilal")).let { (title, detail) -> BackupFlowState.Done(title, detail) }
    private val connected = mapOf(asha.id to "Asha", bilal.id to "Bilal")

    /** Two people connected, one of them with something to settle, and a connection a restored backup has nobody for. */
    val connections = ConnectedPeople(
        people = listOf(
            ConnectedPerson(asha, "14 entries on both phones, last heard from at 6:40 pm"),
            ConnectedPerson(chaitanya, "128 entries on both phones, 2 disputed, 1 to go through, last heard from at 11:05 am on 12 Nov")
        ),
        nameless = listOf(Nameless("c", "Bilal", "INR"))
    )

    val backupDone = BackupFlowState.Done(
        "Ledger restored",
        "Your ledger now matches the file exactly. Added 7 people, 38 entries."
    )

    // -- update links ----------------------------------------------------------------------

    /**
     * A full send from Asha compared against what this phone holds: one of every kind of
     * difference, so the whole comparison is on screen at once. The new entry starts ticked; the
     * edit and the deletion do not, because nothing about a link proves who sent it.
     */
    val importConfirming: ImportFlowState.Confirming
        get() {
            val t = 1_727_000_000_000
            val payload = SharePayload(
                payloadId = "gallery",
                senderName = "Asha",
                currency = "INR",
                entries = listOf(
                    SharedEntry(t + 5 * DAY, -500_00, "Cab to the airport", "n1"),
                    SharedEntry(t + 4 * DAY, -1_250_00, LONG_NOTE, "e1"),
                    SharedEntry(t + 2 * DAY, 300_00, "Chai and samosas", "u1"),
                    SharedEntry(t + DAY, -2_000_00, "Tickets", "u2")
                ),
                scope = ShareScope.Full,
                formatVersion = 2
            )
            val plan = ReconcilePlan(
                items = listOf(
                    ReconcileItem.New("n1", t + 5 * DAY, 500_00, "Cab to the airport"),
                    ReconcileItem.Edited(
                        uid = "e1", timestamp = t + 4 * DAY, localId = 12,
                        localAmountMinor = 1_200_00, localNote = LONG_NOTE,
                        theirAmountMinor = 1_250_00, theirNote = LONG_NOTE,
                        theirTimestamp = t + 4 * DAY
                    ),
                    ReconcileItem.DeletedBySender("d1", t + 3 * DAY, localId = 11, amountMinor = -340_00, note = "Coffee"),
                    ReconcileItem.Unchanged("u1", t + 2 * DAY, -300_00, "Chai and samosas"),
                    ReconcileItem.Unchanged("u2", t + DAY, 2_000_00, "Tickets"),
                    ReconcileItem.OnlyYours("y1", t, localId = 9, amountMinor = 75_50, note = "Auto")
                ),
                scope = ShareScope.Full,
                comparable = true
            )
            return ImportFlowState.Confirming(
                payload = payload,
                targetPersonId = asha.id,
                plan = plan,
                selected = setOf("n1")
            )
        }

    /**
     * The entries an import holds back: their opening balance after they cleared, one deleted
     * here that they still have, and one dated before a clear with no record of its uid. All
     * three start unticked; only the ordinary new entry is ticked.
     */
    val importHeldBack: ImportFlowState.Confirming
        get() {
            val t = 1_727_000_000_000
            val payload = SharePayload(
                payloadId = "gallery-held",
                senderName = "Asha",
                currency = "INR",
                entries = listOf(
                    SharedEntry(t + 6 * DAY, -900_00, "Opening balance", OPENING_UID_PREFIX + "a"),
                    SharedEntry(t + 5 * DAY, -500_00, "Cab to the airport", "n1"),
                    SharedEntry(t + 2 * DAY, 120_00, "Typo, 1200 meant", "del1"),
                    SharedEntry(t, -80_00, "Parking", "old1")
                ),
                scope = ShareScope.Full,
                formatVersion = 2
            )
            val plan = ReconcilePlan(
                items = listOf(
                    ReconcileItem.New(OPENING_UID_PREFIX + "a", t + 6 * DAY, 900_00, "Opening balance", theirOpening = true),
                    ReconcileItem.New("n1", t + 5 * DAY, 500_00, "Cab to the airport"),
                    ReconcileItem.New("del1", t + 2 * DAY, -120_00, "Typo, 1200 meant", deletedHere = true),
                    ReconcileItem.New("old1", t, 80_00, "Parking", predatesClear = true)
                ),
                scope = ShareScope.Full,
                comparable = true
            )
            return ImportFlowState.Confirming(
                payload = payload,
                targetPersonId = asha.id,
                plan = plan,
                selected = plan.defaultSelection
            )
        }

    /** The same link from someone connected, whose entries come by themselves. */
    val importFromConnected get() = importConfirming.copy(targetPersonId = null, plan = null, selected = emptySet(), tied = mapOf(asha.id to Refusal.NotWhileConnected, bilal.id to Refusal.Disputed))

    val importDone = ImportFlowState.Done(
        ImportOutcome.Reconciled(added = 1, updated = 1, removed = 0, netMinor = 1_250_00),
        personName = "Asha"
    )

    val shareState = ShareFlowState(
        personId = asha.id,
        personName = "Asha",
        currency = "INR",
        senderName = "",
        entryCount = 14,
        netMinor = 1_200_00
    )

    // -- updates ---------------------------------------------------------------------------

    /** Long enough notes that the screen has to scroll them, which the old dialog could not. */
    val updateAvailable = UpdateFlowState.Available(
        version = "2.6.0",
        downloadUrl = "https://github.com/Parth-KG/MeraPaisa/releases/download/v2.6.0/app-release.apk",
        sizeBytes = 7_812_000,
        notes = "Every screen has been redrawn. Amounts are set in Anek Latin, lakh figures are " +
            "grouped the Indian way, and every theme has colours of its own.\n\n" +
            "Deleting a group now asks first, and says what goes with it.\n\n" +
            "Settle up offers the payments the group is set to, instead of always the fewest.\n\n" +
            "Settings, backup, update links and this screen are full screens now, with their " +
            "actions at the foot.\n\nThe APK's SHA-256 is in the release notes on GitHub."
    )

    // -- moving a debt ---------------------------------------------------------------------

    val moveDebt = MoveDebtFlowState(
        fromPersonId = chaitanya.id,
        fromName = chaitanya.name,
        currency = "INR",
        availableMinor = chaitanya.balanceMinor,
        amount = "2500",
        toPersonId = asha.id,
        toCurrency = "INR"
    )

    /** More than the debt, so it turns: Asha owes you ₹1,200 and paid Chaitanya ₹1,50,000. */
    val moveDebtFlip = MoveDebtFlowState(
        fromPersonId = asha.id,
        fromName = asha.name,
        currency = "INR",
        availableMinor = asha.balanceMinor,
        amount = "150000",
        toPersonId = chaitanya.id,
        toCurrency = "INR"
    )

    /** Onto somebody kept in dollars, at a made-up rate. */
    val moveDebtDollars = moveDebt.copy(
        toPersonId = dollarPerson.id, toCurrency = "USD", rates = mapOf("USD" to 0.0117)
    )

    /** The same with no rate. */
    val moveDebtNoRate = moveDebtDollars.copy(rates = emptyMap(), noRateFor = "USD")

    /** The mirror: you owe Bilal ₹40 and move part of it onto Asha. */
    val moveWhatYouOwe = MoveDebtFlowState(
        fromPersonId = bilal.id,
        fromName = bilal.name,
        currency = "INR",
        availableMinor = -bilal.balanceMinor,
        youOwe = true,
        amount = "25",
        toPersonId = asha.id,
        toCurrency = "INR"
    )

    /** Both connected, and one of them told less than your own history says. */
    val moveSeenBy = moveDebt.copy(toName = asha.name, note = "Asha covered dinner", says = mapOf(asha.id to "For dinner"))

    /** More than you owe, onto someone who owes you less than that: both turn. */
    val moveWhatYouOweFlip = moveWhatYouOwe.copy(amount = "1500")

    private fun personWith(
        id: Long,
        name: String,
        currency: String,
        balanceMinor: Long
    ) = PersonWithBalance(
        Person(
            id = id,
            name = name,
            pfpValue = com.kg.merapaisa.data.initialsOf(name),
            // A different hue each, walking the picker's palette. Leaving these at the stored
            // default made every avatar in every screenshot the same green, which is faithful to
            // an untouched ledger and useless for judging a palette of eight.
            pfpColor = com.kg.merapaisa.ui.AVATAR_HUES[(id.toInt() - 1).coerceAtLeast(0) % com.kg.merapaisa.ui.AVATAR_HUES.size],
            sortOrder = id.toInt(),
            currency = currency
        ),
        balanceMinor
    )
}
