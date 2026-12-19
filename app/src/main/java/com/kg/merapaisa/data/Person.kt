package com.kg.merapaisa.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A person is deliberately balance-free: the balance is the sum of their transactions,
 * derived on read, so there is no second copy of the number that can drift out of step.
 */
@Entity(tableName = "persons", indices = [Index("uid")])
data class Person(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    val pfpType: String = "initials", // "initials", "emoji", "photo"
    val pfpValue: String = "",        // initials text, emoji, or file path
    val pfpColor: String = "#4CAF50", // color for initials background
    val sortOrder: Int = 0,
    val currency: String = "INR",     // ISO 4217 code
    /**
     * Exactly one row is you. Groups need you to be a real member with a real id, rather than
     * the -1L sentinel the split flow used to special-case. You are hidden from the people
     * list, since you do not owe yourself anything.
     */
    val isSelf: Boolean = false,
    /**
     * Timestamp of the newest transaction included in the last share link sent for this person,
     * so the next link carries only what is new. 0 means nothing has been shared yet, which is
     * why it defaults to 0 rather than to now: a fresh person's first link should offer their
     * whole history, not an empty payload.
     */
    val lastSharedAt: Long = 0,
    /**
     * A lasting name for this person on this phone, which a rename, a restore or a change of
     * currency doesn't change. It goes in backups, so a connection can find its person again after
     * one is restored. Schema 14.
     *
     * It never proves two people are different: ledgers that were copied before schema 14 gave the
     * same person a uid each. Indexed but not unique, so a damaged file that repeats one can't make
     * the insert that replaces on conflict take someone else out.
     */
    val uid: String = newEntryUid()
)

/**
 * The first two characters of a name, for an avatar. Counted in code points, so a name that
 * starts "A🙂" keeps the emoji whole rather than ending on half of it, which drew as a box.
 */
fun initialsOf(name: String): String {
    val trimmed = name.trim()
    val end = if (trimmed.codePointCount(0, trimmed.length) <= 2) trimmed.length
    else trimmed.offsetByCodePoints(0, 2)
    return trimmed.substring(0, end).uppercase()
}

/**
 * The first character a person would count as one, however many code units it takes: a flag, a
 * skin tone or a family emoji stays whole. The emoji field said "one character" and took any
 * amount of text, which then spilled out of the avatar circle.
 */
fun firstCharacter(text: String): String {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return ""
    val it = java.text.BreakIterator.getCharacterInstance()
    it.setText(trimmed)
    val end = it.next()
    return if (end == java.text.BreakIterator.DONE) trimmed else trimmed.substring(0, end)
}
