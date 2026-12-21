package com.kg.merapaisa.sync.rules

import com.kg.merapaisa.sync.wire.HistoryEntry
import com.kg.merapaisa.sync.wire.Kind
import com.kg.merapaisa.sync.wire.Op
import com.kg.merapaisa.sync.wire.Standing
import com.kg.merapaisa.sync.wire.What
import com.kg.merapaisa.sync.wire.isSendable

/*
 * The first connection, and comparing again: both phones say what they have, the inviter's works out
 * which entries are one debt, and each comes to the same thing from that.
 */

/**
 * From this message on, until the two histories are matched, only new entries can be recorded, and they
 * wait. So what each phone sends now is exactly what it has when they are matched.
 */
internal fun Side.startMatching(seq: Long, out: Out, around: Surroundings): Side {
    val here = cut(around)
    val side = here.copy(
        stage = Stage.Matching,
        start = seq,
        ownHistory = null,
        peerHistory = emptyMap(),
        tallies = emptyList(),
        wantsCompare = false,
        comparedAt = around.now,
        // What wasn't sent yet is in what is being compared. A request to compare is this one.
        outbox = here.outbox.filter { it.number > 0 || it.op is Op.Leave }
    )
    if (leaving) return side
    val own = side.history(out, around)
    return historyParts(seq, own).fold(side.copy(ownHistory = own)) { s, part -> s.send(part, around) }
}

private fun Side.history(out: Out, around: Surroundings): OwnHistory {
    val entries = agreed.entries.values
    val byRow = entries.filter { it.counting != null }.associateBy { it.localUid }
    val closings = entries.mapNotNull { it.closing?.uid }.toSet()
    // Both phones may use a row's own name for some other entry. It needs one of its own then.
    fun nameOf(row: Row) = byRow[row.uid]?.uid ?: if (row.uid in agreed.entries) around.newUid() else names[row.uid] ?: row.uid
    val counting = rows.values
        // What a Settle up closed here comes to zero only with all of it, so none of it is matched.
        .filter { !isClosed(it.uid) && it.uid !in closings }
        .map { row ->
            val entry = byRow[row.uid]
            val uid = nameOf(row)
            row.uid to HistoryEntry(
                uid, row.amountMinor, row.timestamp,
                // The words the other phone has for a move, where there are some: this person's own may say more.
                note = if (entry?.kind == Kind.Move) entry.version.words else row.note,
                kind = row.kind,
                kept = row.uid in marks,
                made = if (entry == null) row.moveId.isNotEmpty() else entry.maker == By.Me,
                fresh = uid in fresh,
                standing = when {
                    entry == null || entry.now.row != null || entry.now.by != By.Me -> Standing.Counts
                    entry.held == true -> Standing.Back
                    else -> Standing.Deleted
                },
                changed = entry.changed
            )
        }
    val disputed = entries.filter { it.counting == null && it.open }.map { entry ->
        val row = entry.now.row ?: entry.version.row!!
        entry.localUid to HistoryEntry(
            entry.uid, row.amountMinor, row.timestamp,
            note = if (entry.kind == Kind.Move) entry.now.words else row.note,
            kind = entry.kind,
            made = entry.maker == By.Me,
            fresh = entry.uid in fresh,
            // With the delete of it disputed as well, it only waits for the rest of the move.
            standing = if (entry.dispute == Dispute.None || entry.now.row == null) Standing.Held else if (entry.fixed) Standing.Fixed else Standing.Disputed,
            changed = entry.changed
        )
    }
    // Their phone can have what was taken out of the ledger here. An earlier connection left it there, or a link.
    val held = out.rows.values.filter { it.uid in out.held && it.uid !in rows && it.uid !in agreed.entries }.map { row ->
        row.uid to HistoryEntry(names[row.uid] ?: row.uid, row.amountMinor, row.timestamp, row.note, Kind.Move, made = true, standing = Standing.Out)
    }
    // They may have missed that this one was deleted, or be saying just now that it shouldn't have been.
    val gone = entries.filter { (it.hub || it.kind != Kind.Move) && it.now.row == null && it.counting == null && !it.final && it.uid !in fresh && it.localUid !in rows }
        .map { entry ->
            val row = entry.version.row!!
            entry.localUid to HistoryEntry(entry.uid, row.amountMinor, row.timestamp, entry.version.words, entry.kind, made = entry.maker == By.Me, standing = Standing.Gone)
        }
    // A CSV or an old backup can hold one that no message may carry. It stays on this phone.
    val all = (counting + disputed + held + gone).filter { (_, it) -> isSendable(it.amountMinor, it.timestamp, it.note, it.uid) }
        .sortedWith(compareBy({ it.second.timestamp }, { it.first }))
    val told = all.map { it.second.uid }.toSet()
    return OwnHistory(all.map { it.second }, all.map { it.first }, gone = (fresh - told).sorted(), cleared = cleared.sorted())
}

