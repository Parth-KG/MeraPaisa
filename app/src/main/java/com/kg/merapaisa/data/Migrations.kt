package com.kg.merapaisa.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * 3 -> 4. Money becomes Long minor units, currency becomes an ISO 4217 code, and the stored
 * `balance` column is dropped in favour of summing the transaction rows.
 *
 * Dropping the column is only safe if the sum already equals it, and for this ledger it often
 * does not: balances were written directly before transactions were logged, and currency
 * conversion rewrote balances without recording anything. So before the column goes, every
 * person whose rows do not add up to their stored balance gets one reconciling entry for
 * exactly the difference, dated just before their earliest transaction. Nobody's balance moves.
 */
val MIGRATION_3_4 = object : Migration(3, 4) {

    override fun migrate(db: SupportSQLiteDatabase) {
        val now = System.currentTimeMillis()

        // 1. transactions.amount (REAL major units) -> amountMinor (INTEGER hundredths).
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `transactions_new` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`personId` INTEGER NOT NULL, " +
                "`amountMinor` INTEGER NOT NULL, " +
                "`timestamp` INTEGER NOT NULL, " +
                "`note` TEXT NOT NULL)"
        )
        db.execSQL(
            "INSERT INTO `transactions_new` (`id`, `personId`, `amountMinor`, `timestamp`, `note`) " +
                "SELECT `id`, `personId`, CAST(ROUND(`amount` * 100) AS INTEGER), `timestamp`, `note` " +
                "FROM `transactions`"
        )
        db.execSQL("DROP TABLE `transactions`")
        db.execSQL("ALTER TABLE `transactions_new` RENAME TO `transactions`")

        // 2. Reconcile every stored balance against its rows, while the column still exists.
        //    Staged in a temp table so the INSERT never reads the table it is writing to.
        db.execSQL(
            "CREATE TEMP TABLE `balance_reconciliation` AS " +
                "SELECT p.`id` AS `personId`, " +
                "CAST(ROUND(p.`balance` * 100) AS INTEGER) - " +
                "COALESCE((SELECT SUM(t.`amountMinor`) FROM `transactions` t WHERE t.`personId` = p.`id`), 0) AS `difference`, " +
                "COALESCE((SELECT MIN(t.`timestamp`) FROM `transactions` t WHERE t.`personId` = p.`id`) - 1, $now) AS `timestamp` " +
                "FROM `persons` p"
        )
        db.execSQL(
            "INSERT INTO `transactions` (`personId`, `amountMinor`, `timestamp`, `note`) " +
                "SELECT `personId`, `difference`, `timestamp`, 'Opening balance' " +
                "FROM `balance_reconciliation` WHERE `difference` != 0"
        )
        db.execSQL("DROP TABLE `balance_reconciliation`")

        // 3. persons: drop `balance`, and store the currency as a code rather than a symbol.
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `persons_new` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`name` TEXT NOT NULL, " +
                "`pfpType` TEXT NOT NULL, " +
                "`pfpValue` TEXT NOT NULL, " +
                "`pfpColor` TEXT NOT NULL, " +
                "`sortOrder` INTEGER NOT NULL, " +
                "`isSettled` INTEGER NOT NULL, " +
                "`currency` TEXT NOT NULL)"
        )
        db.execSQL(
            "INSERT INTO `persons_new` " +
                "(`id`, `name`, `pfpType`, `pfpValue`, `pfpColor`, `sortOrder`, `isSettled`, `currency`) " +
                "SELECT `id`, `name`, `pfpType`, `pfpValue`, `pfpColor`, `sortOrder`, `isSettled`, " +
                "CASE `currency` " +
                "WHEN '₹' THEN 'INR' " +
                "WHEN '$' THEN 'USD' " +
                "WHEN '€' THEN 'EUR' " +
                "WHEN '£' THEN 'GBP' " +
                "WHEN '¥' THEN 'JPY' " +
                "ELSE `currency` END " +
                "FROM `persons`"
        )
        db.execSQL("DROP TABLE `persons`")
        db.execSQL("ALTER TABLE `persons_new` RENAME TO `persons`")
    }
}

/**
 * 4 -> 5. Adds an index on transactions.personId and a cascading foreign key to persons.
 *
 * Nothing enforced that relationship before, so the table may already hold rows pointing at a
 * person who no longer exists. Those rows are counted by no balance and shown in no history.
 * They are invisible, and SQLite would refuse to apply the foreign key while they are present.
 * So they are deleted first, before the constrained table is built.
 */
