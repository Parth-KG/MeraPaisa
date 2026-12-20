package com.kg.merapaisa.sync.rules

import com.kg.merapaisa.sync.wire.HistoryEntry
import com.kg.merapaisa.sync.wire.Kind
import com.kg.merapaisa.sync.wire.Op
import com.kg.merapaisa.sync.wire.Standing
import kotlin.math.abs

/** Two entries typed this far apart can still be the same dinner. */
const val SAME_WITHIN_MS = 48L * 60 * 60 * 1000

/** Enough to find the nearest, without comparing thousands of equal amounts with each other. */
private const val NEAREST = 40

/**
 * Works out which entries of two histories are one debt, so that it counts once.
 *
 * [inviter] is as the inviter's phone has it and [joiner] already turned round, so the same debt has
 * the same amount in both. The same uid is the same entry, because a link or an earlier connection
 * carried it over. Otherwise it takes the same amount within [SAME_WITHIN_MS], nearest in time first
 * and then the likest words. Part of a move and an opening balance stand for more than one line of
 * text can show, so those are only ever matched by uid.
 *
 * Only the inviter's phone runs this, and tells the other. Two versions of the app can then never
 * match the same two histories differently.
 */
internal fun matchHistories(
    start: Long,
    inviter: List<HistoryEntry>,
    joiner: List<HistoryEntry>,
    clearedByInviter: Set<String>,
    clearedByJoiner: Set<String>,
    goneByInviter: Set<String> = emptySet(),
    goneByJoiner: Set<String> = emptySet()
): Op.Pairs {
    val same = mutableListOf<Pair<Int, Int>>()
    val takenA = HashSet<Int>()
    val takenB = HashSet<Int>()

    // Deleted on one phone, so it is nothing to the other either.
    val goneA = inviter.indices.filter { inviter[it].goneBy(goneByJoiner, joiner.deleted()) }.toHashSet()
    val goneB = joiner.indices.filter { joiner[it].goneBy(goneByInviter, inviter.deleted()) }.toHashSet()

    val joinerByUid = joiner.withIndex().associateBy { it.value.uid }
    inviter.forEachIndexed { i, a ->
        val (j, b) = joinerByUid[a.uid]?.takeIf { it.index !in takenB } ?: return@forEachIndexed
        if (i in goneA || j in goneB) return@forEachIndexed
        // A deleted entry is nothing, unless they have just said that it should count.
        if (a.standing == Standing.Gone && !b.fresh || b.standing == Standing.Gone && !a.fresh) return@forEachIndexed
        // It can have two amounts, where it was changed on one side after a link carried it. It is still one entry.
        same += i to j
        takenA += i
        takenB += j
    }

    // An entry the other phone folded into an opening balance is counted there already.
    val countedThereA = inviter.indices.filter { it !in takenA && it !in goneA && inviter[it].uid in clearedByJoiner }
    val countedThereB = joiner.indices.filter { it !in takenB && it !in goneB && joiner[it].uid in clearedByInviter }
    // And that opening balance would count them twice on the phone that still has them one by one.
    val keepA = inviter.indices.filter { it !in takenA && it !in goneA && (inviter[it].kept || inviter[it].kind == Kind.Opening && countedThereB.isNotEmpty()) }.toHashSet() + countedThereA
    val keepB = joiner.indices.filter { it !in takenB && it !in goneB && (joiner[it].kept || joiner[it].kind == Kind.Opening && countedThereA.isNotEmpty()) }.toHashSet() + countedThereB

    fun free(entries: List<HistoryEntry>, vararg not: Set<Int>) =
        entries.indices.filter { i ->
            // What is new since the last time counts as it is, and isn't taken for something of theirs.
            entries[i].kind == Kind.Plain && !entries[i].fresh && entries[i].standing == Standing.Counts && not.none { i in it }
        }

    // In order of time, so that only what was typed near an entry is ever looked at.
    val freeB = free(joiner, takenB, keepB, goneB).groupBy { joiner[it].amountMinor }
        .mapValues { (_, them) -> them.sortedBy { joiner[it].timestamp } }
    fun near(a: HistoryEntry): List<Int> {
        val them = freeB[a.amountMinor] ?: return emptyList()
        val first = them.binarySearch { if (joiner[it].timestamp < a.timestamp - SAME_WITHIN_MS) -1 else 1 }.inv()
        return them.subList(first, them.size).takeWhile { joiner[it].timestamp <= a.timestamp + SAME_WITHIN_MS }
    }

    val known = HashMap<String, Set<String>>()
    fun wordsOf(note: String) = known.getOrPut(note) { words(note) }
    class Candidate(val i: Int, val j: Int, val apart: Long, val words: Int)
    free(inviter, takenA, keepA, goneA)
        .flatMap { i ->
            near(inviter[i])
                .map { j -> j to abs(inviter[i].timestamp - joiner[j].timestamp) }
                .sortedWith(compareBy({ it.second }, { it.first }))
                .take(NEAREST)
                .map { (j, apart) -> Candidate(i, j, apart, wordsApart(wordsOf(inviter[i].note), wordsOf(joiner[j].note))) }
        }
        .sortedWith(compareBy({ it.apart }, { it.words }, { it.i }, { it.j }))
        .forEach { c ->
            if (c.i in takenA || c.j in takenB) return@forEach
            same += c.i to c.j
            takenA += c.i
            takenB += c.j
        }

    return Op.Pairs(start, same.sortedBy { it.first }, keepA.sorted(), keepB.sorted())
}

/** 0 for the same words, 1 for words in common, 2 for none. */
private fun wordsApart(one: Set<String>, other: Set<String>): Int =
    if (one == other) 0 else if (one.any { it in other }) 1 else 2

private fun words(text: String): Set<String> =
    text.lowercase().split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).filter { it.isNotEmpty() }.toSet()

/**
 * This person's own entry that looks like the same thing as [theirs], typed once on each phone. It only
 * decides whether "It's the same one" is offered.
 */
fun Side.sameAs(theirs: Shared): Shared? {
    val row = theirs.counting?.takeIf { theirs.kind == Kind.Plain && theirs.maker == By.Them } ?: return null
    return shown.entries.values
        // A Settle up that closed something on this phone alone isn't only what they have.
        .filter { it.kind == Kind.Plain && it.maker == By.Me && !it.open && it.closes.isEmpty() && it.closing == null && it.counting?.amountMinor == row.amountMinor }
        .map { it to abs(it.counting!!.timestamp - row.timestamp) }
        .filter { it.second <= SAME_WITHIN_MS }
        .minByOrNull { it.second }?.first
}
