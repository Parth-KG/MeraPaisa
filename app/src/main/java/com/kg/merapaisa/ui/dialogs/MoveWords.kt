package com.kg.merapaisa.ui.dialogs

import com.kg.merapaisa.data.LinkedMove
import com.kg.merapaisa.data.MoveUndoing
import com.kg.merapaisa.data.PersonWithBalance
import com.kg.merapaisa.data.ReversePlan
import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.data.movedOnSince
import com.kg.merapaisa.data.normaliseCurrency
import com.kg.merapaisa.data.planDelete
import com.kg.merapaisa.data.planReverse
import com.kg.merapaisa.data.wholeMoves
import com.kg.merapaisa.ui.format.SignStyle
import com.kg.merapaisa.ui.format.amountString

/** What a decision says: its title, its body and, for a deletion, the word on the button. */
internal data class Question(val title: String, val body: String, val confirm: String = "Delete")

/**
 * What the history says before it undoes something: today's Reverse, taking a move back, deleting one.
 *
 * Three actions that have to read differently. Taking a move back says it happened and was undone.
 * Reverse entries undoes everything from one entry on. Delete says it was a mistake and never
 * happened. The first two add entries and keep the old ones; the last one removes them.
 *
 * Worked out from the same plans the DAO writes, so what is read is what is done. [linked] is every
 * entry that is part of a move and [people] everyone in the ledger, to name the other person.
 */
