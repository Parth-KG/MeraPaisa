package com.kg.merapaisa.ui.connect

import com.kg.merapaisa.data.PersonWithBalance
import com.kg.merapaisa.data.claimedNameForDisplay
import com.kg.merapaisa.data.normaliseCurrency
import com.kg.merapaisa.sync.rules.Phone
import com.kg.merapaisa.sync.rules.Side
import com.kg.merapaisa.sync.rules.toAnswer
import com.kg.merapaisa.sync.store.ChannelRow
import com.kg.merapaisa.sync.waitsForSomeone
import com.kg.merapaisa.ui.format.listed

/** Everyone this phone is connected with, for Settings. */
data class ConnectedPeople(
    val people: List<ConnectedPerson> = emptyList(),
    /** Connections that have had nobody in this ledger since a backup replaced it. */
    val nameless: List<Nameless> = emptyList()
) {
    val isEmpty: Boolean get() = people.isEmpty() && nameless.isEmpty()
}

data class ConnectedPerson(val person: PersonWithBalance, val line: String)

/** [name] is what they call themself. */
data class Nameless(val channelId: String, val name: String, val currency: String)

/** Saying who one of those is. Exactly one of [personId] and [newName] is set, or neither while nobody is chosen. */
data class NamingState(
    val them: Nameless,
    val personId: Long? = null,
    val newName: String? = null,
    val busy: Boolean = false,
    /** Whoever was chosen can't be them any more. */
    val refused: Boolean = false
) {
    val canConnect: Boolean get() = !busy && (personId != null || !newName.isNullOrBlank())
}

internal fun connectedPeopleOf(phone: Phone?, channels: List<ChannelRow>, persons: List<PersonWithBalance>, now: Long): ConnectedPeople {
    if (phone == null) return ConnectedPeople()
    val sides = phone.sides.values.filter { it.connected }.associateBy { it.personId }
    return ConnectedPeople(
        // In the order Balances has them.
        people = persons.mapNotNull { person -> sides[person.id]?.let { ConnectedPerson(person, ConnectedWords.line(it, now)) } },
        nameless = channels.filter { it.waitsForSomeone(phone) }
            .map { Nameless(it.channelId, claimedNameForDisplay(it.peerName), normaliseCurrency(it.currency)) }
    )
}

/** The words of Settings' Connected people. */
internal object ConnectedWords {

    /** Under the row in Settings that opens the list. */
    fun summary(connected: ConnectedPeople): String = listOfNotNull(
        connected.people.map { it.person.name }.ifEmpty { null }?.let { listed(it, MOST) },
        when (connected.nameless.size) {
            0 -> null
            1 -> "Say who ${connected.nameless.single().name} is."
            else -> "Say who ${connected.nameless.size} of them are."
        }
    ).joinToString(". ")

    /** Where things stand with someone, under their name. */
    fun line(side: Side, now: Long): String {
        if (side.comparing) return "The two phones are comparing"
        val both = side.shown.entries.values.count { it.counting != null }
        return listOfNotNull(
            when (both) { 0 -> "No entries together yet"; 1 -> "1 entry on both phones"; else -> "$both entries on both phones" },
            attentionOf(side),
            if (side.heardAt > 0) "last heard from at ${ConnectWords.time(side.heardAt, now)}" else null
        ).joinToString(", ")
    }

    const val NAMELESS = "The backup you restored has nobody for them. Nothing is sent or fetched until you say who they are."

    fun onceChosen(name: String) = "This name came from their phone. Once you've chosen, the two phones compare what you and $name have, and " +
        "anything only one of you has waits for a yes."

    const val REFUSED = "You're connected with this person already, or keep them in another currency. Choose someone else."

    private const val MOST = 3
}
