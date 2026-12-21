package com.kg.merapaisa.data

/**
 * A complete backup of the ledger, and the only thing in this app that can actually restore you.
 *
 * The CSV export is for reading: it opens in a spreadsheet and flattens nicely. It is *not* a
 * backup: it carries people and transactions only, so a CSV round trip silently loses every group,
 * every expense and every share. This format carries all of it, which is why "restore" means this
 * file and not that one.
 *
 * Every table is here, including `applied_payloads` and `retired_uids`. Leave the first out and
 * restoring an old backup would let a share link you had already applied land a second time;
 * leave the second out and a cleared history would take the other phone's entries a second time.
 *
 * Profile photos are here too, from v3.4.0: `pfpValue` is only a path into this phone's private
 * files, so each photo travels as the image itself, in an optional `photo` on its person. The
 * format version stays 1, so v3.3 and older still restore a newer file: they read named fields
 * only, and simply restore those people with initials.
 */

/** Everything in the database, read together. Row ids are kept so the tables still join up. */
data class BackupSnapshot(
    val persons: List<Person>,
    val transactions: List<Transaction>,
    val groups: List<Group>,
    val groupMembers: List<GroupMember>,
    val expenses: List<Expense>,
    val expenseShares: List<ExpenseShare>,
    val appliedPayloads: List<AppliedPayload>,
    /** Uids removed on purpose. Absent from backups written before v10. See [RetiredUid]. */
    val retiredUids: List<RetiredUid> = emptyList(),
    /**
     * Profile photos, by person id, as Base64URL of the saved JPEG. Only people whose photo file
     * could be read are here; absent from backups written before v3.4.0.
     */
    val photos: Map<Long, String> = emptyMap(),
    /**
     * Uids made up while reading, because the file carried none for those entries (a backup written
     * before v2.5, or a CSV). Merge matches entries by uid (v3.7.1), and a uid invented here can
     * never match, so these entries are matched on their contents instead, as before.
     */
    val mintedUids: Set<String> = emptySet()
) {
    val isEmpty: Boolean
        get() = persons.none { !it.isSelf } && transactions.isEmpty() && groups.isEmpty()
}

/** The outcome of reading a backup file, with a distinct arm per sentence the UI has to show. */
sealed interface BackupResult {
    data class Ok(
        val snapshot: BackupSnapshot,
        val exportedAt: Long,
        val appVersion: String
    ) : BackupResult

    /** Valid JSON, but not one of ours. */
    data object NotABackup : BackupResult

    /** Ours, but damaged: truncated by a failed write, or edited into an invalid shape. */
    data object Damaged : BackupResult

    /** A newer format. Refused rather than partially understood. */
    data class TooNew(val version: Int) : BackupResult
}

const val BACKUP_FORMAT = "mera-paisa-backup"

/**
 * Still 1 with photos in the file (v3.4.0). A higher number would make v3.3 and older refuse the
 * file as too new, when they can restore everything in it except the pictures.
 */
const val BACKUP_VERSION = 1

/**
 * The longest `photo` read back. A saved photo is a 256px JPEG, tens of kilobytes; a megabyte of
 * Base64 is far past any of them, and is what a hand-edited or damaged file looks like.
 */
private const val MAX_PHOTO_CHARS = 1_000_000

