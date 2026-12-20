package com.kg.merapaisa.sync

import com.kg.merapaisa.data.PersonDao
import com.kg.merapaisa.repository.LedgerChangeNotifier
import com.kg.merapaisa.sync.crypto.ChannelBox
import com.kg.merapaisa.sync.crypto.DeviceKeys
import com.kg.merapaisa.sync.crypto.Keys
import com.kg.merapaisa.sync.pairing.Device
import com.kg.merapaisa.sync.pairing.InviteState
import com.kg.merapaisa.sync.pairing.PairLink
import com.kg.merapaisa.sync.pairing.Pairing
import com.kg.merapaisa.sync.pairing.at
import com.kg.merapaisa.sync.relay.Envelope
import com.kg.merapaisa.sync.relay.NotTheRelay
import com.kg.merapaisa.sync.relay.Posting
import com.kg.merapaisa.sync.relay.RelayClient
import com.kg.merapaisa.sync.relay.RelayRefused
import com.kg.merapaisa.sync.relay.SyncAnswer
import com.kg.merapaisa.sync.rules.Arrived
import com.kg.merapaisa.sync.rules.News
import com.kg.merapaisa.sync.rules.Phone
import com.kg.merapaisa.sync.rules.Side
import com.kg.merapaisa.sync.rules.Stage
import com.kg.merapaisa.sync.rules.Surroundings
import com.kg.merapaisa.sync.rules.Told
import com.kg.merapaisa.sync.rules.caughtUp
import com.kg.merapaisa.sync.rules.compareIfNeeded
import com.kg.merapaisa.sync.rules.ended
import com.kg.merapaisa.sync.rules.hasToSend
import com.kg.merapaisa.sync.rules.newsOf
import com.kg.merapaisa.sync.rules.receive
import com.kg.merapaisa.sync.rules.stamped
import com.kg.merapaisa.sync.rules.toSend
import com.kg.merapaisa.sync.rules.updated
import com.kg.merapaisa.sync.rules.waitForUpdate
import com.kg.merapaisa.sync.rules.with
import com.kg.merapaisa.sync.store.Book
import com.kg.merapaisa.sync.store.ChannelRow
import com.kg.merapaisa.sync.store.SyncDao
import com.kg.merapaisa.sync.wire.Message
import com.kg.merapaisa.sync.wire.Op
import com.kg.merapaisa.sync.wire.Reading
import com.kg.merapaisa.sync.wire.decodeMessage
import com.kg.merapaisa.sync.wire.encodeMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/** How a turn with the relay ended. */
enum class Ending {
    /** This phone is connected with nobody, so nothing was asked of anyone. */
    Nobody,

    /** Everything that waited has gone, and everything new is here. */
    CaughtUp,

    /** There was no way to the relay. */
    Offline,

    /** The relay was busy, or had enough of this phone for now. */
    Busy,

    /** The relay has used up what it is allowed in a day. */
    FullToday,

    /** The keys of this phone's connections can't be read, as after a restore onto another phone. */
    KeysGone
}

/** What came of a step of connecting, or why it couldn't be taken. */
sealed interface Stepped<out T> {
    data class Done<T>(val value: T) : Stepped<T>
    data class No(val why: Ending) : Stepped<Nothing>
}

/** How the relay can wake this phone when something waits for it there. It is no part of the ledger, so no backup has it. */
interface Waking {
    /** What Firebase calls this phone, or null where nothing can wake it. */
    val id: String?

    /** When the relay was last told of [id], or 0. */
    val toldAt: Long

    fun told(at: Long)

    object Never : Waking {
        override val id = null
        override val toldAt = 0L
        override fun told(at: Long) = Unit
    }
}

/**
 * Sends what waits and fetches what is new, for every connection at once, one turn at a time.
 *
 * What a message means is for the rules to say. Each one is applied in a database transaction of its own
 * together with the number it had, so a phone that dies goes on from where it was.
 */
