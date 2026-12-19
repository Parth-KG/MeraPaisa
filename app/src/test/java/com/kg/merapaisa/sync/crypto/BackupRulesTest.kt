package com.kg.merapaisa.sync.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** This phone's keys must never be in Android's backup or go to a new phone with it. */
class BackupRulesTest {

    @Test
    fun `only the ledger and the app's files are backed up`() {
        for ((name, places) in listOf("backup_rules" to 1, "data_extraction_rules" to 2)) {
            val file = listOf(File("src/main/res/xml/$name.xml"), File("app/src/main/res/xml/$name.xml")).first { it.isFile }
            val includes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("include")
            val domains = (0 until includes.length).map { includes.item(it).attributes.getNamedItem("domain").nodeValue }
            assertEquals(name, List(places) { listOf("database", "file") }.flatten(), domains)
        }
    }

    /** Both are in the backup, so neither may ever hold a key. */
    @Test
    fun `the keys are kept in neither of them`() {
        val source = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
            .resolve("com/kg/merapaisa/sync/crypto/KeyVault.kt").readText()
        assertTrue(source.contains(".withSharedPref(context, name, PREFS)"))
        assertEquals("mp_sync_keys", KeyVault.PREFS)
    }
}