/** Renders a snapshot as indented JSON. */
fun encodeBackup(snapshot: BackupSnapshot, exportedAt: Long, appVersion: String): String {
    val balances = snapshot.transactions.groupBy { it.personId }.mapValues { (_, t) -> t.sumOf { it.amountMinor } }
    return writeJson(
        jsonObject(
            "format" to BACKUP_FORMAT.json(),
            "version" to BACKUP_VERSION.json(),
            "exportedAt" to exportedAt.json(),
            "appVersion" to appVersion.json(),
            "persons" to jsonArray(snapshot.persons.map { p ->
                val photo = snapshot.photos[p.id]
                // No longer stored (schema 12, v3.7.1) but still written, worked out from the
                // entries: every older version calls a backup without it damaged, and v3.3.0 and
                // older put people on Even by it (Parth, 20 Nov 2026).
                val even = (balances[p.id] ?: 0L) == 0L
                jsonObject(
                    "id" to p.id.json(),
                    "name" to p.name.json(),
                    "pfpType" to p.pfpType.json(),
                    "pfpValue" to p.pfpValue.json(),
                    "pfpColor" to p.pfpColor.json(),
                    "sortOrder" to p.sortOrder.json(),
                    "isSettled" to even.json(),
                    "currency" to p.currency.json(),
                    "isSelf" to p.isSelf.json(),
                    "lastSharedAt" to p.lastSharedAt.json(),
                    // From v4.0.0, on people, groups and expenses. Older versions skip it.
                    "uid" to p.uid.json(),
                    *listOfNotNull(photo?.let { "photo" to it.json() }).toTypedArray()
                )
            }),
            "transactions" to jsonArray(snapshot.transactions.map { t ->
                jsonObject(
                    "id" to t.id.json(),
                    "personId" to t.personId.json(),
                    "amountMinor" to t.amountMinor.json(),
                    "timestamp" to t.timestamp.json(),
                    "note" to t.note.json(),
                    "uid" to t.uid.json(),
                    "fromShare" to t.fromShare.json(),
                    // Optional, from v3.6.0, and only when set: older versions read named keys only
                    // and skip it, and a backup with no UPI payments reads exactly as before.
                    // `moveId` (v3.9.1) the same way, on the entries of a move.
                    *listOfNotNull(
                        if (t.paidByUpi) "paidByUpi" to true.json() else null,
                        if (t.moveId.isNotEmpty()) "moveId" to t.moveId.json() else null
                    ).toTypedArray()
                )
            }),
            "groups" to jsonArray(snapshot.groups.map { g ->
                jsonObject(
                    "id" to g.id.json(),
                    "name" to g.name.json(),
                    "currency" to g.currency.json(),
                    "createdAt" to g.createdAt.json(),
                    "archived" to g.archived.json(),
                    // Missed when the toggle shipped in v2.4, so a restore silently put every
                    // group back to "fewest payments" regardless of what it had been set to.
                    "simplifyDebts" to g.simplifyDebts.json(),
                    "uid" to g.uid.json()
                )
            }),
            "groupMembers" to jsonArray(snapshot.groupMembers.map { m ->
                jsonObject(
                    "groupId" to m.groupId.json(),
                    "personId" to m.personId.json()
                )
            }),
            "expenses" to jsonArray(snapshot.expenses.map { e ->
                jsonObject(
                    "id" to e.id.json(),
                    "groupId" to e.groupId.json(),
                    "description" to e.description.json(),
                    "amountMinor" to e.amountMinor.json(),
                    "paidByPersonId" to e.paidByPersonId.json(),
                    "timestamp" to e.timestamp.json(),
                    // Missed when the flag shipped in v2.4, alongside simplifyDebts. Without it a
                    // restore turned every repayment back into a purchase, putting settlements
                    // back in the expense list, the exact confusion v2.4 existed to end.
                    "isSettlement" to e.isSettlement.json(),
                    "uid" to e.uid.json()
                )
            }),
            "expenseShares" to jsonArray(snapshot.expenseShares.map { s ->
                jsonObject(
                    "expenseId" to s.expenseId.json(),
                    "personId" to s.personId.json(),
                    "shareMinor" to s.shareMinor.json()
                )
            }),
            "appliedPayloads" to jsonArray(snapshot.appliedPayloads.map { a ->
                jsonObject(
                    "payloadId" to a.payloadId.json(),
                    "appliedAt" to a.appliedAt.json(),
                    "personId" to a.personId.json(),
                    "senderName" to a.senderName.json(),
                    "entryCount" to a.entryCount.json(),
                    "netMinor" to a.netMinor.json()
                )
            }),
            "retiredUids" to jsonArray(snapshot.retiredUids.map { r ->
                jsonObject(
                    "personId" to r.personId.json(),
                    "uid" to r.uid.json(),
                    "reason" to r.reason.json(),
                    "retiredAt" to r.retiredAt.json()
                )
            })
        )
    )
}

/**
 * Reads a backup file back.
 *
 * Strict throughout: a missing or wrongly-typed field fails the whole file rather than defaulting.
 * A backup is read exactly when someone has lost data and is relying on it, which is the worst
 * possible moment to quietly substitute a zero for an amount that would not parse.
 */