val MIGRATION_4_5 = object : Migration(4, 5) {

    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "DELETE FROM `transactions` " +
                "WHERE `personId` NOT IN (SELECT `id` FROM `persons`)"
        )

        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `transactions_new` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`personId` INTEGER NOT NULL, " +
                "`amountMinor` INTEGER NOT NULL, " +
                "`timestamp` INTEGER NOT NULL, " +
                "`note` TEXT NOT NULL, " +
                "FOREIGN KEY(`personId`) REFERENCES `persons`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE )"
        )
        db.execSQL(
            "INSERT INTO `transactions_new` (`id`, `personId`, `amountMinor`, `timestamp`, `note`) " +
                "SELECT `id`, `personId`, `amountMinor`, `timestamp`, `note` FROM `transactions`"
        )
        db.execSQL("DROP TABLE `transactions`")
        db.execSQL("ALTER TABLE `transactions_new` RENAME TO `transactions`")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_transactions_personId` ON `transactions` (`personId`)")
    }
}

/**
 * 5 -> 6. Groups.
 *
 * Adds `isSelf` to persons and creates the one row that is you. Until now "You" was a -1L
 * sentinel invented inside the split screen, which meant you could not be a group member, be
 * owed money by the group, or appear in a settle-up. Being a real row fixes all three.
 *
 * The self row is hidden from the people list, so nobody gains a mysterious extra contact.
 */
val MIGRATION_5_6 = object : Migration(5, 6) {

    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `persons` ADD COLUMN `isSelf` INTEGER NOT NULL DEFAULT 0")
        db.execSQL(
            "INSERT INTO `persons` (`name`, `pfpType`, `pfpValue`, `pfpColor`, `sortOrder`, `isSettled`, `currency`, `isSelf`) " +
                "VALUES ('You', 'initials', 'You', '#4CAF50', -1, 0, 'INR', 1)"
        )

        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `expense_groups` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`name` TEXT NOT NULL, " +
                "`currency` TEXT NOT NULL, " +
                "`createdAt` INTEGER NOT NULL, " +
                "`archived` INTEGER NOT NULL)"
        )

        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `group_members` (" +
                "`groupId` INTEGER NOT NULL, " +
                "`personId` INTEGER NOT NULL, " +
                "PRIMARY KEY(`groupId`, `personId`), " +
                "FOREIGN KEY(`groupId`) REFERENCES `expense_groups`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , " +
                "FOREIGN KEY(`personId`) REFERENCES `persons`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_group_members_personId` ON `group_members` (`personId`)")

        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `expenses` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`groupId` INTEGER NOT NULL, " +
                "`description` TEXT NOT NULL, " +
                "`amountMinor` INTEGER NOT NULL, " +
                "`paidByPersonId` INTEGER NOT NULL, " +
                "`timestamp` INTEGER NOT NULL, " +
                "FOREIGN KEY(`groupId`) REFERENCES `expense_groups`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , " +
                "FOREIGN KEY(`paidByPersonId`) REFERENCES `persons`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_expenses_groupId` ON `expenses` (`groupId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_expenses_paidByPersonId` ON `expenses` (`paidByPersonId`)")

        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `expense_shares` (" +
                "`expenseId` INTEGER NOT NULL, " +
                "`personId` INTEGER NOT NULL, " +
                "`shareMinor` INTEGER NOT NULL, " +
                "PRIMARY KEY(`expenseId`, `personId`), " +
                "FOREIGN KEY(`expenseId`) REFERENCES `expenses`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , " +
                "FOREIGN KEY(`personId`) REFERENCES `persons`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_expense_shares_personId` ON `expense_shares` (`personId`)")
    }
}

/**
 * 6 -> 7. Two-sided ledger over share links.
 *
 * Adds the table that makes applying a link idempotent, and a per-person watermark recording
 * where the last share got to so the next one carries only what is new.
 *
 * `lastSharedAt` defaults to 0 rather than to now. An existing install has never shared anything,
 * so its first link should offer the whole history. Defaulting to the current time would silently
 * send an empty payload and look like the feature was broken.
 *
 * Note the absent foreign key on `applied_payloads.personId`: see [AppliedPayload] for why a
 * cascade here would let a forwarded link apply twice.
 */
