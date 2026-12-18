package com.kg.merapaisa.data

import com.kg.merapaisa.ui.format.amountString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which moves made before v3.9.1 get linked by the migration. Every condition is broken one at a
 * time: a wrong link would later change a balance nobody touched, so anything short of exact stays
 * unlinked.
 */
class OldMovesTest {

    private val rondu = 2L
    private val sasti = 3L
    private val names = mapOf(1L to "You", 2L to "Rondu", 3L to "Sasti", 4L to "Diego")
    private val currencies = mapOf(4L to "USD")

    private fun row(
        id: Long, person: Long, amount: Long, note: String, at: Long = 1_000,
        uid: String = "uid$id", name: String = names.getValue(person),
        currency: String = currencies[person] ?: "INR", isSelf: Boolean = person == 1L, fromShare: Boolean = false
    ) = OldMoveRow(id, person, name, currency, isSelf, amount, at, note, uid, fromShare)

    private val to = row(10, rondu, -10_000, "Moved to Sasti")
    private val from = row(11, sasti, 10_000, "Moved from Rondu")

    private fun links(vararg rows: OldMoveRow) = matchOldMoves(rows.toList())
    private fun assertLinked(vararg rows: OldMoveRow) =
        assertEquals(mapOf(10L to "uid10", 11L to "uid10"), links(*rows))
    private fun assertLeft(vararg rows: OldMoveRow) = assertTrue(links(*rows).isEmpty())

    @Test fun anExactPairIsLinkedUnderTheGivingHalfsUid() = assertLinked(to, from)

    @Test fun theOrderTheRowsComeInDoesNotMatter() = assertLinked(from, to)

    @Test fun movingWhatYouOweRunsTheOtherWayAndLinksToo() =
        assertLinked(to.copy(amountMinor = 10_000), from.copy(amountMinor = -10_000))

    @Test fun everyNoteShapeSoFarIsRead() {
        listOf(": he paid the cab", " \u2014 he paid the cab", ": \u20b9100 as agreed").forEach {
            assertLinked(to.copy(note = to.note + it), from.copy(note = from.note + it))
        }
    }

    @Test fun notesThatDifferAreLeft() {
        assertLeft(to.copy(note = "Moved to Sasti: cab"), from)
        assertLeft(to.copy(note = "Moved to Sasti: cab"), from.copy(note = "Moved from Rondu: taxi"))
    }

    @Test fun aNameThatOnlyStartsTheSameIsLeft() =
        assertLeft(to.copy(note = "Moved to Sastika"), from.copy(note = "Moved from Ronduka"))

    @Test fun someoneRenamedSinceIsLeft() {
        assertLeft(to.copy(personName = "Rondu K"), from)
        assertLeft(to, from.copy(personName = "Sasti K"))
    }

    @Test fun differentInstantsAreLeft() = assertLeft(to, from.copy(timestamp = 1_001))

    @Test fun amountsThatAreNotExactlyOppositeAreLeft() {
        assertLeft(to, from.copy(amountMinor = 10_001))
        assertLeft(to, from.copy(amountMinor = -10_000))
        assertLeft(to.copy(amountMinor = 0), from.copy(amountMinor = 0))
    }

    @Test fun aHalfAloneIsLeft() {
        assertLeft(to)
        assertLeft(from)
    }

    @Test fun twoHalvesOnOnePersonAreLeft() =
        assertLeft(to.copy(note = "Moved to Rondu"), from.copy(personId = rondu, personName = "Rondu"))

    @Test fun yourOwnRowAndEntriesFromALinkAreLeft() {
        assertLeft(to.copy(isSelf = true), from)
        assertLeft(to.copy(fromShare = true), from)
        assertLeft(to, from.copy(fromShare = true))
    }

    @Test fun twoMovesAtOneInstantAreLeft() = assertLeft(
        to, from, row(12, rondu, -500, "Moved to Sasti"), row(13, sasti, 500, "Moved from Rondu")
    )

    /** What Merge can leave: a second Rondu holding the same entry under the same uid. */
    @Test fun aSecondPersonHoldingTheSameHalfIsLeft() =
        assertLeft(to, from, to.copy(id = 12, personId = 9))

    @Test fun movesBackAndForthEachLink() {
        val back = row(12, sasti, -10_000, "Moved to Rondu", at = 2_000)
        val backFrom = row(13, rondu, 10_000, "Moved from Sasti", at = 2_000)
        assertEquals(
            mapOf(10L to "uid10", 11L to "uid10", 12L to "uid12", 13L to "uid12"),
            links(to, from, back, backFrom)
        )
    }

    @Test fun aReversalSinceOnEitherPersonLeavesTheMove() {
        listOf("Reversed", "Rollback").forEach { note ->
            assertLeft(to, from, row(12, rondu, 10_000, note, at = 2_000))
            assertLeft(to, from, row(12, sasti, -10_000, note, at = 2_000))
        }
    }

    @Test fun aReversalBeforeTheMoveOrOnSomeoneElseDoesNotMatter() {
        assertLinked(to, from, row(12, rondu, 10_000, "Reversed", at = 500))
        assertLinked(to, from, row(12, 4, 10_000, "Reversed", at = 2_000))
    }

    private fun converted(amount: Long, code: String, other: Long, otherCode: String, note: String = ""): Array<OldMoveRow> {
        val text = ", ${amountString(amount, code)} as ${amountString(other, otherCode)} at the day's rate$note"
        return arrayOf(
            row(10, rondu, -amount, "Moved to Sasti$text", currency = code),
            row(11, sasti, other, "Moved from Rondu$text", currency = otherCode)
        )
    }

    @Test fun aConvertedPairLinksWhenTheFiguresAreItsAmounts() {
        assertLinked(*converted(85_000, "INR", 921, "USD"))
        assertLinked(*converted(1_23_45_678_50, "INR", 1_234_567_05, "USD", ": the flat"))
        assertLinked(*converted(60_000, "INR", 105_000, "JPY"))
        assertLinked(*converted(10_000, "USD", 36_725, "AED"))
        assertLinked(*converted(10_000, "CHF", 95_00, "EUR"))
    }

    @Test fun aConvertedPairWhoseAmountsAreNotItsFiguresIsLeft() {
        val (a, b) = converted(85_000, "INR", 921, "USD")
        assertLeft(a, b.copy(amountMinor = 922))
        assertLeft(a.copy(amountMinor = -85_001), b)
        assertLeft(a, b.copy(amountMinor = -921))
    }

    /** Moved in one currency, and one of them has changed currency since. */
    @Test fun twoCurrenciesWithNoConversionInTheNoteAreLeft() =
        assertLeft(to, from.copy(currency = "USD", amountMinor = 119))
}