fun decodeBackup(text: String): BackupResult {
    val root = parseJson(text) as? JsonObject ?: return BackupResult.NotABackup
    if (root.string("format") != BACKUP_FORMAT) return BackupResult.NotABackup

    val version = root.long("version")?.toInt() ?: return BackupResult.Damaged
    if (version > BACKUP_VERSION) return BackupResult.TooNew(version)
    if (version < 1) return BackupResult.Damaged

    val exportedAt = root.long("exportedAt") ?: return BackupResult.Damaged
    val appVersion = root.string("appVersion") ?: return BackupResult.Damaged

    val persons = root.objects("persons")?.map { o ->
        Person(
            id = o.long("id") ?: return BackupResult.Damaged,
            name = o.string("name") ?: return BackupResult.Damaged,
            pfpType = o.string("pfpType") ?: return BackupResult.Damaged,
            pfpValue = o.string("pfpValue") ?: return BackupResult.Damaged,
            pfpColor = o.string("pfpColor") ?: return BackupResult.Damaged,
            sortOrder = o.long("sortOrder")?.toInt() ?: return BackupResult.Damaged,
            // `isSettled` is read no more (schema 12); a file may have it or not.
            currency = o.string("currency")?.takeIf { isCurrencyCode(normaliseCurrency(it)) } ?: return BackupResult.Damaged,
            isSelf = o.bool("isSelf") ?: return BackupResult.Damaged,
            lastSharedAt = o.long("lastSharedAt") ?: return BackupResult.Damaged,
            uid = o.lastingUid()
        )
    } ?: return BackupResult.Damaged

    // Optional, and the one field read leniently: a photo that is not Base64, or is far larger
    // than any photo the app saves, costs that one person their picture rather than costing
    // everyone their ledger. A picture is not money.
    val photos = root.objects("persons").orEmpty().mapNotNull { o ->
        val id = o.long("id") ?: return@mapNotNull null
        val photo = o.string("photo")?.takeIf { it.length <= MAX_PHOTO_CHARS } ?: return@mapNotNull null
        val bytes = base64UrlDecode(photo)
        if (bytes == null || bytes.isEmpty()) null else id to photo
    }.toMap()

    val mintedUids = HashSet<String>()
    val seenUids = HashSet<String>()
    val transactions = root.objects("transactions")?.map { o ->
        Transaction(
            id = o.long("id")?.toInt() ?: return BackupResult.Damaged,
            personId = o.long("personId") ?: return BackupResult.Damaged,
            amountMinor = o.long("amountMinor") ?: return BackupResult.Damaged,
            timestamp = o.long("timestamp") ?: return BackupResult.Damaged,
            note = o.string("note") ?: return BackupResult.Damaged,
            // Absent in a backup written before v2.5. A fresh uid is the only honest answer: the
            // entry has never been shared under any name, so inventing a stable-looking one from
            // its contents would risk colliding with the other phone's idea of a different debt.
            // The same for one no message can carry (blank, or longer than a uid can be) and for a
            // second entry with a uid already read: two entries with one uid can't both be matched.
            uid = o.string("uid")?.takeIf { it.isNotBlank() && it.length <= MAX_UID_CHARS && seenUids.add(it) }
                ?: newEntryUid().also { mintedUids += it },
            fromShare = o.bool("fromShare") ?: false,
            paidByUpi = o.bool("paidByUpi") ?: false,
            // Absent before v3.9.1, and on every entry that is not part of a move.
            moveId = o.string("moveId") ?: ""
        )
    } ?: return BackupResult.Damaged

    val groups = root.objects("groups")?.map { o ->
        Group(
            id = o.long("id") ?: return BackupResult.Damaged,
            name = o.string("name") ?: return BackupResult.Damaged,
            currency = o.string("currency")?.takeIf { isCurrencyCode(normaliseCurrency(it)) } ?: return BackupResult.Damaged,
            createdAt = o.long("createdAt") ?: return BackupResult.Damaged,
            archived = o.bool("archived") ?: return BackupResult.Damaged,
            // Absent in a backup from v2.4 or earlier. True is what every group did before the
            // toggle existed, so an older backup restores to the behaviour it actually had.
            simplifyDebts = o.bool("simplifyDebts") ?: true,
            uid = o.lastingUid()
        )
    } ?: return BackupResult.Damaged

    val groupMembers = root.objects("groupMembers")?.map { o ->
        GroupMember(
            groupId = o.long("groupId") ?: return BackupResult.Damaged,
            personId = o.long("personId") ?: return BackupResult.Damaged
        )
    } ?: return BackupResult.Damaged

    val expenses = root.objects("expenses")?.map { o ->
        Expense(
            id = o.long("id") ?: return BackupResult.Damaged,
            groupId = o.long("groupId") ?: return BackupResult.Damaged,
            description = o.string("description") ?: return BackupResult.Damaged,
            amountMinor = o.long("amountMinor") ?: return BackupResult.Damaged,
            paidByPersonId = o.long("paidByPersonId") ?: return BackupResult.Damaged,
            timestamp = o.long("timestamp") ?: return BackupResult.Damaged,
            // Absent in a backup from v2.4 or earlier, where the description was the only signal a
            // row carried. Falling back to it here is the same rule MIGRATION_7_8 applies to rows
            // already in the database, so an old backup restores to the same state an old database
            // upgrades to, rather than the two disagreeing about what a settlement is.
            isSettlement = o.bool("isSettlement") ?: (o.string("description") == "Settlement"),
            uid = o.lastingUid()
        )
    } ?: return BackupResult.Damaged

    val expenseShares = root.objects("expenseShares")?.map { o ->
        ExpenseShare(
            expenseId = o.long("expenseId") ?: return BackupResult.Damaged,
            personId = o.long("personId") ?: return BackupResult.Damaged,
            shareMinor = o.long("shareMinor") ?: return BackupResult.Damaged
        )
    } ?: return BackupResult.Damaged

    // Absent rather than empty is tolerated here, and only here: a v1 backup written by a build
    // before share links existed has no such list, and refusing it would make old backups
    // unrestorable for no gain.
    val appliedPayloads = if (root["appliedPayloads"] == null) emptyList() else {
        root.objects("appliedPayloads")?.map { o ->
            AppliedPayload(
                payloadId = o.string("payloadId") ?: return BackupResult.Damaged,
                appliedAt = o.long("appliedAt") ?: return BackupResult.Damaged,
                personId = o.long("personId") ?: return BackupResult.Damaged,
                senderName = o.string("senderName") ?: return BackupResult.Damaged,
                entryCount = o.long("entryCount")?.toInt() ?: return BackupResult.Damaged,
                netMinor = o.long("netMinor") ?: return BackupResult.Damaged
            )
        } ?: return BackupResult.Damaged
    }

    // Absent in a backup from before v10, like appliedPayloads before share links.
    val retiredUids = if (root["retiredUids"] == null) emptyList() else {
        root.objects("retiredUids")?.map { o ->
            RetiredUid(
                personId = o.long("personId") ?: return BackupResult.Damaged,
                uid = o.string("uid") ?: return BackupResult.Damaged,
                reason = o.string("reason") ?: return BackupResult.Damaged,
                retiredAt = o.long("retiredAt") ?: return BackupResult.Damaged
            )
        } ?: return BackupResult.Damaged
    }

    // Referential integrity, checked before anything is offered as restorable. Room's foreign keys
    // would reject these rows anyway, but they would do it halfway through writing, and a restore
    // that fails in the middle is how a half-ledger happens.
    val personIds = persons.map { it.id }.toSet()
    val groupIds = groups.map { it.id }.toSet()
    val expenseIds = expenses.map { it.id }.toSet()
    if (transactions.any { it.personId !in personIds }) return BackupResult.Damaged
    if (groupMembers.any { it.groupId !in groupIds || it.personId !in personIds }) return BackupResult.Damaged
    if (expenses.any { it.groupId !in groupIds || it.paidByPersonId !in personIds }) return BackupResult.Damaged
    if (expenseShares.any { it.expenseId !in expenseIds || it.personId !in personIds }) return BackupResult.Damaged
    if (retiredUids.any { it.personId !in personIds }) return BackupResult.Damaged

    return BackupResult.Ok(
        snapshot = BackupSnapshot(
            persons = persons,
            transactions = transactions,
            groups = groups,
            groupMembers = groupMembers,
            expenses = expenses,
            expenseShares = expenseShares,
            appliedPayloads = appliedPayloads,
            retiredUids = retiredUids,
            photos = photos,
            mintedUids = mintedUids
        ),
        exportedAt = exportedAt,
        appVersion = appVersion
    )
}

/** The lasting id of a person, a group or an expense. Absent before v4.0.0, when it gets a new one. */
private fun JsonObject.lastingUid(): String = string("uid")?.takeIf { it.isNotBlank() } ?: newEntryUid()

/** `mera-paisa-backup-20260928-143000.json`: sorts chronologically, readable at a glance. */
fun backupFileName(stamp: String): String = "mera-paisa-backup-$stamp.json"
