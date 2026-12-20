package com.kg.merapaisa.ui.dialogs

import com.kg.merapaisa.data.DeletePlan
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
import com.kg.merapaisa.ui.connect.OnPhones
import com.kg.merapaisa.ui.format.SignStyle
import com.kg.merapaisa.ui.format.amountString
import com.kg.merapaisa.ui.format.listed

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
    people: List<PersonWithBalance>,
    private val phones: OnPhones = OnPhones()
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

    private val open = entries.filter { it.uid !in phones.closedHere }

    fun planFrom(target: Transaction): ReversePlan = planReverse(person.id, target.timestamp, open, linked)

    /** Who hears of something happening to [rows], because they have them too. When that is everyone in it, they needn't be named again. */
    private fun told(rows: List<Transaction>, of: String = "it"): String {
        val heard = rows.filter { it.personId to it.uid in phones.both }.map { it.personId }.distinct()
        val everyone = heard.size == rows.map { it.personId }.distinct().size
        val who = when {
            heard.isEmpty() -> return ""
            heard.size == 1 -> "${name(heard.single())} is"
            everyone -> if (heard.size == 2) "Both are" else "All ${heard.size} are"
            else -> "${listed(heard.map(::name), MOST_NAMED)} are"
        }
        return "$who told, and can dispute $of."
    }

    private fun halvesOf(undoings: List<MoveUndoing>): List<Transaction> {
        val ids = undoings.map { it.move.id }.toSet()
        return linked.filter { it.moveId in ids }
    }

    /** What a Reverse from [target] means on the other phones, and what it leaves alone on this one. */
    private fun elsewhere(target: Transaction, plan: ReversePlan): String {
        val (range, left) = entries.filter { it.timestamp >= target.timestamp }.partition { it.uid !in phones.closedHere }
        val (both, alone) = range.partition { person.id to it.uid in phones.both }
        return listOf(
            if (left.sumOf { it.amountMinor } == 0L) "" else "What was settled up on this phone alone stays that way.",
            if (both.isEmpty() || alone.isEmpty()) "" else "On ${person.name}'s phone it cancels only the entries you both have.",
            told(range + halvesOf(plan.moves))
        ).filter { it.isNotEmpty() }.joinToString(" ")
    }

    /** What sits above the buttons that take a move back, alone or with everything after it. */
    fun foot(target: Transaction, undoing: MoveUndoing, everythingAfter: Boolean): String {
        val plan = planFrom(target)
        return if (everythingAfter) listOf(others(plan.moves, undoing.move.id), elsewhere(target, plan)).filter { it.isNotEmpty() }.joinToString(" ")
        else listOf(others(listOf(undoing), undoing.move.id), told(halvesOf(listOf(undoing)))).filter { it.isNotEmpty() }.joinToString(" ")
    }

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
        body = listOf(
            "Adds an entry of ${size(undoing.hereMinor, person.id)} that cancels it.",
            others(listOf(undoing), undoing.move.id), told(halvesOf(listOf(undoing))), NOTHING_DELETED
        ).filter { it.isNotEmpty() }.joinToString(" ")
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
        // They can come to zero here and not on the other phone, and then each gets an entry of its own.
        val inTwo = open.filter { it.timestamp >= target.timestamp }.partition { person.id to it.uid in phones.both }
            .let { (both, alone) -> both.sumOf { it.amountMinor } != 0L && alone.sumOf { it.amountMinor } != 0L }
        val here = when {
            plan.hereMinor == 0L && plan.moves.isEmpty() && !inTwo ->
                "No entry is added: $which already come to zero, so ${person.name}'s balance stays as it is."

            plan.hereMinor == 0L ->
                "Cancels $which. They come to zero, so ${person.name}'s balance stays as it is."

            plan.moves.isEmpty() && !inTwo ->
                "Adds one entry of $figure in $side favour that cancels $which, so ${person.name}'s " +
                    "balance goes back to what it was before."

            else ->
                "Cancels $which, $figure in $side favour, so ${person.name}'s balance goes back to what " +
                    "it was before."
        }
        return Question(
            title = if (newer == 0) "Reverse this entry?" else "Reverse this entry and the newer ones?",
            body = listOf(here, others(plan.moves, target.moveId), leftAlone(target, plan), elsewhere(target, plan), NOTHING_DELETED)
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
            else -> parts += "Moves among them are taken back for the others too: ${listed(takenBack.map(::theirs), MOST_NAMED)}."
        }
        when (putBack.size) {
            0 -> Unit
            1 -> {
                val which = if (putBack[0].move.id == own) "The move" else "A move taken back among them"
                parts += "$which counts again: ${theirs(putBack[0])} is put back too."
            }
            else -> parts += "Moves taken back among them count again: ${listed(putBack.map(::theirs), MOST_NAMED)} are put back too."
        }
        val undone = undoings.map { it.move.id }.toSet()
        val movedOn = takenBack.filter { movedOnSince(it.otherId, it.move, linked, undone) }.map { it.otherId }.distinct()
        when {
            movedOn.size == 1 -> parts += "${name(movedOn[0])} has moved debts on since, and those stay."
            movedOn.size > 1 -> parts += "${listed(movedOn.map(::name), MOST_NAMED)} have moved debts on since, and those stay."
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
     * Deleting [entry], which for a move takes it from the other person's history as well. Whoever is connected
     * and has it on their phone loses it there too, and can dispute that.
     */
    fun delete(entry: Transaction): Question {
        val plan = planDelete(entry, entries, linked)
        val asked = delete(entry, plan)
        val told = told(plan.rows, "that").ifEmpty { return asked }
        return asked.copy(body = "${asked.body.removeSuffix(CANT_UNDO)}$told $CANT_UNDO")
    }

    private fun delete(entry: Transaction, plan: DeletePlan): Question {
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
    }
}