private val Shared?.changed: Long get() = this?.now?.seq?.takeIf { it != UNNUMBERED } ?: 0

internal fun Side.hearHistory(op: Op.History): Side {
    val before = peerHistory.values.firstOrNull()
    if (before != null && before.of != op.of) return this
    return copy(peerHistory = peerHistory + (op.part to op))
}

private val Side.peerHistoryIsWhole: Boolean
    get() = peerHistory.isNotEmpty() && peerHistory.size == peerHistory.values.first().of

private fun Side.peerEntries(): List<HistoryEntry> = peerHistory.toSortedMap().values.flatMap { it.entries }
private fun Side.peerGone(): Set<String> = peerHistory.values.flatMap { it.gone }.toSet()
private fun Side.peerCleared(): Set<String> = peerHistory.values.flatMap { it.cleared }.toSet()

/** Run after every message: the inviter's phone matches the histories once it has both. */
internal fun Side.matchIfReady(around: Surroundings): Side {
    val own = ownHistory ?: return this
    if (!inviter || stage != Stage.Matching || !peerHistoryIsWhole || leaving) return this
    if (outbox.any { (it.op as? Op.Pairs)?.start == start }) return this
    return send(
        matchHistories(
            start, own.entries, peerEntries(),
            clearedByInviter = own.cleared.toSet(), clearedByJoiner = peerCleared(),
            goneByInviter = own.gone.toSet(), goneByJoiner = peerGone()
        ),
        around
    )
}

/**
 * Both phones have both histories here, and the inviter's word on how they go together. [out] is what has
 * been taken out of the ledger since they were sent, for a move that someone else in it disputes.
 */