internal class MoveWords(
    private val person: PersonWithBalance,
    private val entries: List<Transaction>,
    private val linked: List<Transaction>,
    people: List<PersonWithBalance>
) {
    private val byId = people.associateBy { it.id } + (person.id to person)
    private val moves = wholeMoves(linked)

    private fun name(id: Long) = byId[id]?.name ?: "the other person"
    private fun size(amountMinor: Long, id: Long) =
        amountString(amountMinor, (byId[id] ?: person).currency, SignStyle.None)

    /** The move [entry] is part of, when its other half is here too. */
    fun moveOf(entry: Transaction): LinkedMove? = moves[entry.moveId]

    /**
     * Whether [entry] can be taken back as a move: it is the move, or a put-back of it, and the move
     * still counts. A take-back, and a move taken back already, are reversed like any other entry.
     */
    fun canTakeBack(entry: Transaction): Boolean {
        val move = moveOf(entry) ?: return false
        return move.counts && move.pairs.indexOfFirst { it.timestamp == entry.timestamp } % 2 == 0
    }

    fun planFrom(target: Transaction): ReversePlan = planReverse(person.id, target.timestamp, entries, linked)

    /** How many entries a reversal from [target] reaches besides it. */
    fun newerThan(target: Transaction): Int = entries.count { it.timestamp >= target.timestamp } - 1

    /** "₹100 moved from Rondu to Sasti.", with both figures between two currencies. */
    fun moved(move: LinkedMove): String {
        val half = move.pairs.first()
        val giver = byId[move.giverId] ?: person
        val receiver = byId[move.receiverId] ?: person
        val became = if (normaliseCurrency(giver.currency) == normaliseCurrency(receiver.currency)) "" else {
            ", as ${size(half.receiver.amountMinor, move.receiverId)}"
        }
        return "${size(half.giver.amountMinor, move.giverId)} moved from ${name(move.giverId)} " +
            "to ${name(move.receiverId)}$became."
    }

    /** Taking back a move with nothing newer than it, where there is only one thing it can mean. */
    fun takeBack(undoing: MoveUndoing) = Question(
        title = "Take back this move?",
        body = "Adds an entry of ${size(undoing.hereMinor, person.id)} that cancels it. " +
            "${others(listOf(undoing), undoing.move.id)} $NOTHING_DELETED"
    )

    /** Today's Reverse, from an ordinary entry, a take-back, or a move that can't be taken back. */
    fun reverse(target: Transaction): Question {
        val plan = planFrom(target)
        val newer = newerThan(target)
        val which = when (newer) {
            0 -> "this entry"
            1 -> "this entry and the 1 newer one"
            else -> "this entry and the $newer newer ones"
        }
        val figure = size(plan.hereMinor, person.id)
        val side = if (plan.hereMinor >= 0) "your" else "their"
        val here = when {
            plan.hereMinor == 0L && plan.moves.isEmpty() ->
                "No entry is added: $which already come to zero, so ${person.name}'s balance stays as it is."

            plan.hereMinor == 0L ->
                "Cancels $which. They come to zero, so ${person.name}'s balance stays as it is."

            plan.moves.isEmpty() ->
                "Adds one entry of $figure in $side favour that cancels $which, so ${person.name}'s " +
                    "balance goes back to what it was before."

            else ->
                "Cancels $which, $figure in $side favour, so ${person.name}'s balance goes back to what " +
                    "it was before."
        }
        return Question(
            title = if (newer == 0) "Reverse this entry?" else "Reverse this entry and the newer ones?",
            body = listOf(here, others(plan.moves, target.moveId), leftAlone(target, plan), NOTHING_DELETED)
                .filter { it.isNotEmpty() }.joinToString(" ")
        )
    }

    /**
     * What happens to the other people of the moves being undone: the amounts on their side, and that a
     * debt they have passed on since stays where it went. [own] is the move that was tapped.
     */
    fun others(undoings: List<MoveUndoing>, own: String): String {
        val (takenBack, putBack) = undoings.partition { it.takesBack }
        val parts = mutableListOf<String>()
        when (takenBack.size) {
            0 -> Unit
            1 -> {
                val from = if (takenBack[0].move.id == own) "this move" else "a move among them"
                parts += "${theirs(takenBack[0])} from $from is taken back too."
            }
            else -> parts += "Moves among them are taken back for the others too: ${list(takenBack.map(::theirs))}."
        }
        when (putBack.size) {
            0 -> Unit
            1 -> {
                val which = if (putBack[0].move.id == own) "The move" else "A move taken back among them"
                parts += "$which counts again: ${theirs(putBack[0])} is put back too."
            }
            else -> parts += "Moves taken back among them count again: ${list(putBack.map(::theirs))} are put back too."
        }
        val undone = undoings.map { it.move.id }.toSet()
        val movedOn = takenBack.filter { movedOnSince(it.otherId, it.move, linked, undone) }.map { it.otherId }.distinct()
        when {
            movedOn.size == 1 -> parts += "${name(movedOn[0])} has moved debts on since, and those stay."
            movedOn.size > 1 -> parts += "${list(movedOn.map(::name))} have moved debts on since, and those stay."
        }
        return parts.joinToString(" ")
    }

    /**
     * Why the other person of a move in the range is not touched, when that could surprise someone.
     * Another move in the range can still change a balance, so then it speaks of this move alone.
     */
    private fun leftAlone(target: Transaction, plan: ReversePlan): String {
        val move = moveOf(target)
        return when {
            move != null && plan.moves.none { it.move.id == move.id } -> {
                val other = move.otherThan(person.id)
                "This move is already ${if (move.counts) "put back" else "taken back"}, so " +
                    if (plan.moves.any { it.otherId == other }) "it changes nothing for ${name(other)}."
                    else "${name(other)}'s balance stays as it is."
            }

            target.id in plan.unlinkIds ->
                "The other half of this move is gone, so only ${person.name}'s " +
                    if (plan.moves.isEmpty()) "balance changes." else "side of it changes."

            plan.unlinkIds.isNotEmpty() ->
                "The other half of a move among them is gone, so only ${person.name}'s side of it changes."

            else -> ""
        }
    }

    /**
     * Deleting [entry], which for a move takes it from the other person's history as well. With [both], the
     * person themself has the entry on their phone, where it goes too, and they can dispute that.
     */
    fun delete(entry: Transaction, both: Boolean = false): Question {
        val asked = delete(entry)
        if (!both) return asked
        return asked.copy(body = asked.body.removeSuffix(CANT_UNDO) + "${person.name} is told, and can dispute that. $CANT_UNDO")
    }

    private fun delete(entry: Transaction): Question {
        val plan = planDelete(entry, entries, linked)
        val move = plan.move
        val figure = size(entry.amountMinor, person.id)
        if (move == null) {
            val alone = if (entry.moveId.isEmpty()) "" else "The other half of this move is gone, so only this one goes. "
            return Question(
                title = "Delete this entry?",
                body = "The $figure goes from the history, and the balance moves back by that much. $alone$CANT_UNDO"
            )
        }
        val other = move.otherThan(person.id)
        val histories = "${person.name}'s history and ${name(other)}'s"
        val left = move.pairs.size - plan.rows.size / 2
        val becomes = if (left % 2 == 1) "the move counts again" else "the move stays taken back"
        return when {
            left > 0 -> Question(
                title = if (left % 2 == 1) "Delete this take-back?" else "Delete this put-back?",
                body = "It goes from $histories, so $becomes for both. $CANT_UNDO",
                confirm = FROM_BOTH
            )

            move.counts -> Question(
                title = "Delete this move?",
                body = "$figure goes from ${person.name}'s history and " +
                    "${size(move.pairs.first().of(other).amountMinor, other)} from ${name(other)}'s, as if it " +
                    "never happened, and both balances change back. $CANT_UNDO",
                confirm = FROM_BOTH
            )

            else -> Question(
                title = "Delete this move?",
                body = "The move and what took it back go from $histories. Both balances stay as they " +
                    "are. $CANT_UNDO",
                confirm = FROM_BOTH
            )
        }
    }

    private fun theirs(undoing: MoveUndoing) =
        "${name(undoing.otherId)}'s ${size(undoing.thereMinor, undoing.otherId)}"

    private companion object {
        const val NOTHING_DELETED = "Nothing is deleted: the old entries stay in the history."
        const val CANT_UNDO = "This can't be undone."
        const val FROM_BOTH = "Delete from both"
        const val MOST_NAMED = 3

        /** "A", "A and B", "A, B and C", then "A, B and 2 more": a confirm stays readable at any length. */
        fun list(items: List<String>): String {
            val shown = if (items.size <= MOST_NAMED) items else {
                items.take(MOST_NAMED - 1) + "${items.size - MOST_NAMED + 1} more"
            }
            return if (shown.size == 1) shown[0] else shown.dropLast(1).joinToString(", ") + " and " + shown.last()
        }
    }
}
