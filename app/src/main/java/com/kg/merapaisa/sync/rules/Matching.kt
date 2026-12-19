package com.kg.merapaisa.sync.rules

import com.kg.merapaisa.sync.wire.HistoryEntry
import com.kg.merapaisa.sync.wire.Kind
import com.kg.merapaisa.sync.wire.Op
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
    clearedByJoiner: Set<String>
): Op.Pairs {
    val same = mutableListOf<Pair<Int, Int>>()
    val takenA = HashSet<Int>()
    val takenB = HashSet<Int>()
    // The same entry with two amounts: changed on one side after a link carried it. Each is offered
    // to the other person, and neither may be taken for some third entry.
    val differA = HashSet<Int>()
    val differB = HashSet<Int>()

    val joinerByUid = joiner.withIndex().associateBy { it.value.uid }
    inviter.forEachIndexed { i, a ->
        val (j, b) = joinerByUid[a.uid]?.takeIf { it.index !in takenB } ?: return@forEachIndexed
        if (a.amountMinor == b.amountMinor) {
            same += i to j
            takenA += i
            takenB += j
        } else {
            differA += i
            differB += j
        }
    }

    // An entry the other phone folded into an opening balance is counted there already.
    val keepA = inviter.indices.filter { it !in takenA && (inviter[it].kept || inviter[it].uid in clearedByJoiner) }.toHashSet()
    val keepB = joiner.indices.filter { it !in takenB && (joiner[it].kept || joiner[it].uid in clearedByInviter) }.toHashSet()

    fun free(entries: List<HistoryEntry>, vararg not: Set<Int>) =
        entries.indices.filter { i -> entries[i].kind == Kind.Plain && not.none { i in it } }

    // In order of time, so that only what was typed near an entry is ever looked at.
    val freeB = free(joiner, takenB, differB, keepB).groupBy { joiner[it].amountMinor }
        .mapValues { (_, them) -> them.sortedBy { joiner[it].timestamp } }
    fun near(a: HistoryEntry): List<Int> {
        val them = freeB[a.amountMinor] ?: return emptyList()
        val first = them.binarySearch { if (joiner[it].timestamp < a.timestamp - SAME_WITHIN_MS) -1 else 1 }.inv()
        return them.subList(first, them.size).takeWhile { joiner[it].timestamp <= a.timestamp + SAME_WITHIN_MS }
    }

    val known = HashMap<String, Set<String>>()
    fun wordsOf(note: String) = known.getOrPut(note) { words(note) }
    class Candidate(val i: Int, val j: Int, val apart: Long, val words: Int)
    free(inviter, takenA, differA, keepA)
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
 * Whether two waiting entries look like the same thing typed twice, once on each phone. [theirs] is
 * already turned round. It only decides whether "It's the same one" is offered.
 */
fun looksLikeTheSame(mine: ChangeLine, theirs: ChangeLine): Boolean =
    !mine.remove && !theirs.remove && mine.base == 0 && theirs.base == 0 &&
        mine.kind == Kind.Plain && theirs.kind == Kind.Plain &&
        mine.amountMinor == theirs.amountMinor &&
        abs((mine.timestamp ?: 0) - (theirs.timestamp ?: 0)) <= SAME_WITHIN_MS
