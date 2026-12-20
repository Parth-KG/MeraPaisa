package com.kg.merapaisa.sync.store

import com.kg.merapaisa.sync.rules.Compared
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What a comparing did is read once, so it has to come back from the database as it went in. */
class ComparedTest {

    @Test
    fun `each number comes back in its own place`() {
        val did = Compared(matched = 12, theirs = 3, mine = 2, keptHere = 4, keptThere = 5, gone = 1)
        assertEquals(did, readCompared(writeCompared(did)))
    }

    @Test
    fun `nothing to read is kept as nothing`() {
        assertEquals("", writeCompared(null))
        assertNull(readCompared(""))
    }
}
