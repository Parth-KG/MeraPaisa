package com.kg.merapaisa.sync.rules

import com.kg.merapaisa.sync.wire.HistoryEntry
import com.kg.merapaisa.sync.wire.Kind
import com.kg.merapaisa.sync.wire.Message
import com.kg.merapaisa.sync.wire.Op
import com.kg.merapaisa.sync.wire.Reading
import com.kg.merapaisa.sync.wire.decodeMessage
import com.kg.merapaisa.sync.wire.encodeMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which entries of two histories are one debt. Amounts on both sides are the inviter's here. */
class MatchingTest {

    private val noon = 1_800_000_000_000L
    private val hour = 60 * 60 * 1000L

    private fun entry(uid: String, amount: Long, at: Long = noon, note: String = "", kind: Kind = Kind.Plain, kept: Boolean = false) =
        HistoryEntry(uid, amount, at, note, kind, kept)

    private fun match(
        inviter: List<HistoryEntry>,
        joiner: List<HistoryEntry>,
        clearedByInviter: Set<String> = emptySet(),
        clearedByJoiner: Set<String> = emptySet()
    ): Op.Pairs = matchHistories(7, inviter, joiner, clearedByInviter, clearedByJoiner)

    @Test
    fun `an entry a link carried over is the same entry, however far apart`() {
        val pairs = match(listOf(entry("a", 500), entry("b", 200)), listOf(entry("b", 200, noon + 90 * 24 * hour)))
        assertEquals(listOf(1 to 0), pairs.same)
        assertEquals(7L, pairs.start)
    }

    @Test
    fun `the same dinner typed on both phones is one entry`() {
        assertEquals(listOf(0 to 0), match(listOf(entry("a", 500)), listOf(entry("b", 500, noon + 48 * hour))).same)
        assertTrue(match(listOf(entry("a", 500)), listOf(entry("b", 500, noon + 48 * hour + 1))).same.isEmpty())
    }

    @Test
    fun `another amount, or the other way round, is another entry`() {
        assertTrue(match(listOf(entry("a", 500)), listOf(entry("b", 501), entry("c", -500))).same.isEmpty())
    }

    @Test
    fun `the nearest in time goes first, then the likest words`() {
        val byTime = match(listOf(entry("a", 500)), listOf(entry("b", 500, noon + 3 * hour), entry("c", 500, noon - hour)))
        assertEquals(listOf(0 to 1), byTime.same)
        val byWords = match(
            listOf(entry("a", 500, note = "Dinner at Toit")),
            listOf(entry("b", 500, note = "Auto"), entry("c", 500, note = "dinner"), entry("d", 500, note = "toit, at DINNER"))
        )
        assertEquals(listOf(0 to 2), byWords.same)
    }

    /** Recorded since the phones last compared, so the other phone can't have typed it as well. */
    @Test
    fun `an entry that is new since the last comparing isn't taken for one of theirs`() {
        assertTrue(match(listOf(entry("a", 500)), listOf(entry("b", 500, noon + hour).copy(fresh = true))).same.isEmpty())
        assertTrue(match(listOf(entry("a", 500).copy(fresh = true)), listOf(entry("b", 500, noon + hour))).same.isEmpty())
        assertEquals("the same entry still is", listOf(0 to 0), match(listOf(entry("a", 500)), listOf(entry("a", 500).copy(fresh = true))).same)
    }

    @Test
    fun `each entry is used once`() {
        val two = listOf(entry("a", 500), entry("b", 500, noon + hour))
        assertEquals(listOf(0 to 0), match(two, listOf(entry("c", 500))).same)
        assertEquals(listOf(0 to 0, 1 to 1), match(two, listOf(entry("c", 500), entry("d", 500, noon + hour))).same)
    }

    /** Changed on one phone after a link carried it. It is still that entry, and no other with the same amount. */
    @Test
    fun `an entry with two amounts is one entry`() {
        val pairs = match(listOf(entry("a", 500)), listOf(entry("b", 500), entry("a", 700)))
        assertEquals(listOf(0 to 1), pairs.same)
        assertTrue(pairs.inviterKeeps.isEmpty() && pairs.joinerKeeps.isEmpty())
    }