val MIGRATION_6_7 = object : Migration(6, 7) {

    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `persons` ADD COLUMN `lastSharedAt` INTEGER NOT NULL DEFAULT 0")

        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `applied_payloads` (" +
                "`payloadId` TEXT NOT NULL, " +
                "`appliedAt` INTEGER NOT NULL, " +
                "`personId` INTEGER NOT NULL, " +
                "`senderName` TEXT NOT NULL, " +
                "`entryCount` INTEGER NOT NULL, " +
                "`netMinor` INTEGER NOT NULL, " +
                "PRIMARY KEY(`payloadId`))"
        )
    }
}

/**
 * 7 -> 8. How a group's settle-up is worked out, and telling a repayment from a purchase.
 *
 * `simplifyDebts` defaults to 1 because that is what every existing group has been doing since
 * groups shipped: `settleUp` has always netted positions down to the fewest payments. Defaulting
 * to 0 would silently change the plan shown for every group that already exists.
 *
 * `isSettlement` is backfilled from the description, which is the only signal older rows carry.
 * `recordTransfer` has always written exactly "Settlement", so the match is reliable for rows this
 * app produced, and a real expense somebody happened to name "Settlement" being reclassified is a
 * cosmetic misfiling, not an arithmetic one. The flag changes how a row is displayed, never how it
 * is counted.
 */
val MIGRATION_7_8 = object : Migration(7, 8) {

    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `expense_groups` ADD COLUMN `simplifyDebts` INTEGER NOT NULL DEFAULT 1")
        db.execSQL("ALTER TABLE `expenses` ADD COLUMN `isSettlement` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("UPDATE `expenses` SET `isSettlement` = 1 WHERE `description` = 'Settlement'")
    }
}

/**
 * 8 -> 9. Stable entry ids, and where an entry came from. What makes reconcile possible.
 *
 * Until now the only name an entry had was its local autoincrement id, which is a different number
 * on each phone for the same debt. Two ledgers could disagree (an amount edited on one side, an
 * entry deleted on the other), and there was no way to line them up and say so. `uid` gives both
 * sides one name for the same debt; see [Transaction.uid].
 *
 * Existing rows are given a random uid each rather than one derived from their contents. Deriving
 * it would be reproducible across phones, which sounds useful and is exactly wrong: two people who
 * both recorded "Chai 20" on the same afternoon would mint the same uid for two genuinely
 * different debts, and reconcile would then offer to merge them. `randomblob(8)` is SQLite's own
 * CSPRNG, so this needs no round trip through Kotlin: the whole back-fill is one statement.
 *
 * `fromShare` is 0 for every existing row, and that is the honest answer rather than a convenient
 * one. Entries imported before v2.5 are indistinguishable from typed ones now, so they are treated
 * as yours: reconcile will never offer to delete them on the sender's say-so. It will offer to
 * update one whose uid matches, which is safe, because that only ever happens after a v2 payload
 * has taught both sides the same uid.
 */
val MIGRATION_8_9 = object : Migration(8, 9) {

    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `transactions` ADD COLUMN `uid` TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE `transactions` ADD COLUMN `fromShare` INTEGER NOT NULL DEFAULT 0")
        // Per row, not per statement: randomblob is re-evaluated for each one.
        db.execSQL("UPDATE `transactions` SET `uid` = lower(hex(randomblob(8)))")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_transactions_uid` ON `transactions` (`uid`)")
    }
}

/**
 * v10: `retired_uids`, the uids this phone removed on purpose. Clearing a history or deleting an
 * entry dropped the uid a link matches on, so the other phone's next full link brought the entry
 * back as new and counted it twice. See [RetiredUid]. Nothing to backfill: uids removed before
 * this version are gone, and the import screen's date check still covers those.
 */
val MIGRATION_9_10 = object : Migration(9, 10) {

    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `retired_uids` (`personId` INTEGER NOT NULL, " +
                "`uid` TEXT NOT NULL, `reason` TEXT NOT NULL, `retiredAt` INTEGER NOT NULL, " +
                "PRIMARY KEY(`personId`, `uid`), FOREIGN KEY(`personId`) REFERENCES `persons`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE )"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_retired_uids_personId` ON `retired_uids` (`personId`)")
    }
}

/**
 * v11: the UPI mark (v3.6.0).
 *
 *  - `transactions.paidByUpi`, the mark on an entry recorded from Show QR's "Record"; every entry
 *    before this version is false.
 *
 * One column added and no row rewritten, so every balance comes through as it was. `isSettled`
 * stays (Parth, 14 Nov 2026); it goes later in a release of its own.
 */
