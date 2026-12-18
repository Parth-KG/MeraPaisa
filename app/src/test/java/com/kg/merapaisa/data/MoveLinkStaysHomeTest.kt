package com.kg.merapaisa.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Where the link between the halves of a move may go: into a backup, and nowhere else. It names a
 * move between two people, and an update link, a CSV row or a summary is about one of them. Also what
 * Merge does with it, since that is where a link could end up joining the wrong entries.
 */
class MoveLinkStaysHomeTest {

    private val you = Person(id = 1, name = "You", isSelf = true, sortOrder = -1)
    private val rondu = Person(id = 2, name = "Rondu", currency = "INR")
    private val sasti = Person(id = 3, name = "Sasti", currency = "INR")

    private fun t(id: Int, person: Long, amount: Long, time: Long, uid: String, moveId: String = "", note: String = "") =
        Transaction(id = id, personId = person, amountMinor = amount, timestamp = time, note = note, uid = uid, moveId = moveId)

    private val half = t(1, 2, -100_00, 1_000, "m", "m", "Moved to Sasti")
    private val otherHalf = t(2, 3, 100_00, 1_000, "n", "m", "Moved from Rondu")
    private val takenBack = listOf(
        t(3, 2, 100_00, 2_000, "b1", "m", "Move to Sasti taken back"),
        t(4, 3, -100_00, 2_000, "b2", "m", "Move from Rondu taken back")
    )

    private fun snap(persons: List<Person>, transactions: List<Transaction>) = BackupSnapshot(
        persons = listOf(you) + persons, transactions = transactions,
        groups = emptyList(), groupMembers = emptyList(), expenses = emptyList(),
        expenseShares = emptyList(), appliedPayloads = emptyList()
    )

    private fun merge(here: BackupSnapshot, file: BackupSnapshot) = planRestore(here, file, RestoreMode.Merge, 1)
    private fun RestorePlan.links() = transactions.associate { it.uid to it.moveId }

    @Test
    fun `an update link has no field for it`() {
        assertTrue(SharedEntry::class.java.declaredFields.none { "move" in it.name.lowercase() })
        assertTrue(SharePayload::class.java.declaredFields.none { "move" in it.name.lowercase() })
    }

    @Test
    fun `the CSV and a summary do not carry it`() {
        val linked = half.copy(uid = "uidmarker", moveId = "movemarker")
        val person = PersonWithBalance(rondu, -100_00)
        assertFalse(buildLedgerCsv(listOf(PersonLedger(person, listOf(linked)))).contains("movemarker"))
        assertFalse(buildPersonSummary(person, listOf(linked)).contains("movemarker"))
    }

    @Test
    fun `a backup carries it on a move only, and reads it back`() {
        val snapshot = snap(listOf(rondu, sasti), listOf(half, otherHalf, t(5, 2, 50_00, 3_000, "x")))
        val text = encodeBackup(snapshot, 1, "3.9.1")
        assertEquals(2, Regex("\"moveId\"").findAll(text).count())
        assertEquals(snapshot, (decodeBackup(text) as BackupResult.Ok).snapshot)
    }

    @Test
    fun `a backup from before the link restores with none`() {
        val old = snap(listOf(rondu, sasti), listOf(half.copy(moveId = ""), otherHalf.copy(moveId = "")))
        val text = encodeBackup(old, 1, "3.9.0")
        assertFalse(text.contains("moveId"))
        assertTrue((decodeBackup(text) as BackupResult.Ok).snapshot.transactions.all { it.moveId.isEmpty() })
    }

    @Test
    fun `merging both halves into an empty ledger keeps them linked`() {
        val plan = merge(snap(emptyList(), emptyList()), snap(listOf(rondu, sasti), listOf(half, otherHalf) + takenBack))
        assertEquals(setOf("m"), plan.transactions.map { it.moveId }.toSet())
        assertEquals(1, wholeMoves(plan.transactions).size)
    }

    @Test
    fun `merging a take-back onto the move already here links it`() {
        val plan = merge(
            snap(listOf(rondu, sasti), listOf(half, otherHalf)),
            snap(listOf(rondu, sasti), listOf(half, otherHalf) + takenBack)
        )
        assertEquals(mapOf("b1" to "m", "b2" to "m"), plan.links())
    }

    @Test
    fun `merging the missing half back links it again`() {
        val plan = merge(snap(listOf(rondu), listOf(half)), snap(listOf(rondu, sasti), listOf(half, otherHalf)))
        assertEquals(mapOf("n" to "m"), plan.links())
    }

    /** Acting on a half alone cuts its link, so the other half can't find it again. */
    @Test
    fun `the missing half stays unlinked when the one here was acted on alone`() {
        val plan = merge(
            snap(listOf(rondu), listOf(half.copy(moveId = ""))),
            snap(listOf(rondu, sasti), listOf(half, otherHalf))
        )
        assertEquals(mapOf("n" to ""), plan.links())
    }

    /** Rondu is in dollars here now, so the file's Rondu comes back as a second person. */
    @Test
    fun `a second person never joins a move already here`() {
        val here = snap(
            listOf(rondu.copy(currency = "USD"), sasti),
            listOf(half.copy(amountMinor = -1_19), otherHalf)
        )
        val plan = merge(here, snap(listOf(rondu, sasti), listOf(half, otherHalf)))
        assertEquals(mapOf("m" to ""), plan.links())
        assertEquals("the two here are still one move", 1, wholeMoves(here.transactions + plan.transactions).size)
    }

    /** Taken back separately on two phones: both can't belong to one move. */
    @Test
    fun `a second take-back from a backup comes in unlinked`() {
        val here = snap(listOf(rondu, sasti), listOf(half, otherHalf) + takenBack)
        val theirs = takenBack.map { it.copy(uid = it.uid + "x", timestamp = 2_500) }
        val plan = merge(here, snap(listOf(rondu, sasti), listOf(half, otherHalf) + theirs))
        assertEquals(setOf(""), plan.transactions.map { it.moveId }.toSet())
        assertFalse(wholeMoves(here.transactions + plan.transactions).getValue("m").counts)
    }
}
