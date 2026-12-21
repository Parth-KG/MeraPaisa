package com.kg.merapaisa.sync.pairing

import com.kg.merapaisa.data.JsonObject
import com.kg.merapaisa.data.MAX_NAME_CHARS
import com.kg.merapaisa.data.PersonDao
import com.kg.merapaisa.data.base64UrlDecode
import com.kg.merapaisa.data.base64UrlEncode
import com.kg.merapaisa.data.json
import com.kg.merapaisa.data.jsonObject
import com.kg.merapaisa.data.isCurrencyCode
import com.kg.merapaisa.data.normaliseCurrency
import com.kg.merapaisa.data.parseJson
import com.kg.merapaisa.data.writeCompactJson
import com.kg.merapaisa.sync.ThisPhone
import com.kg.merapaisa.sync.crypto.ChannelBox
import com.kg.merapaisa.sync.crypto.DeviceKeys
import com.kg.merapaisa.sync.crypto.deviceIdOf
import com.kg.merapaisa.sync.crypto.newRandomId
import com.kg.merapaisa.sync.crypto.randomBytes
import com.kg.merapaisa.sync.crypto.sealFor
import com.kg.merapaisa.sync.relay.InviteSeen
import com.kg.merapaisa.sync.relay.RelayClient
import com.kg.merapaisa.sync.relay.RelayRefused
import com.kg.merapaisa.sync.rules.Side
import com.kg.merapaisa.sync.rules.Stage
import com.kg.merapaisa.sync.rules.Surroundings
import com.kg.merapaisa.sync.rules.ended
import com.kg.merapaisa.sync.rules.following
import com.kg.merapaisa.sync.rules.greet
import com.kg.merapaisa.sync.rules.with
import com.kg.merapaisa.sync.store.Book
import com.kg.merapaisa.sync.store.ChannelRow
import com.kg.merapaisa.sync.store.InviteRow
import com.kg.merapaisa.sync.store.SyncDao
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** This phone at the relay: its keys, and the way there. */
class Device(val keys: DeviceKeys, val relay: RelayClient)

/** How a QR or a link is shown to the other person, and for how long the relay takes it. */
enum class InviteKind(val code: String, val seconds: Int) { Qr("qr", 10 * 60), Link("link", 24 * 60 * 60) }

/** Where an invite stands on this phone. The names are stored. */
enum class InviteState {
    // Made here.
    /** Waiting for someone to open it. */
    Open,

    /** Someone has, and waits for this person's yes. */
    Asking,

    /** This person has said yes, or no, and the relay may not have heard it. */
    Accepting, Declining,

    // Opened here.
    /** On its way to the relay. */
    Joining,

    /** The other person has been asked. */
    Waiting,

    /** This person stopped waiting. Should the other one still say yes, their phone is told that it is over. */
    Dropping,

    // What became of one opened here, kept until this person has read it.
    /** Somebody else had opened it first. */
    Used,
    Late, Declined,

    /** The other person never answered, and the relay stopped waiting. */
    Unanswered,

    /** The other person closed it before it was opened. */
    Cancelled,
    TooMany;

    val over: Boolean get() = this >= Used
}

/** What came of making a QR or a link. */
sealed interface Invited {
    data class Ok(val link: PairLink) : Invited

    /** The last one for this person has been opened, or theirs was opened here. That has to be answered first. */
    data object AnswerFirst : Invited

    /** This person is gone, or connected by now. */
    data object NotNow : Invited
    data object TooManyToday : Invited
    data object TooManyConnections : Invited
}

/** Why a link can't be opened here. Anything the relay says is in the invite's [InviteState] instead. */
enum class NotHere { Damaged, Own, SamePhone, AnswerFirst, PersonConnected, PersonGone, OtherCurrency }

/** Who is at the other end, as far as they have said. */
data class Peer(val name: String, val signingKey: String)

/**
 * Connecting with someone: one phone makes a QR or a link that works once, the other opens it, and the first
 * says yes. Both have the same key then, which the relay never sees, and the two phones can start.
 *
 * Every step is stored before the relay hears of it, so a phone that dies, or loses its connection halfway,
 * goes on with the same one. The engine calls [look] on each turn. With each person there is one at a time:
 * were both to open each other's, the two connections would shut each other out.
 *
 * Someone who is connected already can be connected again, for when they have a new phone. The connection they
 * have goes on until both have said yes to the new one.
 */