class SyncEngine(
    private val book: Book,
    private val dao: SyncDao,
    people: PersonDao,
    private val keys: Keys,
    private val around: Surroundings = ThisPhone,
    private val notifier: LedgerChangeNotifier = LedgerChangeNotifier.None,
    private val waking: Waking = Waking.Never,
    /** What the people this phone is connected with have done, at the end of each turn that brought some. */
    private val tell: suspend (List<News>) -> Unit = {},
    /** The last connection has gone, and the keys with it. */
    private val alone: () -> Unit = {},
    private val relayFor: (DeviceKeys) -> RelayClient
) {
    private val turn = Mutex()
    private var device: Device? = null
    private val pairing = Pairing(book, dao, people, around)
    private val news = ArrayList<News>()

    /** One turn. With [ifWaiting], only when there is something to send. */
    suspend fun run(ifWaiting: Boolean = false): Ending = withDevice(
        unless = { (live().isEmpty() && !keys.hasKeys()) || (ifWaiting && dao.outboxCount() == 0) }
    ) {
        exchange()
        if (look(pairing)) exchange()
    }

    /**
     * A step of connecting with someone, which makes this phone's keys if it has none. A turn comes first, so
     * that what is over with them is over at the relay too, and one after it when there is something to send.
     */
    suspend fun <T> pair(step: suspend Pairing.(Device) -> T): Stepped<T> {
        var stepped: Stepped<T>? = null
        val ending = withDevice(makes = true, unless = { false }) {
            exchange()
            stepped = Stepped.Done(pairing.step(this))
            if (dao.outboxCount() > 0) exchange()
        }
        return stepped ?: Stepped.No(ending)
    }

    /** The link of a QR or link made here, to show or send again. Nobody is asked anything for it. */
    suspend fun linkOf(inviteId: String): PairLink? = turn.withLock {
        withContext(Dispatchers.IO) { (device?.keys ?: keys.existing())?.let { pairing.linkOf(it, inviteId) } }
    }

    /** A link made here, which still says so once it has been used and its invite is gone. */
    suspend fun isOwn(link: PairLink): Boolean = turn.withLock {
        withContext(Dispatchers.IO) { (device?.keys ?: keys.existing())?.signingKey == link.signingKey }
    }

    /** True while this phone is connected with someone, or waits to be. */
    suspend fun isNeeded(): Boolean = live().isNotEmpty() || pairing.isWaiting()

    /** Only what became of a QR or a link, for a screen that waits for it. */
    suspend fun look(): Ending = withDevice(unless = { !pairing.isWaiting() }) { if (look(pairing)) exchange() }

    /** Asks the relay for something between two turns, never during one. */
    private suspend fun withDevice(makes: Boolean = false, unless: suspend () -> Boolean, work: suspend Device.() -> Unit): Ending = turn.withLock {
        withContext(Dispatchers.IO) {
            if (unless()) return@withContext if (live().isEmpty()) Ending.Nobody else Ending.CaughtUp
            val device = device ?: (if (makes) madeKeys() else keys.existing())?.let { Device(it, relayFor(it)) } ?: return@withContext withoutKeys()
            this@SyncEngine.device = device
            try {
                device.sayHowToWake()
                device.work()
                if (live().isEmpty() && !pairing.isWaiting()) device.forget()
                Ending.CaughtUp
            } catch (e: NotTheRelay) {
                if (e.fullToday) Ending.FullToday else Ending.Offline
            } catch (e: IOException) {
                Ending.Offline
            } catch (e: RelayRefused) {
                Ending.Busy
            } finally {
                // It is all in the database, whatever ended the turn.
                if (news.isNotEmpty()) withContext(NonCancellable) { tell(news.toList().also { news.clear() }) }
            }
        }
    }

    /** Now and then again too, in case the relay has lost it. */
    private fun Device.sayHowToWake() {
        val id = waking.id ?: return
        if (around.now - waking.toldAt in 0..SAY_AGAIN_MS) return
        try {
            relay.wakeBy(id)
            waking.told(around.now)
        } catch (e: RelayRefused) {
            // It can still fetch. If that is refused too, the turn ends there and says why.
        }
    }

    /** True when a connection has come of a QR or a link. Somebody who waits for an answer is news. */
    private suspend fun Device.look(pairing: Pairing): Boolean {
        suspend fun asking() = dao.invites().filter { it.at == InviteState.Asking }
        val before = asking().map { it.inviteId }
        return pairing.look(this).also {
            news += asking().filter { it.inviteId !in before }.map { News(it.personId, Told.Asking, uid = it.inviteId) }
        }
    }

    /** Keys that can't be read any more are of no use to anyone, so new ones take their place. */
    private suspend fun madeKeys(): DeviceKeys = keys.existing() ?: run {
        cutOff()
        if (keys.hasKeys()) keys.delete()
        keys.getOrCreate()
    }

    /**
     * The connections came along to another phone and their keys didn't, because those stay where they were made.
     * Keys that are here and can't be read are another matter: that can pass.
     */
    private suspend fun withoutKeys(): Ending {
        if (!keys.hasKeys()) {
            cutOff()
            alone()
        }
        return Ending.KeysGone
    }

    /** Without its keys this phone can't say or hear a word on any connection, so they are over. The ledger stays as it is. */
    private suspend fun cutOff() = book.transaction {
        for (row in live()) {
            change { it.ended(row.channelId, Stage.Cut, around) }
            over(row.channelId)
        }
        dao.invites().filter { !it.at.over }.forEach { dao.deleteInvite(it.inviteId) }
    }

    /** Connections the relay still knows of. Once it has been told that one is over, its key is gone. */
    private suspend fun live(): List<ChannelRow> = dao.channels().filter { it.wrappedKey.isNotEmpty() }

    /** With nobody left, this phone goes back to sending nothing to anyone. */
    private suspend fun Device.forget() {
        try {
            relay.unregister()
        } catch (e: RelayRefused) {
            if (e.error != "unknown_device") throw e
        }
        this@SyncEngine.keys.delete()
        device = null
        alone()
    }

    // --- One turn ------------------------------------------------------------------------------

    private suspend fun Device.exchange() {
        // With nobody in the ledger to write anything for, a connection waits at the relay until it has someone again.
        val sides = book.transaction { book.load() }.sides
        val boxes = live().filter { sides[it.channelId]?.waitsForSomeone == false }.mapNotNull { row ->
            keys.unwrap(row.wrappedKey, row.channelId)?.let { row.channelId to Open(ChannelBox(row.channelId, it), row.peerSignKey) }
        }.toMap()
        // The relay won't take more on these for now, and these hold something only a later version reads.
        val full = HashSet<String>()
        val stuck = HashSet<String>()
        var rounds = 0
        while (rounds++ < MAX_ROUNDS) {
            full += send(boxes - full)
            val open = live().map { it.channelId }.filter { it in boxes && it !in stuck }
            if (open.isEmpty()) return
            val phone = book.transaction { book.load() }
            val answer = relay.sync(open.associateWith { phone.sides.getValue(it).cursor })
            stuck += take(answer, boxes)
            leaveTheEnded()
            val waiting = book.transaction { book.load() }.sides.values.any { it.hasToSend && it.channelId in boxes && it.channelId !in full && it.channelId !in stuck }
            if (!answer.more && !waiting) return
        }
    }

    private class Open(val box: ChannelBox, val peerKey: String)

    /**
     * Posts everything that waits, and gives back the connections the relay had no room on. A message gets its
     * number here, and the number is stored before it goes: a phone that dies sends the very same again.
     */
    private suspend fun Device.send(boxes: Map<String, Open>): Set<String> {
        if (boxes.isEmpty()) return emptySet()
        val phone = change { phone ->
            phone.copy(sides = phone.sides.mapValues { (id, side) -> if (id in boxes) side.compareIfNeeded(around).stamped() else side })
        }
        val full = HashSet<String>()
        for ((id, open) in boxes) {
            val side = phone.sides[id] ?: continue
            val urgent = side.toSend.filter { it.urgent }.map { it.envelopeId }.toSet()
            for (batch in batches(side, open.box)) {
                try {
                    relay.post(id, batch, urgent = batch.any { it.id in urgent })
                } catch (e: RelayRefused) {
                    // Closed, or not ours any more: the fetch that comes next says so.
                    if (e.error == "full") full += id else if (e.error != "closed" && e.error != "not_connected") throw e
                    break
                }
            }
        }
        return full
    }

    private fun Device.batches(side: Side, box: ChannelBox): List<List<Posting>> {
        val batches = ArrayList<MutableList<Posting>>()
        var size = 0
        for (out in side.toSend) {
            val sealed = box.seal(encodeMessage(Message(out.number, out.tally, out.op)), keys)
                ?: error("${out.op::class.simpleName} is longer than the rules allow")
            if (batches.isEmpty() || batches.last().size == MAX_MESSAGES || size + sealed.length > MAX_POST_CHARS) {
                batches += ArrayList<Posting>()
                size = 0
            }
            batches.last() += Posting(out.envelopeId, sealed)
            size += sealed.length
        }
        return batches
    }

    /** Applies what came, and gives back the connections that wait for an update of the app. */
    private suspend fun take(answer: SyncAnswer, boxes: Map<String, Open>): Set<String> {
        val stuck = HashSet<String>()
        for ((id, got) in answer.channels) {
            val open = boxes[id] ?: continue
            if (got.envelopes.any { !apply(id, it, open) }) {
                stuck += id
                continue
            }
            // Only now is it known that nothing between these numbers was deleted before this phone came for it.
            if (!answer.more || got.envelopes.lastOrNull()?.seq == got.last) {
                hear(id) { it.caughtUp(id, got.last, got.closed, around) }
            }
        }
        for (id in answer.gone) {
            hear(id) { it.caughtUp(id, 0, closed = true, around) }
            over(id)
        }
        return stuck
    }

    /** False where it waits for a later version of the app, the only one that can read this. It stays where it is, with all after it. */
    private suspend fun apply(id: String, envelope: Envelope, open: Open): Boolean {
        val arrived = if (envelope.body == null) Arrived.Own(envelope.id) else {
            when (val reading = open.box.open(envelope.body, open.peerKey)?.let { decodeMessage(it) }) {
                // Someone who is removing the connection has no use for it, and has to get past it to be done.
                Reading.Newer -> if (book.transaction { book.load() }.sides.getValue(id).leaving) Arrived.Theirs(null) else {
                    change { phone -> phone.with(id, phone.sides.getValue(id).waitForUpdate()) }
                    return false
                }
                is Reading.Ok -> Arrived.Theirs(reading.message)
                Reading.Damaged, null -> Arrived.Theirs(null)
            }
        }
        hear(id, (arrived as? Arrived.Theirs)?.message?.op) { phone ->
            phone.with(id, phone.sides.getValue(id).updated()).receive(id, envelope.seq, arrived, around)
        }
        return true
    }

    /** Applies something that came on this connection, and keeps what there is to tell of it. */
    private suspend fun hear(id: String, op: Op? = null, rule: (Phone) -> Phone) {
        var before: Side? = null
        val after = change { phone -> rule(phone.also { before = it.sides[id] }) }.sides[id]
        newsOf(before ?: return, after ?: return, op)?.let { news += it }
    }

    /** The last phone to leave is what makes the relay delete everything, so this one says so too. */
    private suspend fun Device.leaveTheEnded() {
        val live = live().map { it.channelId }.toSet()
        val phone = book.transaction { book.load() }
        for (side in phone.sides.values.filter { it.ended && it.channelId in live }) {
            try {
                relay.leave(side.channelId)
            } catch (e: RelayRefused) {
                if (e.error != "not_connected" && e.error != "unknown_device") throw e
            }
            over(side.channelId)
        }
    }

    /** The relay has nothing more for this connection, so its key goes. An entry that is still disputed stays. */
    private suspend fun over(id: String) = book.transaction {
        val row = dao.channel(id) ?: return@transaction
        dao.updateChannel(row.copy(wrappedKey = ""))
        book.forgetFinished()
    }

    private suspend fun change(rule: (Phone) -> Phone): Phone {
        var changed = false
        val after = book.transaction {
            val before = book.load()
            rule(before).also {
                changed = it.ledger() != before.ledger()
                if (it != before) book.save(before, it)
            }
        }
        if (changed) notifier.onLedgerChanged()
        return after
    }

    private fun Phone.ledger() = sides.values.map { it.rows } to ledgers

    private companion object {
        /** What the relay takes in one request, and far more turns than any first comparing needs. */
        const val MAX_MESSAGES = 32
        const val MAX_POST_CHARS = 131_072
        const val MAX_ROUNDS = 500
        const val SAY_AGAIN_MS = 30L * 24 * 60 * 60 * 1000
    }
}
