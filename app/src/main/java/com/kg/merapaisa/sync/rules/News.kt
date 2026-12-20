package com.kg.merapaisa.sync.rules

import com.kg.merapaisa.sync.wire.Kind
import com.kg.merapaisa.sync.wire.Line
import com.kg.merapaisa.sync.wire.Op
import com.kg.merapaisa.sync.wire.What

/*
 * What somebody else has done here, for a notification to say.
 *
 * It is read off what both phones agree on, before and after the message. So a message that came to nothing says
 * nothing, and neither does what an app does by itself where nothing is any different for the person reading.
 */

enum class Told {
    Added, Changed, Deleted, Settled, Reversed, Moved, TakenBack, PutBack,

    /** Theirs was the same as one of this person's, and is gone. */
    Same,

    // They dispute something this person did.
    Disputed, ChangeDisputed, DeleteDisputed,

    // What became of something this person disputes.
    Fixed, Withdrawn, ChangeWithdrawn, DeleteWithdrawn,

    // What became of something they disputed.
    Accepted, StoppedDisputing,

    // Half of a move, because of someone else in it.
    Held, CountsAgain,

    // The connection.
    Asking, Connected, Compared, Removed, Ended;

    /** Someone says that something here is wrong, which nobody can turn off. */
    val isDispute: Boolean get() = this == Disputed || this == ChangeDisputed || this == DeleteDisputed
    val isAboutConnection: Boolean get() = this >= Asking
}

data class News(
    val personId: Long,
    val what: Told,
    /** What both phones call the entry, or the invite. Empty where it is about the whole connection, or more than one. */
    val uid: String = "",
    /** The message that last did something to the entry. A dispute from a notification is of that version alone. */
    val seq: Long = 0,
    /** The entry as it was, and as it is. */
    val from: Row? = null,
    val to: Row? = null,
    /** How many entries it is about. */
    val count: Int = 1,
    /** What this person's ledger with them came to before, and comes to now. */
    val balanceBefore: Long = 0,
    val balance: Long = 0,
    /** It can be disputed as it is: all of the entry, or only what was last done to it. Null where it can't. */
    val disputes: Dispute? = null,
    val compared: Compared? = null
)

/** What is new on a connection that was [before]. [op] is the message of theirs that did it, if it was one. */
fun newsOf(before: Side, after: Side, op: Op?): News? {
    if (after.personId < 0) return null
    val here = News(after.personId, Told.Added, balanceBefore = before.balanceMinor, balance = after.balanceMinor)
    return when {
        before.ended -> null
        after.stage == Stage.PeerLeft -> here.copy(what = Told.Removed)
        after.stage == Stage.Gone -> here.copy(what = Told.Ended)
        before.stage == Stage.Matching && after.stage == Stage.Active -> when {
            // The first message of a connection is what starts the first comparing.
            before.start == 1L -> here.copy(what = Told.Connected, compared = after.compared)
            after.compared != null && after.compared != before.compared -> here.copy(what = Told.Compared, compared = after.compared)
            else -> null
        }
        // What came of a dispute is looked at in the history first, so there is nothing to dispute from here.
        op is Op.Change -> here.of(op, before.agreed.entries, after)?.let { if (it.what <= Told.Same) it else it.copy(disputes = null) }
        else -> null
    }
}

private fun News.of(op: Op.Change, was: Map<String, Shared>, side: Side): News? {
    val now = side.agreed.entries
    val put = op.lines.firstOrNull { it is Line.Put }?.uid?.takeIf { it !in was }?.let { now[it] }
    if (put != null) return about(put, side, Dispute.Entry).copy(to = put.now.row, count = op.covers.size).copy(
        what = when (op.what) {
            What.Settle -> Told.Settled
            What.Reverse -> Told.Reversed
            What.Move -> Told.Moved
            What.TakeBack -> Told.TakenBack
            What.PutBack -> Told.PutBack
            else -> Told.Added
        }
    )
    val touched = op.lines.map { it.uid }.distinct().mapNotNull { uid -> was[uid]?.let { it to now[uid] } }
    // Deleting a move takes all that came after it along.
    val lost = touched.filter { (old, new) -> old.dispute == Dispute.None && old.counting != null && new?.counting == null }
    if (lost.size > 1) return copy(what = Told.Deleted, count = lost.size)
    return touched.firstNotNullOfOrNull { (old, new) -> of(op.what, old, new, side) }
}

private fun News.of(what: What, old: Shared, new: Shared?, side: Side): News? {
    val row = old.now.row
    val here = if (new == null) this else about(new, side, Dispute.Change)
    return when (what) {
        What.Edit -> when {
            new == null || new.now.row == row -> null
            new.dispute != Dispute.None -> here.copy(what = Told.Fixed, from = row, to = new.now.row)
            // Only the words of a move can be changed, and a dispute would be of the whole move.
            else -> here.copy(what = Told.Changed, from = row, to = new.now.row, disputes = here.disputes.takeIf { new.kind != Kind.Move })
        }
        What.Delete, What.Same -> when {
            new?.dispute == Dispute.Change -> if (row == null) null else here.copy(what = Told.Fixed, from = row)
            old.open && new == null -> here.copy(what = Told.Withdrawn, from = row)
            old.counting == null || new?.counting != null -> null
            else -> here.copy(what = if (what == What.Same) Told.Same else Told.Deleted, from = old.counting)
        }
        What.Dispute -> when (new?.dispute) {
            Dispute.Entry -> here.copy(what = Told.Disputed, from = row)
            Dispute.Change -> if (new.now.row == null) here.copy(what = Told.DeleteDisputed, from = new.before?.row)
            else here.copy(what = Told.ChangeDisputed, from = new.before?.row, to = new.now.row)
            else -> null
        }
        What.Accept -> when {
            new == null || old.dispute == Dispute.None || new.dispute != Dispute.None -> null
            else -> here.copy(what = if (old.fixed || row == null) Told.Accepted else Told.StoppedDisputing, from = old.before?.row, to = new.now.row)
        }
        What.Withdraw -> when {
            new == null -> if (old.open || old.counting != null) here.copy(what = Told.Withdrawn, from = row ?: old.counting) else null
            // Their phone has put right what this person didn't dispute, and it counted before that too.
            old.dispute == Dispute.None && (old.counting != null) == (new.counting != null) -> null
            row == null -> here.copy(what = Told.DeleteWithdrawn, from = old.before?.row)
            else -> here.copy(what = Told.ChangeWithdrawn, from = old.before?.row, to = row)
        }
        What.Count -> if (new == null || (old.counting != null) == (new.counting != null)) null
        else here.copy(what = if (new.counting == null) Told.Held else Told.CountsAgain, from = new.version.row)
        What.Add, What.Settle, What.Reverse, What.Move, What.TakeBack, What.PutBack -> null
    }
}

/** [how] is what there would be to dispute about it. */
private fun News.about(entry: Shared, side: Side, how: Dispute): News = copy(
    uid = entry.uid, seq = entry.now.seq,
    // While the two phones still have to compare, nothing can be disputed.
    disputes = how.takeIf { side.connected && side.stage == Stage.Active && side.does(What.Dispute, Line.Dispute(entry.uid, whole = it == Dispute.Entry)) }
)