class Pairing(
    private val book: Book,
    private val dao: SyncDao,
    private val people: PersonDao,
    private val around: Surroundings = ThisPhone
) {
    /** True while an invite still needs this phone's keys. */
    suspend fun isWaiting(): Boolean = dao.invites().any { !it.at.over }

    // --- Making one ----------------------------------------------------------------------------

    /** A new QR or link for [personId]. It takes the place of the last one. [again] when they are known to be connected. */
    suspend fun invite(device: Device, personId: Long, kind: InviteKind, name: String, again: Boolean = false): Invited {
        val person = people.getPersonNow(personId) ?: return Invited.NotNow
        // Only an older version could have let one in, from a CSV or a backup. No link can carry it.
        if (!isCurrencyCode(normaliseCurrency(person.currency))) return Invited.NotNow
        if (!again && isConnected(personId)) return Invited.NotNow
        if (!isFree(device, personId)) return Invited.AnswerFirst

        val id = newRandomId()
        val secret = randomBytes(ChannelBox.KEY_BYTES)
        val now = around.now
        val row = InviteRow(
            inviteId = id, mine = true, personId = personId, kind = kind.code, state = InviteState.Open.name,
            wrappedSecret = device.keys.wrap(secret, id), createdAt = now, expiresAt = now + kind.seconds * 1_000L
        )
        if (!insert(row)) return Invited.NotNow
        val made = try {
            device.relay.invite(id, kind.seconds)
        } catch (e: RelayRefused) {
            dao.deleteInvite(id)
            return when (e.error) {
                "too_many_invites" -> Invited.TooManyToday
                "too_many_connections" -> Invited.TooManyConnections
                else -> throw e
            }
        } catch (e: Throwable) {
            // Nobody has seen it, so whether the relay got it makes no difference.
            withContext(NonCancellable) { dao.deleteInvite(id) }
            throw e
        }
        // The relay's own time, which is the one that counts.
        val until = made.expiresAt ?: row.expiresAt
        dao.updateInvite(row.copy(expiresAt = until))
        return Invited.Ok(linkOf(device.keys, row, secret, name, normaliseCurrency(person.currency), until))
    }

    /** The link of one made here, to show or send once more. Null once somebody has opened it. */
    suspend fun linkOf(keys: DeviceKeys, inviteId: String): PairLink? {
        val row = dao.invite(inviteId)?.takeIf { it.mine && it.at == InviteState.Open } ?: return null
        val person = people.getPersonNow(row.personId)?.takeIf { isCurrencyCode(normaliseCurrency(it.currency)) } ?: return null
        val secret = keys.unwrap(row.wrappedSecret, row.inviteId) ?: return null
        return linkOf(keys, row, secret, people.ensureSelf().name.take(MAX_NAME_CHARS), normaliseCurrency(person.currency), row.expiresAt)
    }

    private fun linkOf(keys: DeviceKeys, row: InviteRow, secret: ByteArray, name: String, currency: String, expiresAt: Long) = PairLink(
        inviteId = row.inviteId, secret = base64UrlEncode(secret), signingKey = keys.signingKey, agreementKey = keys.agreementKey,
        name = name, currency = currency, expiresAt = expiresAt
    )

    /** The QR was closed, or a newer one takes its place. False when someone has just opened it. */
    suspend fun withdraw(device: Device, inviteId: String): Boolean {
        val row = dao.invite(inviteId) ?: return true
        if (!row.mine || row.at != InviteState.Open) return false
        try {
            device.relay.cancel(row.inviteId)
        } catch (e: RelayRefused) {
            if (e.error == "joined") {
                look(device, row)
                return dao.invite(row.inviteId) == null
            }
            // Too late, or the relay has forgotten it: either way nobody can open it any more.
            if (e.error !in OVER) throw e
        }
        dao.deleteInvite(row.inviteId)
        return true
    }

    /** Clears away what came to nothing with this person, and a QR or link of theirs that nobody opened. */
    private suspend fun isFree(device: Device, personId: Long): Boolean {
        for (row in dao.invites().filter { it.personId == personId && it.at != InviteState.Dropping }) {
            if (row.at.over) dao.deleteInvite(row.inviteId) else if (!withdraw(device, row.inviteId)) return false
        }
        return true
    }

    // --- Answering -----------------------------------------------------------------------------

    /** "Connect" or "Don't connect", for whoever opened it. The answer is kept until the relay has it. */
    suspend fun answer(device: Device, inviteId: String, yes: Boolean) {
        val row = dao.invite(inviteId)?.takeIf { it.mine && it.at == InviteState.Asking } ?: return
        val answered = row.copy(state = (if (yes) InviteState.Accepting else InviteState.Declining).name)
        dao.updateInvite(answered)
        look(device, answered)
    }

    // --- Opening one ---------------------------------------------------------------------------

    /** Why [link] can't be opened for [personId], or null when nothing is in the way. */
    private suspend fun inTheWay(keys: DeviceKeys?, link: PairLink, personId: Long, again: Boolean): NotHere? {
        if (link.signingKey == keys?.signingKey) return NotHere.Own
        val person = people.getPersonNow(personId) ?: return NotHere.PersonGone
        if (normaliseCurrency(person.currency) != link.currency) return NotHere.OtherCurrency
        if (!again && isConnected(personId)) return NotHere.PersonConnected
        val them = deviceIdOf(link.signingKey)
        val already = dao.channels().any { it.isOn && it.peerDeviceId == them && it.currency == link.currency }
        return if (already) NotHere.SamePhone else null
    }

    /** Opens [link] for [personId]. What becomes of it is in the invite from here on. [again] as for [invite]. */
    suspend fun join(device: Device, link: PairLink, personId: Long, name: String, again: Boolean = false): NotHere? {
        val known = dao.invite(link.inviteId)
        if (known?.mine == true) return NotHere.Own
        if (known != null && !known.at.over) {
            look(device, known)
            return null
        }
        inTheWay(device.keys, link, personId, again)?.let { return it }
        // The same one again after it came to nothing: the relay says why once more.
        if (known != null) dao.deleteInvite(known.inviteId)
        if (!isFree(device, personId)) return NotHere.AnswerFirst

        val secret = randomBytes(ChannelBox.KEY_BYTES)
        val sealed = sealFor(
            link.agreementKey,
            writeCompactJson(
                jsonObject(
                    "v" to 1.json(), "secret" to link.secret.json(), "key" to base64UrlEncode(secret).json(),
                    "from" to device.keys.signingKey.json(), "name" to name.json(), "currency" to link.currency.json()
                )
            ).toByteArray(),
            about = link.inviteId
        ) ?: return NotHere.Damaged
        val now = around.now
        val row = InviteRow(
            inviteId = link.inviteId, mine = false, personId = personId, kind = InviteKind.Link.code, state = InviteState.Joining.name,
            channelId = newRandomId(), wrappedSecret = device.keys.wrap(secret, link.inviteId),
            peer = writePeer(Peer(link.name, link.signingKey), base64UrlEncode(sealed), link.currency),
            createdAt = now, expiresAt = link.expiresAt
        )
        if (!insert(row)) return NotHere.PersonGone
        look(device, row)
        return null
    }

    /** "Stop waiting". */
    suspend fun drop(device: Device, inviteId: String) {
        val row = dao.invite(inviteId)?.takeIf { !it.mine } ?: return
        if (row.at.over) return dao.deleteInvite(inviteId)
        val dropped = row.copy(state = InviteState.Dropping.name)
        dao.updateInvite(dropped)
        look(device, dropped)
    }

    /** This person has read what became of it. */
    suspend fun forget(inviteId: String) {
        if (dao.invite(inviteId)?.at?.over == true) dao.deleteInvite(inviteId)
    }

    // --- Where they stand ----------------------------------------------------------------------

    /** Asks the relay about every invite that waits for something. True when a connection has come of one. */
    suspend fun look(device: Device): Boolean {
        val before = dao.channels().map { it.channelId }
        dao.invites().forEach { look(device, it) }
        return dao.channels().any { it.channelId !in before }
    }

    private suspend fun look(device: Device, row: InviteRow) {
        when (row.at) {
            InviteState.Open -> when (val seen = device.seen(row)) {
                null -> dao.deleteInvite(row.inviteId)
                else -> if (seen.state == "joined") asked(device, row, seen) else if (seen.state != "open") dao.deleteInvite(row.inviteId)
            }
            InviteState.Accepting -> when (attempt { device.relay.accept(row.inviteId) }?.state) {
                "accepted" -> open(device, row, inviter = true)
                // It took a week to say yes, and the relay has let go of it.
                else -> dao.deleteInvite(row.inviteId)
            }
            InviteState.Declining -> {
                attempt { device.relay.decline(row.inviteId) }
                dao.deleteInvite(row.inviteId)
            }
            InviteState.Joining -> join(device, row)
            InviteState.Waiting -> when (device.seen(row)?.state) {
                "joined" -> Unit
                "accepted" -> open(device, row, inviter = false)
                "declined" -> row.becomes(InviteState.Declined)
                // A phone that says no, and is connected with nobody else, leaves the relay with all it had there.
                else -> row.becomes(if (around.now < row.createdAt + UNANSWERED_MS) InviteState.Declined else InviteState.Unanswered)
            }
            InviteState.Dropping -> when (device.seen(row)?.state) {
                "joined" -> Unit
                "accepted" -> {
                    leave(device, row.channelId)
                    dao.deleteInvite(row.inviteId)
                }
                else -> dao.deleteInvite(row.inviteId)
            }
            InviteState.Asking, InviteState.Used, InviteState.Late, InviteState.Declined, InviteState.Unanswered,
            InviteState.Cancelled, InviteState.TooMany -> Unit
        }
    }

    private fun Device.seen(row: InviteRow): InviteSeen? = attempt { relay.look(row.inviteId) }

    /** Null when the relay doesn't have this invite, or it has become something that can't be answered like this. */
    private inline fun <T> attempt(ask: () -> T): T? = try {
        ask()
    } catch (e: RelayRefused) {
        if (e.error in OVER || e.error == "declined" || e.error == "taken") null else throw e
    }

    /** Somebody has opened it. Who can't show that they read it is turned away, and this person isn't asked. */
    private suspend fun asked(device: Device, row: InviteRow, seen: InviteSeen) {
        val said = seen.blob?.let(::base64UrlDecode)?.let { device.keys.open(it, row.inviteId) }
            ?.let { parseJson(String(it, Charsets.UTF_8)) as? JsonObject }
        val secret = device.keys.unwrap(row.wrappedSecret, row.inviteId)
        val from = said?.string("from").orEmpty()
        val name = said?.string("name").orEmpty()
        val key = said?.string("key")?.let(::base64UrlDecode)
        val person = people.getPersonNow(row.personId)
        val sound = secret != null && said?.string("secret")?.let(::base64UrlDecode).contentEquals(secret) &&
            from.isNotEmpty() && deviceIdOf(from) == seen.joiner &&
            key?.size == ChannelBox.KEY_BYTES && name.isNotBlank() && name.length <= MAX_NAME_CHARS && !seen.channel.isNullOrEmpty() &&
            person != null && said?.string("currency") == normaliseCurrency(person.currency)
        if (!sound) {
            val declined = row.copy(state = InviteState.Declining.name)
            dao.updateInvite(declined)
            return look(device, declined)
        }
        dao.updateInvite(
            row.copy(
                state = InviteState.Asking.name, channelId = seen.channel!!, wrappedSecret = device.keys.wrap(key!!, row.inviteId),
                peer = writePeer(Peer(name, from), currency = said?.string("currency").orEmpty())
            )
        )
    }

    private suspend fun join(device: Device, row: InviteRow) {
        val state = try {
            device.relay.join(row.inviteId, row.channelId, readSealed(row.peer)).state
        } catch (e: RelayRefused) {
            return row.becomes(
                when (e.error) {
                    "used" -> InviteState.Used
                    "cancelled" -> InviteState.Cancelled
                    "too_many_connections" -> InviteState.TooMany
                    "expired" -> InviteState.Late
                    "no_invite" -> if (around.now < row.expiresAt) InviteState.Cancelled else InviteState.Late
                    else -> throw e
                }
            )
        }
        val waiting = row.copy(state = InviteState.Waiting.name)
        dao.updateInvite(waiting)
        // The answer to the first try was lost, and the other person has been quick.
        if (state != "joined") look(device, waiting)
    }

    // --- Both have said yes --------------------------------------------------------------------

    /** The connection, from here on. */
    private suspend fun open(device: Device, row: InviteRow, inviter: Boolean) {
        // The phone they had before hears from the relay that it is over, should it still be in use.
        dao.channels().filter { it.personId == row.personId && it.isOn }.forEach { leave(device, it.channelId) }
        // Deleted while the yes was on its way: nobody is left here to connect with, so the other phone is told.
        if (!start(device, row, inviter)) leave(device, row.channelId)
        dao.deleteInvite(row.inviteId)
    }

    private fun leave(device: Device, channelId: String) {
        try {
            device.relay.leave(channelId)
        } catch (e: RelayRefused) {
            if (e.error != "not_connected" && e.error != "unknown_device") throw e
        }
    }

    private suspend fun start(device: Device, row: InviteRow, inviter: Boolean): Boolean = book.transaction {
        val channelId = row.channelId
        val person = if (dao.invite(row.inviteId) == null) null else people.getPersonNow(row.personId)
        val secret = device.keys.unwrap(row.wrappedSecret, row.inviteId)
        if (person == null || secret == null) return@transaction false
        // Another currency since the link was opened, and the other phone would count every amount in the one before.
        if (readCurrency(row.peer)?.let { it != normaliseCurrency(person.currency) } == true) return@transaction false
        dao.deleteInvite(row.inviteId)

        // What is still disputed from an earlier connection with them goes on in this one.
        val before = book.lastWith(person.id, around)?.also { dao.deleteChannel(it.channelId) }
        val peer = readPeer(row.peer)
        dao.insertChannel(
            ChannelRow(
                channelId = channelId, personId = person.id, personUid = person.uid, inviter = inviter, stage = Stage.Pairing.name,
                peerDeviceId = deviceIdOf(peer.signingKey)!!, peerSignKey = peer.signingKey, peerName = peer.name,
                currency = normaliseCurrency(person.currency), wrappedKey = device.keys.wrap(secret, channelId), createdAt = around.now
            )
        )
        val phone = book.load()
        val side = phone.sides.getValue(channelId).let { if (before == null) it else it.following(before) }
        // The first message shows the other phone that this one has the key.
        val greeted = if (inviter) side.greet(people.ensureSelf().name.take(MAX_NAME_CHARS), normaliseCurrency(person.currency), around) else side
        if (greeted != phone.sides.getValue(channelId)) book.save(phone, phone.with(channelId, greeted))
        true
    }

    /** False when the person has been deleted meanwhile. */
    private suspend fun insert(row: InviteRow): Boolean = book.transaction {
        (people.getPersonNow(row.personId) != null).also { if (it) dao.insertInvite(row) }
    }

    private suspend fun isConnected(personId: Long) = dao.channels().any { it.personId == personId && it.isOn }

    private suspend fun InviteRow.becomes(state: InviteState) = dao.updateInvite(copy(state = state.name))

    private companion object {
        /** The relay's words for an invite that nobody can open any more, or that it has forgotten. */
        val OVER = setOf("expired", "cancelled", "no_invite")

        /**
         * One that was opened stays at the relay for a week, and a phone that made it and wasn't seen since for a
         * week from then, at most a day earlier. Gone before this, somebody ended it.
         */
        const val UNANSWERED_MS = 6 * 24 * 60 * 60_000L
    }
}