internal fun Side.match(pairs: Op.Pairs, seq: Long, out: Out, around: Surroundings): Side {
    val own = ownHistory ?: return this
    val theirs = peerEntries()
    val paired = pairs.same.map { (a, b) -> if (inviter) a to b else b to a }
    val ownKeeps = (if (inviter) pairs.inviterKeeps else pairs.joinerKeeps).toSet()
    val theirKeeps = (if (inviter) pairs.joinerKeeps else pairs.inviterKeeps).toSet()
    val sound = peerHistoryIsWhole &&
        paired.map { it.first }.toSet().size == paired.size && paired.map { it.second }.toSet().size == paired.size &&
        paired.all { (i, j) -> i in own.entries.indices && j in theirs.indices } &&
        paired.all { (i, j) -> own.entries[i].amountMinor == theirs[j].amountMinor || own.entries[i].uid == theirs[j].uid }
    if (!sound) return copy(wantsCompare = true)

    val known = agreed.entries.values.associateBy { it.localUid }
    // From here on both know each entry by its name in these histories, whatever they called it before.
    val named = copy(names = own.entries.indices.filter { own.entries[it].uid != own.localUids[it] }.associate { own.localUids[it] to own.entries[it].uid })
    val shared = LinkedHashMap<String, Shared>()
    val lost = ArrayList<Pair<What, String>>()

    // Any of it can have been taken out of the ledger since, for a move that someone else in it disputes.
    fun ownRow(i: Int): Row = own.localUids[i].let { uid -> rows[uid] ?: out.rows[uid] ?: known[uid]?.version?.row ?: own.entries[i].row(uid).copy(fromPeer = false) }
    fun add(entry: Shared) {
        val before = known[entry.localUid]
        shared[entry.uid] = if (before == null) entry.copy(turn = if (entry.maker == By.Me) entry.now.row!!.turn() else "")
        else entry.copy(turn = before.turn, closing = before.closing, closes = before.closes, payment = before.payment)
    }

    for ((i, j) in paired) {
        val mine = own.entries[i]
        val other = theirs[j]
        val word = agree(mine, other)
        val row = ownRow(i)
        val before = known[own.localUids[i]]
        // Each keeps its own words, unless the other has changed theirs since.
        val changed = other.fresh && before != null && before.maker != By.Nobody
        val kept = row.copy(
            amountMinor = if (word.mineStands) row.amountMinor else other.amountMinor,
            timestamp = if (changed && !mine.fresh) other.timestamp else row.timestamp,
            note = if (other.fresh && before != null && other.note != before.version.words) other.note else row.note,
            kind = if (other.kind == Kind.Move) Kind.Move else mine.kind
        )
        if (!word.mineStands && mine.fresh) lost += What.Edit to mine.uid
        // The other one missed that it was changed, or nothing could tell it yet. It is a change like any other, so it can be
        // disputed, and then the other amount counts.
        val instead = if (word.two) Version(word.by().other, seq, kept.copy(amountMinor = if (word.mineStands) other.amountMinor else row.amountMinor), other.note) else null
        if (mine.fresh && mine.standing.disputed && word.back) lost += What.Dispute to mine.uid
        add(Shared(
            // Between them it goes by the inviter's uid.
            uid = if (inviter) mine.uid else other.uid,
            localUid = row.uid, kind = kept.kind, maker = word.maker,
            now = Version(word.by(), seq, kept, if (kept.kind == Kind.Move && word.maker == By.Me) mine.note else other.note), before = instead,
            dispute = word.dispute, fixed = word.fixed, held = word.held
        ).deletedIf(word.back))
    }

    val goneHere = own.gone.toSet()
    val goneThere = peerGone()
    val deletedHere = own.entries.deleted()
    val deletedThere = theirs.deleted()
    val ownAlone = own.entries.indices - paired.map { it.first }.toSet()
    // This person had deleted some, and the only one who said that they should count has let go of them.
    val deleted = ownAlone.filter { own.entries[it].goneBy(goneThere, deletedThere) || (own.entries[it].standing == Standing.Deleted && it !in ownKeeps) }
    lost += deleted.map { own.entries[it] }.filter { it.fresh && it.standing != Standing.Deleted }.map { What.Edit to it.uid }
    val ownLeft = ownAlone - deleted.toSet()
    val theirsLeft = theirs.indices.filter { !theirs[it].goneBy(goneHere, deletedHere) } - paired.map { it.second }.toSet()

    // What only one of them had counts for both from here on. But where their balances are the same as it is, these
    // are the same debts written down differently, and then each phone keeps its own.
    val same = ownLeft.sumIf { own.entries[it] } == theirsLeft.sumIf { theirs[it] }
    val ownStays = ownLeft.filter { own.entries[it].alone && (same || it in ownKeeps) }.toSet()
    val theirsStays = theirsLeft.filter { theirs[it].alone && (same || it in theirKeeps) }.toSet()
    (ownLeft - ownStays).forEach { i ->
        own.entries[i].single(By.Me)?.let { word ->
            add(Shared(own.entries[i].uid, own.localUids[i], own.entries[i].kind, word.maker, Version(word.maker, seq, ownRow(i), own.entries[i].note),
                dispute = word.dispute, fixed = word.fixed, held = word.held).deletedIf(word.back))
        }
    }
    (theirsLeft - theirsStays).forEach { j ->
        val entry = theirs[j]
        entry.single(By.Them)?.let { word ->
            val uid = if (entry.uid in rows || entry.uid in named.names || entry.uid in known || entry.uid in everClosed) around.newUid() else entry.uid
            // This phone made the move and took its own half out, and they dispute what they have of it.
            val row = out.rows[uid]?.takeIf { word.maker == By.Me && it.amountMinor == entry.amountMinor } ?: entry.row(uid)
            add(Shared(entry.uid, uid, entry.kind, word.maker, Version(word.maker, seq, row, entry.note),
                dispute = word.dispute, fixed = word.fixed, held = word.held).deletedIf(word.back))
        }
    }

    val localUids = shared.values.map { it.localUid }.toSet()
    val clearedThere = peerCleared()
    val standsForTheirs = theirsLeft.any { theirs[it].uid in cleared }
    fun countedThere(it: HistoryEntry) = it.uid in clearedThere || it.kind == Kind.Opening && standsForTheirs
    val keptHere = ownStays.filter { own.localUids[it] !in marks && own.localUids[it] in rows }
        .associate { own.localUids[it] to if (countedThere(own.entries[it])) Mark.CountedThere else Mark.Kept }
    // A Settle up that isn't shared any more leaves what it had closed closed.
    val left = known.values.filter { it.localUid !in localUids }
    val closed = left.filter { it.counting != null }.flatMap { it.closes.keys + listOfNotNull(it.closing?.uid) }
    // These are in the ledger because of what is shared, so they follow from it again below.
    val goes = localUids + known.values.filter { it.localUid in localUids }.mapNotNull { it.closing?.uid } +
        pending.flatMap { it.own.rows.values }.map { it.uid } + deleted.map { own.localUids[it] }
    val next = copy(
        stage = Stage.Active,
        agreed = Agreed(shared),
        marks = marks - localUids + keptHere + closed.associateWith { Mark.Closed },
        names = named.names - localUids,
        fresh = emptySet(),
        ownHistory = null,
        peerHistory = emptyMap(),
        // Whatever was missed before this has just been made good.
        wantsCompare = false
    )
    val matched = next.opened().let { it.copy(rows = rows - goes.toSet() + it.shown.rows) }
    // Half of a move that came back during this, or that counts only because of someone else in it. What a file
    // brought meanwhile is left for the comparing it asked for, which comes next and puts it to the other phone.
    val comparesNext = outbox.any { it.op is Op.Compare }
    val late = matched.alone.filter { (uid, row) -> uid !in matched.marks && !matched.isClosed(uid) && (row.moveId.isNotEmpty() || !comparesNext) }.keys
    val marked = matched.marks.filterKeys { it in matched.rows } + late.associateWith { Mark.Kept }
    val did = Compared(
        matched = if (known.isEmpty()) paired.count { (i, j) -> shared[(if (inviter) own.entries[i] else theirs[j]).uid]?.counting != null } else 0,
        theirs = (theirsLeft - theirsStays).count { j -> !theirs[j].fresh && shared[theirs[j].uid]?.let { it.counting != null && it.localUid !in rows } == true },
        mine = (ownLeft - ownStays).count { i -> !own.entries[i].fresh && shared[own.entries[i].uid]?.counting != null },
        keptHere = (ownStays - ownKeeps).size,
        keptThere = (theirsStays - theirKeeps).size,
        gone = deleted.count { own.entries[it].alone && own.localUids[it] in rows }
    )
    return lost.fold(matched.copy(marks = marked, tallies = listOf(matched.tallyAt(seq)), compared = did.takeIf { it != Compared() } ?: compared)) { side, (what, uid) -> side.tell("$channelId.$seq.$uid", what, uid, around) }
}

