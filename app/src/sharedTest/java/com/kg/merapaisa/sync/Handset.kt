package com.kg.merapaisa.sync

import com.kg.merapaisa.data.Person
import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.repository.BackupRepository
import com.kg.merapaisa.sync.crypto.newRandomId
import com.kg.merapaisa.sync.crypto.randomBytes
import com.kg.merapaisa.sync.relay.PretendNetwork
import com.kg.merapaisa.sync.relay.RelayClient
import com.kg.merapaisa.sync.rules.News
import com.kg.merapaisa.sync.rules.Side
import com.kg.merapaisa.sync.rules.Surroundings
import com.kg.merapaisa.sync.rules.greet
import com.kg.merapaisa.sync.rules.with
import com.kg.merapaisa.sync.store.ChannelRow
import com.kg.merapaisa.sync.store.SyncDao

/** The relay's time, which every phone in a test goes by unless its clock is wrong. */
class TestTime(private val network: PretendNetwork) : Surroundings {
    override val now get() = network.relay.now
    override fun newId() = newRandomId()
    override fun newUid() = com.kg.merapaisa.data.newEntryUid()
}

/** One whole phone: its ledger, its keys, and the engine that takes its turns with the relay. */
class Handset(
    val name: String, val home: Home, val dao: SyncDao, private val network: PretendNetwork, private val around: Surroundings,
    val keys: MemoryKeys = MemoryKeys()
) {

    /** How far its clock is from the relay's. */
    var clockOff = 0L
    var isAlone = 0

    /** What its notifications are made of. */
    val news = ArrayList<News>()

    /** What Firebase calls it. */
    var wakeId: String? = null
    private val waking = object : Waking {
        override val id get() = wakeId
        override var toldAt = 0L
        override fun told(at: Long) { toldAt = at }
    }

    val engine = SyncEngine(home.book, dao, home.people, keys, around, waking = waking, tell = { news += it }, alone = { isAlone++ }) {
        RelayClient(it, network, { wakeId }) { network.relay.now + clockOff }
    }

    val restoring = Restoring(home.book, dao, home.people, home.groups, around)
    val backups = BackupRepository(home.people, home.groups, connections = restoring) { step -> home.book.transaction(step) }

    fun turn(ifWaiting: Boolean = false): Ending = home.run { engine.run(ifWaiting) }

    fun add(person: String, currency: String = "INR"): Long = home.run { home.people.insertPerson(Person(name = person, currency = currency)) }

    fun records(personId: Long, amountMinor: Long, note: String = "", at: Long = network.relay.now) =
        home.run { home.ledger.recordEntries(listOf(Transaction(personId = personId, amountMinor = amountMinor, note = note, timestamp = at))) }

    fun balance(personId: Long): Long = home.run { home.people.getBalanceNow(personId) }

    fun lastShared(personId: Long): Long = home.run { home.people.getPersonNow(personId)!!.lastSharedAt }

    /** The app closed and opened again: what isn't stored is forgotten. */
    fun restarted() = Handset(name, home, dao, network, around, keys)

    /** The same database on another phone, which is what Android's backup brings. The keys stay behind. */
    fun movedTo(name: String) = Handset(name, home, dao, network, around)

    fun side(personId: Long): Side = home.load().sideOf(personId)!!

    override fun toString() = name
}

/** Turns for everyone until nobody has anything new. */
fun everyoneCatchesUp(vararg phones: Handset) = repeat(4) { phones.forEach { it.turn() } }

/** Connects two phones without the screens or the QR, as if both had said yes. */
fun connect(a: Handset, personOfA: Long, b: Handset, personOfB: Long, network: PretendNetwork): String {
    val invite = newRandomId()
    val channel = newRandomId()
    val secret = randomBytes(32)
    val relays = listOf(a, b).map { phone -> RelayClient(phone.keys.getOrCreate(), network, clock = { network.relay.now }).also { it.register() } }
    relays[0].invite(invite, 600)
    relays[1].join(invite, channel, "sealed")
    relays[0].accept(invite)
    fun Handset.opens(personId: Long, other: Handset, inviter: Boolean) = home.run {
        val own = keys.existing()!!
        val peer = other.keys.existing()!!
        home.book.transaction {
            dao.insertChannel(
                ChannelRow(
                    channelId = channel, personId = personId, personUid = home.people.getPersonNow(personId)!!.uid, inviter = inviter,
                    stage = "Pairing", peerDeviceId = peer.deviceId, peerSignKey = peer.signingKey, peerName = other.name, currency = "INR",
                    wrappedKey = own.wrap(secret, channel), createdAt = network.relay.now
                )
            )
            if (inviter) {
                val phone = home.book.load()
                home.book.save(phone, phone.with(channel, phone.sides.getValue(channel).greet(name, "INR", ThisPhone)))
            }
        }
    }
    a.opens(personOfA, b, inviter = true)
    b.opens(personOfB, a, inviter = false)
    return channel
}
