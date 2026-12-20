package com.kg.merapaisa.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The exported schema JSON under app/schemas is the baseline that every migration is
 * validated against. If it is deleted, or a schema change lands without a new version
 * file, migration tests silently lose their reference point, so guard it here.
 */
class ExportedSchemaTest {

    @Test
    fun version3SchemaIsCommittedUnchanged() {
        val json = readSchema(3)
        assertTrue("schema 3.json does not declare version 3", json.contains("\"version\": 3"))
        assertTrue(
            "schema 3 identity hash changed: v3 is frozen history, do not regenerate it",
            json.contains("\"identityHash\": \"7832b63c7294206c6a0df305a2bf54dc\"")
        )
        assertTrue("v3 persons should still carry the old balance column", json.contains("\"columnName\": \"balance\""))
    }

    @Test
    fun version4SchemaIsCommittedAndHasTheMinorUnitLedger() {
        val json = readSchema(4)
        assertTrue("schema 4.json does not declare version 4", json.contains("\"version\": 4"))
        assertTrue(
            "schema 4 identity hash changed: regenerate and commit a new version instead",
            json.contains("\"identityHash\": \"b59b0ce14101d0a8a004f49a30bbfe7c\"")
        )
        assertTrue("transactions should store amountMinor", json.contains("\"columnName\": \"amountMinor\""))
        assertTrue("amountMinor should be an INTEGER column", json.contains("\"affinity\": \"INTEGER\""))
        assertTrue(
            "persons should no longer carry a stored balance",
            !json.contains("\"columnName\": \"balance\"")
        )
    }

    @Test
    fun version5SchemaIndexesAndConstrainsTheLedger() {
        val json = readSchema(5)
        assertTrue("schema 5.json does not declare version 5", json.contains("\"version\": 5"))
        assertTrue(
            "schema 5 identity hash changed: regenerate and commit a new version instead",
            json.contains("\"identityHash\": \"d1de031b67b22ca90b2191074cd3661e\"")
        )
        assertTrue(
            "every balance is a SUM filtered by personId, so it must be indexed",
            json.contains("index_transactions_personId")
        )
        assertTrue(
            "an orphaned transaction should be impossible, not merely unlikely",
            json.contains("\"onDelete\": \"CASCADE\"")
        )
    }

    @Test
    fun version11SchemaAddsOnlyTheUpiMark() {
        val json = readSchema(11)
        assertTrue("schema 11.json does not declare version 11", json.contains("\"version\": 11"))
        assertTrue(
            "schema 11 identity hash changed: regenerate and commit a new version instead",
            json.contains("\"identityHash\": \"64a3cdce1a0439ed0d96594a38301acf\"")
        )
        assertTrue("entries should carry the UPI mark", json.contains("\"columnName\": \"paidByUpi\""))
        assertFalse("people carry no UPI ID (cut 15 Nov 2026)", json.contains("\"columnName\": \"upiId\""))
        assertFalse("no questions table (cut 15 Nov 2026)", json.contains("payment_questions"))
        assertTrue("isSettled stays in v11 (Parth, 14 Nov 2026)", json.contains("\"columnName\": \"isSettled\""))
    }

    @Test
    fun version13SchemaLinksTheHalvesOfAMove() {
        val json = readSchema(13)
        assertTrue("schema 13.json does not declare version 13", json.contains("\"version\": 13"))
        assertTrue(
            "schema 13 identity hash changed: regenerate and commit a new version instead",
            json.contains("\"identityHash\": \"66e3efe28923b49477e780f6bda3fbe5\"")
        )
        assertTrue("entries carry the move they belong to", json.contains("\"columnName\": \"moveId\""))
        assertTrue("and are found by it", json.contains("index_transactions_moveId"))
    }

    @Test
    fun version12SchemaDropsOnlyTheSettledFlag() {
        val json = readSchema(12)
        assertTrue("schema 12.json does not declare version 12", json.contains("\"version\": 12"))
        assertTrue(
            "schema 12 identity hash changed: regenerate and commit a new version instead",
            json.contains("\"identityHash\": \"8c782b496ed9d35e2660bc4ffaed50e0\"")
        )
        assertFalse("isSettled goes in v12 (v3.7.1)", json.contains("\"columnName\": \"isSettled\""))
        assertTrue("the UPI mark stays", json.contains("\"columnName\": \"paidByUpi\""))
        assertTrue("people keep lastSharedAt", json.contains("\"columnName\": \"lastSharedAt\""))
    }

    @Test
    fun version14SchemaAddsLastingIdsAndLeavesTheEntriesAlone() {
        val json = readSchema(14)
        assertTrue("schema 14.json does not declare version 14", json.contains("\"version\": 14"))
        assertTrue(
            "schema 14 identity hash changed: regenerate and commit a new version instead",
            json.contains("\"identityHash\": \"2e724816b36248e353c49f071c8ac48b\"")
        )
        listOf("persons", "expense_groups", "expenses").forEach {
            assertTrue("$it should be found by uid", json.contains("index_${it}_uid"))
        }
        assertTrue("a connection outlives its person, for a restore", json.contains("\"onDelete\": \"SET NULL\""))
        // Every balance is a sum over this table, so nothing that waits may ever need a column in it.
        assertEquals(entriesTable(readSchema(13)), entriesTable(json))
    }

    @Test
    fun version15SchemaKeepsWhatIsDisputedOutOfTheEntries() {
        val json = readSchema(15)
        assertTrue("schema 15.json does not declare version 15", json.contains("\"version\": 15"))
        assertTrue(
            "schema 15 identity hash changed: regenerate and commit a new version instead",
            json.contains("\"identityHash\": \"4230e17a487fc6ca0f908752cf4b325d\"")
        )
        listOf("sync_changes", "sync_change_lines").forEach {
            assertFalse("nothing waits for a yes any more", json.contains("\"tableName\": \"$it\""))
        }
        // Every balance is a sum over this table, so a disputed entry can only be outside it.
        assertEquals(entriesTable(readSchema(14)), entriesTable(json))
    }

    @Test
    fun version16SchemaHasNothingThatWaitsForAnAnswer() {
        val json = readSchema(16)
        assertTrue("schema 16.json does not declare version 16", json.contains("\"version\": 16"))
        assertTrue(
            "schema 16 identity hash changed: regenerate and commit a new version instead",
            json.contains("\"identityHash\": \"f78c11eba7dd66c62a7cba2fe7647249\"")
        )
        assertFalse("what only one person has is never asked about", json.contains("\"tableName\": \"sync_offers\""))
        assertTrue("what comparing did is kept until it is read", json.contains("\"columnName\": \"compared\""))
        assertEquals(entriesTable(readSchema(15)), entriesTable(json))
    }

    /** The SQL that makes `transactions`, as a schema file has it. */
    private fun entriesTable(schema: String): String =
        Regex("\"tableName\": \"transactions\",\\s*\"createSql\": \"(.*)\"").find(schema)!!.groupValues[1]

    private fun readSchema(version: Int): String {
        val relative = "schemas/com.kg.merapaisa.data.AppDatabase/$version.json"
        // Unit tests run with the module dir as working dir, but tolerate the repo root too.
        val candidates = listOf(File(relative), File("app/$relative"))
        return candidates.firstOrNull { it.isFile }?.readText()
            ?: throw AssertionError(
                "Exported Room schema $version.json not found. Looked in: " +
                    candidates.joinToString { it.absolutePath }
            )
    }
}