private fun HistoryEntry.row(uid: String) = Row(uid, amountMinor, timestamp, note, kind, fromPeer = true)

/**
 * The other phone deleted it, or let it go, so it is nothing to this one either. [gone] is from a moment ago. But
 * only whoever made a move can delete it, and what their phone did to it last is the later word. [deleted] is from
 * before that, and anything done to the entry here since comes after it.
 */
internal fun HistoryEntry.goneBy(gone: Set<String>, deleted: Set<String>): Boolean =
    (uid in gone && !(kind == Kind.Move && made && fresh && standing != Standing.Deleted)) || (uid in deleted && alone)

internal fun List<HistoryEntry>.deleted(): Set<String> = filter { it.standing == Standing.Gone }.map { it.uid }.toSet()

/** Where the other phone hasn't got it, only this one counts it, and nothing has been done here to make that otherwise. */
private val HistoryEntry.alone: Boolean get() = !fresh && standing == Standing.Counts

private fun List<Int>.sumIf(entry: (Int) -> HistoryEntry): Long = sumOf { i -> entry(i).let { if (it.alone) it.amountMinor else 0 } }

/** Half of someone else's move, which waits for another person in it. */
private val HistoryEntry.wasTold: Boolean get() = standing == Standing.Held && !made

/** What both phones make of an entry, from what each says of it. [mineStands] is for the amount. */
private class Word(val maker: By, val mineStands: Boolean, val dispute: Dispute, val fixed: Boolean, val held: Boolean?, val two: Boolean = false) {
    /** Whose word the entry is as it stands. Where it had two amounts, that is whoever had this one. */
    fun by(): By = if (two) { if (mineStands) By.Me else By.Them } else maker