    @Test
    fun `half of a move and an opening balance are never guessed at`() {
        for (kind in listOf(Kind.Move, Kind.Opening)) {
            assertTrue(match(listOf(entry("a", 500, kind = kind)), listOf(entry("b", 500))).same.isEmpty())
            assertTrue(match(listOf(entry("a", 500)), listOf(entry("b", 500, kind = kind))).same.isEmpty())
            assertEquals(listOf(0 to 0), match(listOf(entry("a", 500, kind = kind)), listOf(entry("a", 500))).same)
        }
    }

    /** Adding either for the other person would count them twice: the opening balance stands for them already. */
    @Test
    fun `what the other phone folded into an opening balance is kept out`() {
        val pairs = match(
            listOf(entry("a", 500), entry("b", 700)),
            listOf(entry("open", 1_200, kind = Kind.Opening)),
            clearedByJoiner = setOf("a", "b")
        )
        assertEquals(listOf(0, 1), pairs.inviterKeeps)
        assertEquals(listOf(0), pairs.joinerKeeps)
        val other = match(listOf(entry("open", 500, kind = Kind.Opening)), listOf(entry("a", 500), entry("b", 500, noon + 1)), clearedByInviter = setOf("a", "c"))
        assertEquals(listOf(0) to listOf(0), other.inviterKeeps to other.joinerKeeps)
        val without = match(listOf(entry("open", 500, kind = Kind.Opening)), listOf(entry("b", 500)), clearedByInviter = setOf("a"))
        assertEquals(emptyList<Int>() to emptyList<Int>(), without.inviterKeeps to without.joinerKeeps)
    }

    @Test
    fun `what each kept before is neither added nor matched by guessing`() {
        val pairs = match(listOf(entry("a", 500, kept = true)), listOf(entry("b", 500)))
        assertTrue(pairs.same.isEmpty())
        assertEquals(listOf(0), pairs.inviterKeeps)
        assertEquals("but the same uid is the same entry", listOf(0 to 0), match(listOf(entry("a", 500, kept = true)), listOf(entry("a", 500))).same)
    }

    @Test
    fun `a uid that comes twice is used once`() {
        val pairs = match(listOf(entry("a", 500), entry("a", 500, noon + hour)), listOf(entry("a", 500)))
        assertEquals(listOf(0 to 0), pairs.same)
    }

    /** Years of ₹100 autos: thousands of equal amounts, which must not be compared each with each. */
    @Test
    fun `two large histories are matched in a moment, and the answer fits in a message`() {
        fun history(prefix: String, apart: Long) = (0 until 10_000).map { entry("$prefix$it", 100, noon + it * hour + apart, "Auto") }
        val started = System.nanoTime()
        val pairs = match(history("a", 0), history("b", 60_000))
        assertTrue("${(System.nanoTime() - started) / 1_000_000} ms", System.nanoTime() - started < 10_000_000_000)
        assertEquals((0 until 10_000).map { it to it }, pairs.same)
        val sent = encodeMessage(Message(3, null, pairs))
        assertEquals(pairs, (decodeMessage(sent) as Reading.Ok).message.op)
        assertTrue("it can be sealed", com.kg.merapaisa.data.deflate(sent).size < 65_000)
    }

    @Test
    fun `it looks like the same only when both are new, plain and near`() {
        fun shared(by: By, amount: Long = 500, at: Long = noon, kind: Kind = Kind.Plain, dispute: Dispute = Dispute.None): Shared {
            val row = Row("$by", amount, at, "", kind)
            return Shared("$by", "$by", kind, by, Version(by, 1, row), dispute = dispute)
        }
        fun same(mine: Shared, theirs: Shared) = Side("c", 1, inviter = true, agreed = Agreed(listOf(mine, theirs).associateBy { it.uid })).sameAs(theirs) != null

        val mine = shared(By.Me)
        assertTrue(same(mine, shared(By.Them, at = noon + 2 * hour)))
        assertFalse(same(mine, shared(By.Them, amount = -500)))
        assertFalse(same(mine, shared(By.Them, at = noon + 49 * hour)))
        assertFalse(same(mine, shared(By.Them, kind = Kind.Move)))
        assertFalse(same(mine, shared(By.Nobody)))
        assertFalse(same(mine, shared(By.Them, dispute = Dispute.Entry)))
        assertFalse(same(shared(By.Me, dispute = Dispute.Entry), shared(By.Them)))
    }
}