val MIGRATION_10_11 = object : Migration(10, 11) {

    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `transactions` ADD COLUMN `paidByUpi` INTEGER NOT NULL DEFAULT 0")
    }
}

/**
 * v12 (v3.7.1): `persons.isSettled` goes. Nothing has read it since v3.3.1, which put a person on
 * Even by their balance alone; it was only written, and a stored flag that can disagree with the
 * balance it describes is a second copy of the truth.
 *
 * SQLite drops a column only from 3.35, which is Android 14 on, so the table is rebuilt the way
 * MIGRATION_3_4 rebuilt it, on every version alike. Room turns foreign keys on only once the
 * database is open, after migrating, so dropping the old table does not cascade into the tables
 * that point at it: every entry, membership, share and retired uid keeps its person. Ids are copied
 * as they are, and the table's AUTOINCREMENT counter is carried over, so a person added later never
 * gets the id of someone deleted before (applied update links name people by id with no key).
 */
val MIGRATION_11_12 = object : Migration(11, 12) {

    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TEMP TABLE `persons_seq` AS SELECT `seq` FROM `sqlite_sequence` WHERE `name` = 'persons'")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `persons_new` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`name` TEXT NOT NULL, " +
                "`pfpType` TEXT NOT NULL, " +
                "`pfpValue` TEXT NOT NULL, " +
                "`pfpColor` TEXT NOT NULL, " +
                "`sortOrder` INTEGER NOT NULL, " +
                "`currency` TEXT NOT NULL, " +
                "`isSelf` INTEGER NOT NULL, " +
                "`lastSharedAt` INTEGER NOT NULL)"
        )
        db.execSQL(
            "INSERT INTO `persons_new` " +
                "(`id`, `name`, `pfpType`, `pfpValue`, `pfpColor`, `sortOrder`, `currency`, `isSelf`, `lastSharedAt`) " +
                "SELECT `id`, `name`, `pfpType`, `pfpValue`, `pfpColor`, `sortOrder`, `currency`, `isSelf`, `lastSharedAt` " +
                "FROM `persons`"
        )
        db.execSQL("DROP TABLE `persons`")
        db.execSQL("ALTER TABLE `persons_new` RENAME TO `persons`")
        db.execSQL(
            "UPDATE `sqlite_sequence` SET `seq` = MAX(`seq`, COALESCE((SELECT `seq` FROM `persons_seq`), 0)) " +
                "WHERE `name` = 'persons'"
        )
        db.execSQL(
            "INSERT INTO `sqlite_sequence` (`name`, `seq`) SELECT 'persons', `seq` FROM `persons_seq` " +
                "WHERE NOT EXISTS (SELECT 1 FROM `sqlite_sequence` WHERE `name` = 'persons')"
        )
        db.execSQL("DROP TABLE `persons_seq`")
    }
}

/**
 * v13 (v3.9.1): `transactions.moveId`, which ties the two halves of a move together.
 *
 * One column and its index, then the moves already in the ledger, linked only where the match is
 * exact (see [matchOldMoves]). Nothing but the new column is written, so every balance comes through
 * as it was, and a move that is not matched behaves as it always has.
 */
val MIGRATION_12_13 = object : Migration(12, 13) {

    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `transactions` ADD COLUMN `moveId` TEXT NOT NULL DEFAULT ''")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_transactions_moveId` ON `transactions` (`moveId`)")

        val rows = mutableListOf<OldMoveRow>()
        db.query(
            "SELECT t.`id`, t.`personId`, p.`name`, p.`currency`, p.`isSelf`, t.`amountMinor`, " +
                "t.`timestamp`, t.`note`, t.`uid`, t.`fromShare` " +
                "FROM `transactions` t JOIN `persons` p ON p.`id` = t.`personId` " +
                "WHERE t.`note` LIKE 'Moved to %' OR t.`note` LIKE 'Moved from %' " +
                "OR t.`note` LIKE 'Reversed%' OR t.`note` LIKE 'Rollback%'"
        ).use { c ->
            while (c.moveToNext()) {
                rows += OldMoveRow(
                    id = c.getLong(0),
                    personId = c.getLong(1),
                    personName = c.getString(2),
                    currency = c.getString(3),
                    isSelf = c.getInt(4) != 0,
                    amountMinor = c.getLong(5),
                    timestamp = c.getLong(6),
                    note = c.getString(7),
                    uid = c.getString(8),
                    fromShare = c.getInt(9) != 0
                )
            }
        }
        matchOldMoves(rows).forEach { (id, moveId) ->
            db.execSQL("UPDATE `transactions` SET `moveId` = ? WHERE `id` = ?", arrayOf<Any>(moveId, id))
        }
    }
}