/** The connection there has been with someone, which is over from here on: another one takes its place. */
internal suspend fun Book.lastWith(personId: Long, around: Surroundings): Side? {
    val phone = load()
    val old = phone.sideOf(personId) ?: return null
    val after = phone.ended(old.channelId, Stage.Left, around)
    if (after != phone) save(phone, after)
    return after.sides.getValue(old.channelId)
}

/** Not over, for either person. */
val ChannelRow.isOn: Boolean get() = !Stage.valueOf(stage).over

val InviteRow.at: InviteState get() = InviteState.valueOf(state)

/**
 * Until when connecting with this person is under way here, or null when it isn't: a QR or link made here that can
 * still be opened, one that has been and waits for a yes, or one opened here. Both phones said which currency they
 * count the person in, so it stays as it is meanwhile.
 */
fun InviteRow.connectingUntil(): Long? = when (at) {
    InviteState.Open -> expiresAt
    InviteState.Asking, InviteState.Accepting, InviteState.Joining, InviteState.Waiting -> Long.MAX_VALUE
    else -> null
}

/** Who opened it, or who made it. Empty until somebody has opened one made here. */
val InviteRow.other: Peer? get() = if (peer.isEmpty()) null else readPeer(peer)

/** [sealed] is what a joiner sends the relay, kept so that a second try sends the very same. */
/** [currency] is the one both phones said they count this person in when the link was opened. */
private fun writePeer(peer: Peer, sealed: String = "", currency: String = ""): String =
    writeCompactJson(jsonObject("name" to peer.name.json(), "key" to peer.signingKey.json(), "sealed" to sealed.json(), "currency" to currency.json()))

private fun readPeer(text: String): Peer = (parseJson(text) as JsonObject).let { Peer(it.string("name")!!, it.string("key")!!) }

private fun readSealed(text: String): String = (parseJson(text) as JsonObject).string("sealed")!!

private fun readCurrency(text: String): String? = (parseJson(text) as JsonObject).string("currency")?.takeIf { it.isNotEmpty() }