    /** It was deleted, and counts for as long as the phone that made the move says so. */
    val back: Boolean get() = held == true
}

private fun Shared.deletedIf(deleted: Boolean): Shared = if (!deleted) this else copy(now = now.copy(row = null), before = now)

private fun Side.agree(mine: HistoryEntry, theirs: HistoryEntry): Word {
    val move = mine.kind == Kind.Move || theirs.kind == Kind.Move
    val disputed = mine.standing.disputed || theirs.standing.disputed
    val maker = when {
        mine.made != theirs.made -> if (mine.made) By.Me else By.Them
        // Whoever disputes something didn't make it.
        mine.standing.disputed != theirs.standing.disputed -> if (mine.standing.disputed) By.Them else By.Me
        // Nor did whoever was only told that it doesn't count, and their phone could never say that it does.
        mine.wasTold != theirs.wasTold -> if (mine.wasTold) By.Them else By.Me
        // Both phones have to think the same of it, so where neither made it, or both, it is the inviter's.
        move || disputed -> if (inviter) By.Me else By.Them
        else -> By.Nobody
    }
    val (maker_, other) = if (maker == By.Them) theirs to mine else mine to theirs
    val put = maker_.amountMinor != other.amountMinor && maker_.fresh
    // They accepted it just before this, and the one who made it hasn't changed it again.
    val accepted = other.fresh && other.standing == Standing.Counts && !put
    val stands = when {
        mine.amountMinor == theirs.amountMinor -> true
        mine.fresh != theirs.fresh -> mine.fresh
        mine.changed != theirs.changed -> mine.changed > theirs.changed
        disputed || move -> maker == By.Me
        else -> inviter
    }
    // A dispute that crosses with the delete of the same thing does nothing, as without a comparing.
    val still = disputed && !accepted && maker_.standing != Standing.Back
    return Word(
        maker, stands,
        dispute = if (still) Dispute.Entry else Dispute.None,
        fixed = still && (put || mine.standing == Standing.Fixed || theirs.standing == Standing.Fixed),
        held = if (move) maker_.standing.held else null,
        two = mine.amountMinor != theirs.amountMinor && !mine.fresh && !theirs.fresh && !disputed && !move
    )
}

/**
 * The same for an entry that only one phone has, the one [by] holds. Null when it was set aside for a move that
 * whoever made it doesn't have any more.
 */
private fun HistoryEntry.single(by: By): Word? = when {
    standing == Standing.Deleted || standing == Standing.Out || standing == Standing.Gone || (standing == Standing.Held && !made) || (standing == Standing.Back && !fresh) -> null
    else -> Word(
        // Nobody disputes their own. Anything else is theirs to put right, so that the other one can dispute it.
        maker = if (standing.disputed && !made) by.other else by,
        mineStands = true,
        dispute = if (standing.disputed) Dispute.Entry else Dispute.None,
        fixed = standing == Standing.Fixed,
        held = standing.held
    )
}

private val Standing.held: Boolean? get() = when (this) { Standing.Held, Standing.Out -> false; Standing.Back -> true; else -> null }

/** How much of a history goes in one message: well inside the limit even if nothing compresses. */
private const val PART_CHARS = 14_000

private fun historyParts(start: Long, own: OwnHistory): List<Op.History> {
    class Part(val entries: MutableList<HistoryEntry> = mutableListOf(), val gone: MutableList<String> = mutableListOf(), val cleared: MutableList<String> = mutableListOf())
    val parts = mutableListOf(Part())
    var size = 0
    fun room(chars: Int): Part {
        if (size + chars > PART_CHARS) {
            parts += Part()
            size = 0
        }
        size += chars
        return parts.last()
    }
    own.entries.forEach { room(it.note.length + it.uid.length + 120).entries += it }
    own.gone.forEach { room(it.length + 4).gone += it }
    own.cleared.forEach { room(it.length + 4).cleared += it }
    return parts.mapIndexed { i, part -> Op.History(start, i + 1, parts.size, part.entries, part.gone, part.cleared) }
}