/**
 * v14 (v4.0.0): a lasting id for every person, group and expense, and the tables two connected phones
 * need. See [Person.uid] and `sync/store/SyncTables.kt`.
 *
 * The columns and their indexes are added in place and every old row gets an id of its own, as
 * [MIGRATION_8_9] did for entries. `transactions` isn't touched, so no balance can move. The new
 * tables start empty and stay so until someone connects.
 */
val MIGRATION_13_14 = object : Migration(13, 14) {

    override fun migrate(db: SupportSQLiteDatabase) {
        listOf("persons", "expense_groups", "expenses").forEach { table ->
            db.execSQL("ALTER TABLE `$table` ADD COLUMN `uid` TEXT NOT NULL DEFAULT ''")
            // Per row, not per statement: randomblob is re-evaluated for each one.
            db.execSQL("UPDATE `$table` SET `uid` = lower(hex(randomblob(8)))")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_${table}_uid` ON `$table` (`uid`)")
        }

        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `sync_channels` (" +
                "`channelId` TEXT NOT NULL, `personId` INTEGER, `personUid` TEXT NOT NULL, " +
                "`inviter` INTEGER NOT NULL, `stage` TEXT NOT NULL, `peerDeviceId` TEXT NOT NULL, " +
                "`peerSignKey` TEXT NOT NULL, `peerName` TEXT NOT NULL, `currency` TEXT NOT NULL, " +
                "`wrappedKey` TEXT NOT NULL, `cursorSeq` INTEGER NOT NULL, `startSeq` INTEGER NOT NULL, " +
                "`sentCount` INTEGER NOT NULL, `peerCount` INTEGER NOT NULL, `tallies` TEXT NOT NULL, " +
                "`wantsCompare` INTEGER NOT NULL, `comparedAt` INTEGER NOT NULL, `newer` INTEGER NOT NULL, " +
                "`notify` INTEGER NOT NULL, " +
                "`createdAt` INTEGER NOT NULL, `lastHeardAt` INTEGER NOT NULL, PRIMARY KEY(`channelId`), " +
                "FOREIGN KEY(`personId`) REFERENCES `persons`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL)"
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_sync_channels_personId` ON `sync_channels` (`personId`)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `sync_entries` (" +
                "`channelId` TEXT NOT NULL, `uid` TEXT NOT NULL, `localUid` TEXT NOT NULL, " +
                "`version` INTEGER NOT NULL, `amountMinor` INTEGER NOT NULL, " +
                "`note` TEXT NOT NULL, `kind` TEXT NOT NULL, " +
                "`hub` INTEGER NOT NULL, `deleted` INTEGER NOT NULL, PRIMARY KEY(`channelId`, `uid`), " +
                "FOREIGN KEY(`channelId`) REFERENCES `sync_channels`(`channelId`) ON UPDATE NO ACTION ON DELETE CASCADE)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `sync_marks` (" +
                "`channelId` TEXT NOT NULL, `localUid` TEXT NOT NULL, `mark` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                "PRIMARY KEY(`channelId`, `localUid`), " +
                "FOREIGN KEY(`channelId`) REFERENCES `sync_channels`(`channelId`) ON UPDATE NO ACTION ON DELETE CASCADE)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `sync_changes` (" +
                "`changeId` TEXT NOT NULL, `channelId` TEXT NOT NULL, `what` TEXT NOT NULL, " +
                "`mine` INTEGER NOT NULL, `state` TEXT NOT NULL, `decider` TEXT NOT NULL, " +
                "`others` INTEGER NOT NULL, `covers` TEXT NOT NULL, " +
                "`seq` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `endedAt` INTEGER NOT NULL, " +
                "PRIMARY KEY(`changeId`, `channelId`), " +
                "FOREIGN KEY(`channelId`) REFERENCES `sync_channels`(`channelId`) ON UPDATE NO ACTION ON DELETE CASCADE)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_changes_channelId` ON `sync_changes` (`channelId`)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `sync_change_lines` (" +
                "`changeId` TEXT NOT NULL, `channelId` TEXT NOT NULL, `line` INTEGER NOT NULL, " +
                "`personId` INTEGER, `uid` TEXT NOT NULL, `localUid` TEXT NOT NULL, " +
                "`baseVersion` INTEGER NOT NULL, `remove` INTEGER NOT NULL, `closing` INTEGER NOT NULL, " +
                "`amountMinor` INTEGER NOT NULL, `timestamp` INTEGER, `note` TEXT, `sentNote` TEXT, " +
                "`kind` TEXT NOT NULL, `moveId` TEXT NOT NULL, `paidByUpi` INTEGER NOT NULL, " +
                "`groupPayment` TEXT NOT NULL, PRIMARY KEY(`changeId`, `channelId`, `line`), " +
                "FOREIGN KEY(`personId`) REFERENCES `persons`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_change_lines_personId` ON `sync_change_lines` (`personId`)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `sync_history` (" +
                "`channelId` TEXT NOT NULL, `mine` INTEGER NOT NULL, `part` INTEGER NOT NULL, " +
                "`parts` INTEGER NOT NULL, `startSeq` INTEGER NOT NULL, `body` TEXT NOT NULL, " +
                "PRIMARY KEY(`channelId`, `mine`, `part`), " +
                "FOREIGN KEY(`channelId`) REFERENCES `sync_channels`(`channelId`) ON UPDATE NO ACTION ON DELETE CASCADE)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `sync_outbox` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `channelId` TEXT NOT NULL, " +
                "`envelopeId` TEXT NOT NULL, `body` TEXT NOT NULL, `urgent` INTEGER NOT NULL, " +
                "`number` INTEGER NOT NULL, `tally` TEXT NOT NULL, `attempts` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, " +
                "FOREIGN KEY(`channelId`) REFERENCES `sync_channels`(`channelId`) ON UPDATE NO ACTION ON DELETE CASCADE)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_outbox_channelId` ON `sync_outbox` (`channelId`)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_sync_outbox_envelopeId` ON `sync_outbox` (`envelopeId`)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `sync_invites` (" +
                "`inviteId` TEXT NOT NULL, `mine` INTEGER NOT NULL, `personId` INTEGER NOT NULL, " +
                "`kind` TEXT NOT NULL, `state` TEXT NOT NULL, `channelId` TEXT NOT NULL, " +
                "`wrappedSecret` TEXT NOT NULL, `peer` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, " +
                "`expiresAt` INTEGER NOT NULL, PRIMARY KEY(`inviteId`), " +
                "FOREIGN KEY(`personId`) REFERENCES `persons`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_invites_personId` ON `sync_invites` (`personId`)")
    }
}

/**
 * Anything a connected person does counts at once and can be disputed, where it used to wait for a yes.
 * So what the two phones share is kept differently. Nobody could connect before this, which leaves
 * every one of these tables empty, and they are made again instead of being changed.
 */
val MIGRATION_14_15 = object : Migration(14, 15) {

    override fun migrate(db: SupportSQLiteDatabase) {
        // The ones that point at sync_channels go before it.
        listOf("sync_change_lines", "sync_changes", "sync_entries", "sync_marks", "sync_history", "sync_outbox", "sync_channels")
            .forEach { db.execSQL("DROP TABLE IF EXISTS `$it`") }

        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `sync_channels` (" +
                "`channelId` TEXT NOT NULL, `personId` INTEGER, `personUid` TEXT NOT NULL, " +
                "`inviter` INTEGER NOT NULL, `stage` TEXT NOT NULL, `peerDeviceId` TEXT NOT NULL, " +
                "`peerSignKey` TEXT NOT NULL, `peerName` TEXT NOT NULL, `currency` TEXT NOT NULL, " +
                "`wrappedKey` TEXT NOT NULL, `cursorSeq` INTEGER NOT NULL, `startSeq` INTEGER NOT NULL, " +
                "`sentCount` INTEGER NOT NULL, `peerCount` INTEGER NOT NULL, `tallies` TEXT NOT NULL, " +
                "`wantsCompare` INTEGER NOT NULL, `comparedAt` INTEGER NOT NULL, " +
                "`squaredByMe` INTEGER NOT NULL, `squaredByThem` INTEGER NOT NULL, `fresh` TEXT NOT NULL, " +
                "`newer` INTEGER NOT NULL, `notify` INTEGER NOT NULL, " +
                "`createdAt` INTEGER NOT NULL, `lastHeardAt` INTEGER NOT NULL, PRIMARY KEY(`channelId`), " +
                "FOREIGN KEY(`personId`) REFERENCES `persons`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL)"
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_sync_channels_personId` ON `sync_channels` (`personId`)")
        val ofChannel = "FOREIGN KEY(`channelId`) REFERENCES `sync_channels`(`channelId`) ON UPDATE NO ACTION ON DELETE CASCADE"
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `sync_entries` (" +
                "`channelId` TEXT NOT NULL, `uid` TEXT NOT NULL, `localUid` TEXT NOT NULL, `kind` TEXT NOT NULL, " +
                "`maker` TEXT NOT NULL, `version` TEXT NOT NULL, `before` TEXT NOT NULL, `dispute` TEXT NOT NULL, " +
                "`fixed` INTEGER NOT NULL, `held` INTEGER, `touchedByMe` INTEGER NOT NULL, `touchedByThem` INTEGER NOT NULL, " +
                "`turn` TEXT NOT NULL, `closing` TEXT NOT NULL, `closes` TEXT NOT NULL, `payment` TEXT NOT NULL, " +
                "PRIMARY KEY(`channelId`, `uid`), $ofChannel)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `sync_offers` (" +
                "`channelId` TEXT NOT NULL, `offerId` TEXT NOT NULL, `mine` INTEGER NOT NULL, `uid` TEXT NOT NULL, " +
                "`row` TEXT NOT NULL, `words` TEXT NOT NULL, `state` TEXT NOT NULL, `seq` INTEGER NOT NULL, " +
                "PRIMARY KEY(`channelId`, `offerId`), $ofChannel)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `sync_undone` (" +
                "`channelId` TEXT NOT NULL, `changeId` TEXT NOT NULL, `what` TEXT NOT NULL, `uid` TEXT NOT NULL, " +
                "`at` INTEGER NOT NULL, PRIMARY KEY(`channelId`, `changeId`), $ofChannel)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `sync_aside` (" +
                "`uid` TEXT NOT NULL, `personId` INTEGER NOT NULL, `turn` TEXT NOT NULL, `row` TEXT NOT NULL, PRIMARY KEY(`uid`), " +
                "FOREIGN KEY(`personId`) REFERENCES `persons`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_aside_personId` ON `sync_aside` (`personId`)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `sync_marks` (" +
                "`channelId` TEXT NOT NULL, `localUid` TEXT NOT NULL, `mark` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                "PRIMARY KEY(`channelId`, `localUid`), $ofChannel)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `sync_history` (" +
                "`channelId` TEXT NOT NULL, `mine` INTEGER NOT NULL, `part` INTEGER NOT NULL, " +
                "`parts` INTEGER NOT NULL, `startSeq` INTEGER NOT NULL, `body` TEXT NOT NULL, " +
                "PRIMARY KEY(`channelId`, `mine`, `part`), $ofChannel)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `sync_outbox` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `channelId` TEXT NOT NULL, " +
                "`envelopeId` TEXT NOT NULL, `body` TEXT NOT NULL, `own` TEXT NOT NULL, `taken` INTEGER NOT NULL, " +
                "`urgent` INTEGER NOT NULL, `number` INTEGER NOT NULL, `tally` TEXT NOT NULL, " +
                "`attempts` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, $ofChannel)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_outbox_channelId` ON `sync_outbox` (`channelId`)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_sync_outbox_envelopeId` ON `sync_outbox` (`envelopeId`)")
    }
}

/**
 * An entry that only one of two connected people had used to wait for the other one's yes. Now it counts on
 * both phones, where either can dispute it. The two compare once more, which sees to any that were waiting.
 */
val MIGRATION_15_16 = object : Migration(15, 16) {

    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("DROP TABLE IF EXISTS `sync_offers`")
        db.execSQL("DELETE FROM `sync_outbox` WHERE `body` LIKE '%\"t\":\"answer\"%' OR `body` LIKE '%\"what\":\"offer\"%'")
        db.execSQL("DELETE FROM `sync_undone` WHERE `what` = 'offer'")
        db.execSQL("ALTER TABLE `sync_channels` ADD COLUMN `compared` TEXT NOT NULL DEFAULT ''")
        db.execSQL("UPDATE `sync_channels` SET `wantsCompare` = 1, `comparedAt` = 0 WHERE `stage` = 'Active'")
    }
}
