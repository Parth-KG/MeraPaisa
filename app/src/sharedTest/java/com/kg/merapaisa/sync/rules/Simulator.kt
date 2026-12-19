package com.kg.merapaisa.sync.rules

import com.kg.merapaisa.data.Expense
import com.kg.merapaisa.data.Group
import com.kg.merapaisa.data.GroupMember
import com.kg.merapaisa.data.MoveLine
import com.kg.merapaisa.data.MoveReceipt
import com.kg.merapaisa.data.Person
import com.kg.merapaisa.data.Transaction
import com.kg.merapaisa.data.evenShares
import com.kg.merapaisa.data.moveLinesFor
import com.kg.merapaisa.data.settlePlan
import com.kg.merapaisa.repository.PersonRepository
import com.kg.merapaisa.sync.Died
import com.kg.merapaisa.sync.Home
import com.kg.merapaisa.sync.Outcome
import com.kg.merapaisa.sync.relay.FakeRelay
import com.kg.merapaisa.sync.relay.FakeRelay.Companion.DAY
import com.kg.merapaisa.sync.relay.Refused
import com.kg.merapaisa.sync.wire.Kind
import com.kg.merapaisa.sync.wire.Message
import com.kg.merapaisa.sync.wire.Op
import com.kg.merapaisa.sync.wire.Reading
import com.kg.merapaisa.sync.wire.What
import com.kg.merapaisa.sync.wire.decodeMessage
import com.kg.merapaisa.sync.wire.encodeMessage
import kotlin.random.Random

/**
 * Three phones, two connections, and you in the middle, doing things in any order while the network
 * loses answers, repeats and delays them, and phones die between any two steps.
 *
 * Every tap goes the way it does in the app: through the repositories, the gate and the rules into a
 * ledger, which [home] makes, and back out of it before the next step.
 *
 * What it checks comes from the taps, from what the app did with the same tap before anyone could
 * connect, and from the order the relay gave the messages. It never asks the rules whether they were
 * right. Everything follows from [seed], so a failure can be run again.
 *
 * With [trouble] the relay also forgets what nobody fetched for 30 days, ledgers are replaced by old
 * backups, and people ask to compare again.
 */
class Simulator(
    private val seed: Long,
    private val trouble: Boolean,
    private val steps: Int = 500,
    start: Long = START,
    home: (name: String, around: Surroundings) -> Home
) {

    private val random = Random(seed)
    private val relay = FakeRelay(start, maxSyncEnvelopes = 1 + random.nextInt(6))
    private val story = ArrayList<String>()
    private var made = 0

    /** What became of the run, so a test can tell that the things it is about really happened. */
    val seen = HashMap<String, Int>()

    private class Handset(val name: String, val home: Home) {
        /** What is stored, as of its last step. */
        var phone = Phone()
        var moved: MoveReceipt? = null

        /** What its owner has changed, by connection, of the entries that a Settle up closed here alone. */
        val reopened = HashMap<String, Long>()
        var online = true
        val answers = ArrayList<FakeRelay.Answer>()
        val toldRelay = HashSet<String>()
        val oldLedgers = HashMap<String, Map<String, Row>>()
        override fun toString() = name
    }

    private val around = object : Surroundings {
        override val now get() = relay.now
        override fun newId() = "c${++made}"
        override fun newUid() = "u${++made}"
    }

    private val you = Handset("you", home("you", around))
    private val rondu = Handset("rondu", home("rondu", around))
    private val sasti = Handset("sasti", home("sasti", around))
    private val handsets = listOf(you, rondu, sasti)
    private val others = mapOf(WITH_RONDU to rondu, WITH_SASTI to sasti)

    private fun other(h: Handset, channel: String) = if (h === you) others.getValue(channel) else you

    // ---------------------------------------------------------------------------------------------
    // What people did, written down apart from the rules
    // ---------------------------------------------------------------------------------------------

    /** One line of a change as its writer saw it, or the other person did. The amount is as you see it. */
    private data class Wish(val channel: String, val uid: String, val remove: Boolean, val amount: Long)

    private val asked = HashMap<Wish, MutableSet<String>>()
    private val agreed = HashMap<Wish, MutableSet<String>>()

    /** Everyone in a change that takes more than one yes, and who has said it. */
    private val everyone = HashMap<String, Set<String>>()
    private val saidYes = HashMap<String, MutableSet<String>>()

    /** Amounts each person has ever had in their ledger, which is all that can be offered. */
    private val had = HashSet<Triple<String, String, Long>>()

    /** What the relay numbered, kept even after it forgets. */
    private val log = HashMap<String, MutableMap<Long, Pair<String, Op>>>()
    private val lost = HashSet<String>()

    private fun wish(h: Handset, channel: String, line: ChangeLine) =
        Wish(channel, line.uid, line.remove, if (line.remove) 0 else if (h === you) line.amountMinor else -line.amountMinor)

    private fun fail(why: String, cause: Throwable? = null): Nothing = throw AssertionError(
        "Simulator(seed = $seed, trouble = $trouble): $why\n" + story.takeLast(STORY_LINES).joinToString("\n"), cause
    )

    private fun count(what: String) { seen[what] = (seen[what] ?: 0) + 1 }

    // ---------------------------------------------------------------------------------------------
    // One step of one phone, all of it or none, as a database transaction is
    // ---------------------------------------------------------------------------------------------

    private fun change(h: Handset, why: String, direct: Set<String> = emptySet(), step: (Phone) -> Phone) =
        write(h, why, { _, _ -> direct }) {
            book.transaction {
                val before = book.load()
                val after = step(before)
                if (after != before) book.save(before, after)
            }
        }

    private fun write(h: Handset, why: String, direct: (Phone, Phone) -> Set<String>, act: suspend Home.() -> Unit) {
        val before = h.phone
        val paid = if (h === you) paidInGroup() else emptyMap()
        h.home.book.dies = random.nextInt(DIES_ONE_IN) == 0
        try {
            h.home.run { h.home.act() }
        } catch (_: Died) {
            h.home.book.dies = false
            count("died halfway")
            story += "$h dies halfway: $why"
            val left = h.home.load()
            if (left != before) fail("$h died, and this much of it was left: $left, not $before")
            h.home.run { h.home.act() }
        } finally {
            h.home.book.dies = false
        }
        val after = h.home.load()
        if (after == before) return
        story += "$h: $why"
        h.phone = after
        checkStep(h, before, after, direct(before, after))
        if (h === you) checkGroup(before, after, paid)
    }

    /** What each person has paid you in the group by moving it to the ledger. What you paid them is below zero. */
    private fun paidInGroup(): Map<Long, Long> = you.home.run {
        val to = you.home.groups.sharesNow(GROUP).associate { it.expenseId to it.personId }
        you.home.groups.expensesNow(GROUP).filter { it.isSettlement }.groupBy({ if (it.paidByPersonId == SELF) to.getValue(it.id) else it.paidByPersonId }) {
            if (it.paidByPersonId == SELF) -it.amountMinor else it.amountMinor
        }.mapValues { it.value.sum() }
    }

    /** What leaves the group is in the ledger in the same step, and the other way round. */
    private fun checkGroup(before: Phone, after: Phone, paid: Map<Long, Long>) {
        val now = paidInGroup()
        // Someone deleted takes their payments along, as before.
        for (person in setOf(RONDU, SASTI, FRIEND).filter { it in you.home.run { you.home.groups.memberIdsNow(GROUP) } }) {
            val old = before.ledger(person)
            // Their own entry lands instead where it was the same one, and the group is paid with that. One that
            // an old backup took away and they offer back was paid for the first time it came.
            val counted = before.sideOf(person)?.changes?.values.orEmpty().filter { wasDone(it.state) }.map { it.id }.toSet()
            val instead = after.sideOf(person)?.changes?.values.orEmpty().filter { it.id !in counted }.flatMap { it.lines }.filter { it.groupPayment.isNotEmpty() }.map { it.localUid }.toSet()
            val came = after.ledger(person).values.filter { it.uid !in old && (it.uid in instead || (it.note == FROM_GROUP && !it.fromPeer)) }.sumOf { it.amountMinor }
            val went = (now[person] ?: 0) - (paid[person] ?: 0)
            if (came != went && !undoing) fail("the group says that $went was moved for $person, and the ledger says $came")
        }
    }

    private var undoing = false

    private fun Phone.ledger(person: Long): Map<String, Row> = sideOf(person)?.rows ?: ledgers[person].orEmpty()

    private fun wasDone(state: ChangeState?) = state == ChangeState.Applied || state == ChangeState.Decided

    /** Nothing reaches a ledger without a yes from everyone in it, line by line. */
    private fun checkStep(h: Handset, before: Phone, after: Phone, direct: Set<String>) {
        val doneNow = HashSet<String>()
        for ((channel, new) in after.sides) {
            val old = before.sides.getValue(channel)
            if (new.stage == Stage.Lost && old.stage != Stage.Lost) lost += channel
            val done = new.changes.values.filter { wasDone(it.state) && !wasDone(old.changes[it.id]?.state) }
            doneNow += done.map { it.id }
            done.forEach { checkConsent(h, channel, it) }

            val allowed = HashMap<String, ChangeLine>()
            done.flatMap { c -> c.lines.map { if (it.base > 0) it.copy(localUid = old.entries.getValue(it.uid).localUid) else it } }
                .forEach { allowed[it.localUid] = it }
            looseLines(before, after, new.personId).forEach { allowed[it.localUid] = it }
            for (uid in old.rows.keys + new.rows.keys) {
                val was = old.rows[uid]
                val now = new.rows[uid]
                if (was == now || uid in direct) continue
                if (was != null && now != null && now.isStill(was)) continue
                val line = allowed[uid]
                val closes = was == null && new.marks[uid] == Mark.Closed && done.any { it.what == What.Settle || it.closing != null }
                if (closes) continue
                if (line == null) fail("$h's ledger changed with nobody asking: $was became $now")
                if (line.remove != (now == null) || (now != null && now.amountMinor != line.amountMinor)) {
                    // A delete or an edit of something removed by hand after the connection ended.
                    if (!(was == null && now == null)) fail("$h: $line was agreed, and $was became $now")
                }
            }
            if (done.any { it.what == What.Settle } || (settling == new.personId && old.marks != new.marks)) h.reopened -= channel
            if (done.any { it.what == What.Settle }) {
                val left = new.onlyHere().filter { new.marks[it.uid] != Mark.Closed }
                if (left.isNotEmpty()) fail("$h settled up, and $left is still open")
            }
            for (uid in direct) if (old.marks[uid] == Mark.Closed && old.rows[uid] != new.rows[uid]) {
                h.reopened[channel] = (h.reopened[channel] ?: 0) + (new.rows[uid]?.amountMinor ?: 0) - (old.rows[uid]?.amountMinor ?: 0)
            }
            new.rows.values.forEach { had += Triple(channel, h.name, it.amountMinor) }
            checkSide(h, channel, new)
            checkMaker(h, channel, new)
        }
        for (person in before.ledgers.keys + after.ledgers.keys) {
            val was = before.ledgers[person].orEmpty()
            val now = after.ledgers[person].orEmpty()
            val allowed = looseLines(before, after, person).map { it.localUid }.toSet() + direct
            val changed = (was.keys + now.keys).filter { was[it] != now[it] && it !in allowed && was[it]?.let { old -> now[it]?.isStill(old) } != true }
            if (changed.isNotEmpty()) fail("$h's ledger for $person changed with nobody asking: $changed")
        }
        for (id in doneNow) {
            val parts = after.sides.values.mapNotNull { it.changes[id] }
            if (id in after.loose) fail("$h: $id counts, and some of it was left waiting")
            if (parts.any { it.decider == Decider.Me } && parts.any { !wasDone(it.state) }) fail("$h: $id counts for some and not for others")
        }
        val onlyMoves = doneNow.isNotEmpty() && doneNow.all { id ->
            val parts = after.sides.values.mapNotNull { it.changes[id] }
            // A Reverse takes the ordinary entries of its days with it.
            id !in reversed && parts.all { it.what in setOf(What.Move, What.TakeBack) } && (parts.size > 1 || id in before.loose)
        }
        if (onlyMoves && total(before) != total(after)) fail("$h: a move changed the total from ${total(before)} to ${total(after)}")
    }

    /**
     * Half of a move whose other half is gone stops being one, which is nobody else's business. What kind of
     * entry it is, is only stored for those that both phones count.
     */
    private fun Row.isStill(old: Row) = this == old.copy(moveId = moveId.takeIf { it.isEmpty() } ?: old.moveId, kind = kind)

    /** Only the phone that made a move has both halves, and only it may answer for the other one. */
    private fun checkMaker(h: Handset, channel: String, side: Side) {
        val taken = side.entries.values.firstOrNull { !it.deleted && !it.hub && side.rows[it.localUid]?.moveId?.isNotEmpty() == true } ?: return
        fail("$h made $taken, and $channel takes it for the other phone's")
    }

    private fun Side.closedMinor() = marks.filterValues { it == Mark.Closed }.keys.sumOf { rows[it]?.amountMinor ?: 0 }

    private fun looseLines(before: Phone, after: Phone, person: Long): List<ChangeLine> =
        before.loose.filter { it.key !in after.loose }.values.flatten().filter { it.personId == person }.map { it.line }

    private fun total(phone: Phone) =
        phone.sides.values.sumOf { it.balanceMinor } + phone.ledgers.values.sumOf { l -> l.values.sumOf { it.amountMinor } }

    private fun checkConsent(h: Handset, channel: String, change: Change) {
        val them = other(h, channel)
        val (asker, answerer) = if (change.mine) h to them else them to h
        for (line in change.lines) {
            val wish = wish(h, channel, line)
            // Recorded by the one and approved by the other, whichever of them is asking now.
            val already = answerer.name in asked[wish].orEmpty() && asker.name in agreed[wish].orEmpty()
            if (answerer.name !in agreed[wish].orEmpty() && !already) fail("$h counts $change, which $answerer never approved: $wish")
            val theirs = if (asker === you) wish.amount else -wish.amount
            val owned = change.what == What.Offer && Triple(channel, asker.name, theirs) in had
            if (!owned && asker.name !in asked[wish].orEmpty()) fail("$h counts $change, which $asker never asked for: $wish")
        }
        everyone[change.id]?.let { all ->
            val missing = all - saidYes[change.id].orEmpty()
            if (missing.isNotEmpty()) fail("$h counts $change before $missing said yes")
        }
        count("counted ${change.what}")
    }

    private fun checkSide(h: Handset, channel: String, side: Side) {
        if (!side.connected) return
        if (side.stage == Stage.Active) {
            if (side.wantsCompare && channel !in lost) fail("$h thinks that the two phones disagree on $channel")
            val ahead = side.changes.values.filter { it.state == ChangeState.Decided }.flatMap { c -> c.lines.map { it.uid } }.toSet()
            val live = side.entries.values.filter { !it.deleted && it.uid !in ahead }
            live.forEach { entry ->
                val row = side.rows[entry.localUid] ?: fail("$h has no row for $entry")
                if (row.amountMinor != entry.amountMinor) fail("$h has $row for $entry")
                if (entry.localUid in side.marks) fail("$h marks $entry as only here")
            }
            if (live.map { it.localUid }.toSet().size != live.size) fail("$h counts a row for two entries")
        }
        // A Settle up and a Reverse leave nothing of what they close, on this phone alone either. Its owner can
        // still change one of those entries, and that counts until the next Settle up.
        val closed = side.closedMinor()
        if (closed != (h.reopened[channel] ?: 0L) && channel !in lost) fail("$h closed what is only here, and $closed is left of it")
        val stray = side.marks.keys - side.rows.keys
        if (stray.isNotEmpty()) fail("$h marks rows that are gone: $stray")
    }

    // ---------------------------------------------------------------------------------------------
    // The network
    // ---------------------------------------------------------------------------------------------

    private fun post(h: Handset, channel: String, atMost: Int) {
        // The numbers are stored before anything is sent, so a phone that dies sends the same again.
        change(h, "numbers its messages on $channel") { it.with(channel, it.sides.getValue(channel).compareIfNeeded(around).stamped()) }
        val batch = h.phone.sides.getValue(channel).outbox.take(atMost)
        if (batch.isEmpty() || channel in h.toldRelay) return
        val numbers = try {
            relay.post(h.name, channel, batch.map {
                FakeRelay.Posting(it.envelopeId, String(encodeMessage(Message(it.number, it.tally, it.op)), Charsets.UTF_8))
            })
        } catch (e: Refused) {
            when (e.error) {
                "unknown_device" -> relay.register(h.name)
                "closed", "not_connected" -> Unit
                else -> fail("$h: the relay said $e")
            }
            return
        }
        batch.forEach { out ->
            val place = log.getOrPut(channel) { sortedMapOf() }
            if (place.put(numbers.getValue(out.envelopeId), h.name to out.op) == null) {
                story += "relay: $channel ${numbers[out.envelopeId]} from $h: ${out.op}"
            }
        }
    }

    private fun fetch(h: Handset) {
        val cursors = h.phone.sides.filterKeys { it !in h.toldRelay }.mapValues { it.value.cursor }
        if (cursors.isEmpty()) return
        h.answers += try {
            relay.sync(h.name, cursors)
        } catch (e: Refused) {
            // It forgets a phone whose connections have all ended, after a week.
            if (e.error != "unknown_device") fail("$h: the relay said $e")
            relay.register(h.name)
            relay.sync(h.name, cursors)
        }
    }

    /** [diesAfter] is how many messages it gets through before it dies and loses the rest of the answer. */
    private fun take(h: Handset, answer: FakeRelay.Answer, diesAfter: Int = Int.MAX_VALUE) {
        var left = diesAfter
        for ((channel, got) in answer.channels) {
            for (envelope in got.envelopes) {
                if (left-- == 0) return
                if (envelope.seq > h.phone.sides.getValue(channel).cursor + 1) lost += channel
                val arrived = envelope.body?.let { body ->
                    val reading = decodeMessage(body.toByteArray())
                    Arrived.Theirs((reading as? Reading.Ok ?: fail("$h can't read $body")).message)
                } ?: Arrived.Own(envelope.id)
                change(h, "applies $channel ${envelope.seq}") { it.receive(channel, envelope.seq, arrived, around) }
            }
            if (left-- == 0) return
            if (!answer.more || (got.envelopes.lastOrNull()?.seq == got.last)) {
                if (got.last > h.phone.sides.getValue(channel).cursor) lost += channel
                change(h, "has caught up on $channel") { it.caughtUp(channel, got.last, got.closed, around) }
            }
        }
        for (channel in answer.gone) {
            // Away for so long that the relay gave up on the last of it.
            if ((log[channel]?.keys?.max() ?: 0) > h.phone.sides.getValue(channel).cursor) lost += channel
            change(h, "hears that $channel is gone") { it.caughtUp(channel, 0, closed = true, around) }
            h.toldRelay += channel
        }
        tellRelay(h)
    }

    private fun tellRelay(h: Handset) {
        h.phone.sides.values.filter { it.ended && it.channelId !in h.toldRelay }.forEach { side ->
            try {
                relay.leave(h.name, side.channelId)
            } catch (e: Refused) {
                // It forgets a phone that has left every connection, so there is nothing to tell it then.
                if (e.error != "not_connected" && e.error != "unknown_device") fail("$h: the relay said $e")
            }
            h.toldRelay += side.channelId
        }
    }

    private fun network(h: Handset) {
        if (!h.online) return
        when (random.nextInt(4)) {
            0 -> h.phone.sides.keys.random(random).let { post(h, it, 1 + random.nextInt(4)) }
            1 -> fetch(h)
            else -> if (h.answers.isNotEmpty()) {
                // Answers arrive late, out of order, twice or never.
                val at = random.nextInt(h.answers.size)
                val answer = if (random.nextInt(5) == 0) h.answers[at] else h.answers.removeAt(at)
                if (random.nextInt(8) > 0) take(h, answer, if (random.nextInt(4) == 0) random.nextInt(4) else Int.MAX_VALUE)
            } else fetch(h)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // What people do
    // ---------------------------------------------------------------------------------------------

    /** Someone does something to their ledger, as the screens do it. */
    private fun does(h: Handset, what: String, tell: String, act: suspend PersonRepository.() -> Unit) {
        val wanted = h.home.without(act)
        val before = h.phone
        h.home.told = Outcome.Done
        settling = h.phone.sides.values.map { it.personId }.firstOrNull { tell == "with $it" && what == "settles up" || what == "is paid" && tell.startsWith("by $it ") }
        write(h, "$what $tell", { old, new -> alone(what, old, new) }) { ledger.act() }
        settling = null
        val told = h.home.told
        if (told is Outcome.Refused) {
            if (h.phone != before) fail("$h was told ${told.why}, and something changed")
            count("refused ${told.why}")
            return
        }
        noteNew(h, before)
        if (what == "reverses") reversed += h.phone.sides.values.flatMap { it.changes.keys } - before.sides.values.flatMap { it.changes.keys }.toSet()
        checkEffect(h, what, before, h.phone, wanted)
    }

    private fun noteNew(h: Handset, before: Phone) {
        val known = before.sides.values.flatMap { it.changes.keys }.toSet()
        h.phone.sides.values.flatMap { side -> side.changes.values.filter { it.mine && it.id !in known }.map { side to it } }
            .groupBy { it.second.id }.forEach { (id, parts) ->
                parts.forEach { (side, change) -> change.lines.forEach { asked.getOrPut(wish(h, side.channelId, it)) { HashSet() } += h.name } }
                if (parts.size > 1) everyone[id] = parts.map { other(h, it.first.channelId).name }.toSet()
                count("asked ${parts.first().second.what}")
            }
    }

    /** What a tap may write at once: nothing that the other phone has too, and nothing new that it should have. */
    private fun alone(what: String, before: Phone, after: Phone): Set<String> {
        val waits = after.sides.values.any { s -> s.changes.values.any { it.mine && before.sides.getValue(s.channelId).changes[it.id] == null } }
        val people = (after.sides.values.map { it.personId } + after.ledgers.keys + before.ledgers.keys).distinct()
        return people.flatMap { person ->
            val old = before.ledger(person)
            val new = after.ledger(person)
            val side = before.sideOf(person)?.takeIf { it.connected }
            val changed = (old.keys + new.keys).filter { old[it] != new[it] }
            when {
                // A split is for each person apart. Anything else counts all at once.
                waits && what != "records" -> emptyList()
                side == null -> changed
                what == "records" || what == "moves" -> emptyList()
                else -> changed.filter { uid ->
                    val shared = side.entries.values.firstOrNull { it.localUid == uid && !it.deleted }
                    when {
                        uid !in old -> after.sideOf(person)!!.marks[uid] != null
                        shared == null -> uid !in before.heldRows(person)
                        // Their words for it are others already, so mine are nobody else's business.
                        else -> shared.kind == Kind.Move && shared.note != old.getValue(uid).note && new[uid]?.copy(note = old.getValue(uid).note) == old[uid]
                    }
                }
            }
        }.toSet()
    }

    /** Once everyone has said yes, each balance is what the same tap made it before anyone could connect. */
    private fun checkEffect(h: Handset, what: String, before: Phone, after: Phone, wanted: List<Transaction>) {
        val known = before.sides.values.flatMap { it.changes.keys }.toSet()
        for (person in before.sides.values.map { it.personId } + before.ledgers.keys + after.ledgers.keys) {
            val old = before.ledger(person)
            val new = after.ledger(person)
            fun effect(line: ChangeLine, uid: String) = if (line.remove) -new.getValue(uid).amountMinor
            else line.amountMinor - (if (line.base > 0) new.getValue(uid).amountMinor else 0)
            val side = after.sideOf(person)
            val waiting = side?.changes?.values.orEmpty().filter { it.id !in known }.sumOf { change ->
                change.lines.sumOf { effect(it, side!!.entries[it.uid]?.localUid ?: it.localUid) } + when {
                    change.closing != null -> change.closing!!.amountMinor
                    change.what == What.Settle -> -side!!.onlyHere().sumOf { it.amountMinor }
                    else -> 0
                }
            } + after.loose.filterKeys { it !in before.loose }.values.flatten().filter { it.personId == person }.sumOf { effect(it.line, it.line.localUid) }
            val comes = new.values.sumOf { it.amountMinor } + waiting
            var should = wanted.filter { it.personId == person }.sumOf { it.amountMinor }
            // What a Settle up closed here stays closed, so a Reverse leaves it out.
            if (what == "reverses" && person == reversing?.first) should += old.values
                .filter { it.timestamp >= reversing!!.second && before.sideOf(person)?.marks?.get(it.uid) == Mark.Closed && it.moveId.isEmpty() }.sumOf { it.amountMinor }
            if (comes != should) fail("$h $what, and $person comes to $comes instead of $should: ${new.values} and ${side?.copy(rows = emptyMap())} and ${after.loose}")
        }
    }

    private var reversing: Pair<Long, Long>? = null

    /** The changes that a Reverse asked for. */
    private val reversed = HashSet<String>()
    private var settling: Long? = null

    private fun ask(h: Handset, why: String, parts: List<Part>) {
        val before = h.phone
        change(h, "$why: $parts") { phone ->
            when (val result = phone.propose(parts, emptyList(), around)) {
                is Proposed.No -> phone.also { count("refused ${result.why}") }
                is Proposed.Ok -> result.phone
            }
        }
        noteNew(h, before)
    }

    private fun newRow(amount: Long, kind: Kind = Kind.Plain, moveId: String = "") = Row(
        around.newUid(), amount, around.now - random.nextLong(3 * DAY), NOTES.random(random), kind, moveId
    )

    private fun amount() = listOf(100L, 200L, 300L, -100L, -200L, -300L).random(random)

    /** An entry as a history shows it. Mostly one that nothing is waiting for. */
    private fun entry(h: Handset, person: Long, which: (Row) -> Boolean = { true }): Transaction? {
        val held = h.phone.heldRows(person)
        val rows = h.phone.ledger(person).values.filter(which)
        val row = (if (random.nextInt(6) > 0) rows.filter { it.uid !in held } else rows).randomOrNull(random) ?: return null
        return h.home.run { h.home.people.getTransactionsForPersonNow(person).first { it.uid == row.uid } }
    }

    private fun Phone.hasHalf(person: Long, row: Row): Boolean =
        sideOf(person)?.entries?.values?.any { it.localUid == row.uid && !it.deleted && it.kind == Kind.Move && !it.hub } == true

    private fun tap(h: Handset) {
        val side = h.phone.sides.values.filter { it.connected }.randomOrNull(random) ?: return afterwards(h)
        val channel = side.channelId
        // Once in a while it is someone nobody is connected with.
        val person = if (random.nextInt(12) == 0) FRIEND else side.personId
        // A move that counts is rare enough, so it doesn't stay alone for long.
        if (random.nextInt(6) == 0 && h.phone.sides.values.any { s -> s.personId > 0 && s.rows.values.any { it.moveId.isNotEmpty() } }) return takeBack(h)
        when (random.nextInt(if (trouble) 36 else 33)) {
            in 0..4 -> newRow(amount()).let { row -> does(h, "records", "$row for $person") { recordEntries(listOf(row.entry(person))) } }
            7 -> (h.phone.sides.values.filter { it.connected }.map { it.personId } + FRIEND).map { newRow(amount()).entry(it) }
                .let { rows -> does(h, "records", "a split $rows") { recordEntries(rows) } }
            8, 9 -> entry(h, person)?.let { entry ->
                val half = h.phone.hasHalf(person, h.phone.ledger(person).getValue(entry.uid))
                val after = if (half || random.nextBoolean()) entry.copy(note = NOTES.random(random)) else entry.copy(amountMinor = amount())
                does(h, "edits", "$entry to $after") { editTransaction(after) }
            }
            10, 11 -> entry(h, person) { random.nextBoolean() || it.kind == Kind.Move }?.let { delete(h, it) }
            5 -> does(h, "settles up", "with $person") { settle(person) }
            // Their half of a move you made, which takes everyone's yes to delete.
            12 -> entry(h, person) { h.phone.hasHalf(person, it) }?.let { delete(h, it) } ?: does(h, "settles up", "with $person") { settle(person) }
            13 -> h.phone.ledger(person).values.randomOrNull(random)?.let { from ->
                reversing = person to from.timestamp
                does(h, "reverses", "with $person from ${from.uid}") { rollbackTo(person, from.timestamp) }
            }
            in 14..16 -> move(h)
            6, 17 -> takeBack(h)
            18 -> side.marks.filterValues { it == Mark.Kept }.keys.randomOrNull(random)?.let { uid ->
                side.offerPart(uid, around)?.let { ask(h, "offers again", listOf(it)) }
            }
            19 -> h.phone.ledger(person).values.sumOf { it.amountMinor }.takeIf { it > 0 }?.let { owed ->
                val paid = if (random.nextInt(4) > 0) owed else 100L
                val row = newRow(-paid).entry(person).copy(paidByUpi = true)
                does(h, "is paid", "by $person through the QR, $paid") { recordEntries(listOf(row)) }
            }
            in 20..26 -> answer(h, side)
            27 -> sameOne(h, side)
            28, 29 -> side.changes.values.filter { it.open && (it.mine || it.decider == Decider.Me) }.randomOrNull(random)?.let { c ->
                write(h, "withdraws ${c.id}", { _, _ -> emptySet() }) { gate.withdraw(setOf(c.id)) }
            }
            30 -> if (random.nextInt(25) == 0) leave(h, side)
            31 -> if (h === you) moveFromGroup()
            32 -> if (h === you) undoFromGroup()
            33 -> if (random.nextInt(4) == 0) change(h, "compares $channel again") { it.with(channel, it.sides.getValue(channel).askToCompare(around)) }
            34 -> if (random.nextInt(8) == 0) {
                relay.now += 31 * DAY
                relay.cleanup()
                story += "relay: a month goes by"
            }
            35 -> if (random.nextInt(8) == 0 && side.stage != Stage.Pairing) {
                val old = h.oldLedgers.getValue(channel)
                change(h, "restores $channel", (old.keys + side.rows.keys)) { it.with(channel, it.sides.getValue(channel).replaced(old, side.cleared, around)) }
                count("restored")
            }
        }
    }

    private fun Row.entry(person: Long) = Transaction(
        personId = person, amountMinor = amountMinor, timestamp = timestamp, note = note, uid = uid, fromShare = fromPeer
    )

    private fun delete(h: Handset, entry: Transaction) = does(h, "deletes", "$entry") { deleteTransaction(entry) }

    /** Remove connection, or deleting the person, which ends it as well. */
    private fun leave(h: Handset, side: Side) {
        if (random.nextInt(3) > 0) {
            change(h, "removes ${side.channelId}") { it.remove(side.channelId, around) }
            count("removed")
            return
        }
        val person = h.home.run { h.home.people.getPersonNow(side.personId)!! }
        val gone = h.phone.ledger(person.id).keys
        write(h, "deletes ${person.name}", { _, _ -> gone }) { ledger.deletePerson(person) }
        count("deleted a person")
    }

    private fun move(h: Handset) {
        val connected = h.phone.sides.values.filter { it.personId > 0 }.map { it.personId }
        // Between the two who are connected more often than not, since that is the hard one.
        val (from, to) = (if (connected.size > 1 && random.nextBoolean()) connected else connected + FRIEND).distinct().shuffled(random).take(2)
            .takeIf { it.size == 2 } ?: return
        val owed = h.phone.ledger(from).values.sumOf { it.amountMinor }
        val youOwe = (owed < 0) != (random.nextInt(10) == 0)
        val note = NOTES.random(random)
        // What each of them reads says nothing of the other one.
        val words = listOf(from, to).associateWith { "$SAID $note" }
        val amount = kotlin.math.abs(amount())
        does(h, "moves", "$amount from $from to $to") { moveDebt(from, to, amount, youOwe, note, words) }
    }

    /** Takes a move back, or puts it back by reversing only what took it back. */
    private fun takeBack(h: Handset) {
        val people = h.phone.sides.values.map { it.personId }.filter { it > 0 } + FRIEND
        val entry = people.shuffled(random).firstNotNullOfOrNull { p -> entry(h, p) { it.moveId.isNotEmpty() } } ?: return
        val person = entry.personId
        val turns = h.phone.ledger(person).values.filter { it.moveId == entry.moveId }.sortedBy { it.timestamp }
        if (turns.size % 2 == 1) return does(h, "takes back", "$entry") { takeBackMove(entry) }
        reversing = person to turns.last().timestamp
        does(h, "reverses", "with $person from ${turns.last().uid}, which took a move back") { rollbackTo(person, turns.last().timestamp) }
    }

    private fun moveFromGroup() {
        val groups = you.home.groups
        if (you.home.run { groups.memberIdsNow(GROUP).size } < 2) return
        val people = you.home.run { groups.memberIdsNow(GROUP) }
        val payer = people.random(random)
        val amount = kotlin.math.abs(amount()) * people.size
        val expense = Expense(groupId = GROUP, description = "Hotel", amountMinor = amount, paidByPersonId = payer, timestamp = around.now)
        you.home.run { groups.recordExpense(expense, evenShares(amount, people)) }
        val plan = you.home.run { settlePlan(people, groups.expensesNow(GROUP), groups.sharesNow(GROUP), simplify = groups.simplifyNow(GROUP) != false) }
        val waiting = you.phone.waitingGroupPayments().map { it.first }.toSet()
        val all = moveLinesFor(plan.transfers, SELF)
        // The sheet leaves out whoever is being waited for. If it didn't, nothing could be moved.
        val stale = waiting.isNotEmpty() && random.nextInt(8) == 0
        val lines = (if (stale) all else all - waiting).map { (person, owed) -> MoveLine(person, owed, owed) }
        if (lines.isEmpty()) return
        val before = you.phone
        var receipt: MoveReceipt? = null
        write(you, "moves the group to the ledger: $lines, with $waiting waiting", { old, new -> alone("records", old, new) }) {
            receipt = trips.moveToLedger(GROUP, "Goa", lines)
        }
        if (stale && all.keys.any { it in waiting }) {
            if (receipt != null) fail("$receipt moved what waits already")
            return
        }
        val moved = receipt ?: fail("the group wouldn't move $lines")
        noteNew(you, before)
        val wanted = you.home.without { } + lines.filter { l -> before.sideOf(l.personId)?.connected == true }
            .map { Transaction(personId = it.personId, amountMinor = it.ledgerAmountMinor) }
        checkEffect(you, "moves the group", before, you.phone, wanted)
        you.moved = moved
        count("moved from the group")
        if (moved.waiting.isNotEmpty()) count("waits in the group")
    }

    private fun undoFromGroup() {
        val receipt = you.moved ?: return
        you.moved = null
        undoing = true
        write(you, "undoes the group's move", { _, _ -> receipt.entryUids.toSet() }) { trips.undoMove(receipt) }
        undoing = false
        count("undone in the group")
    }

    private fun noteAgreed(h: Handset, channel: String, change: Change) {
        change.lines.forEach { agreed.getOrPut(wish(h, channel, it)) { HashSet() } += h.name }
        saidYes.getOrPut(change.id) { HashSet() } += h.name
    }

    private fun answer(h: Handset, side: Side, all: Boolean = false) {
        if (side.stage != Stage.Active || !side.connected) return
        val some = side.toAnswer().filter { all || random.nextInt(3) > 0 }
        val (yes, rest) = some.partition { random.nextInt(4) > 0 }
        val (no, had) = rest.partition { random.nextInt(3) > 0 }
        val (forOthers, plain) = yes.partition { it.decider == Decider.Me }
        val channel = side.channelId
        plain.forEach { noteAgreed(h, channel, it) }
        if (plain.isNotEmpty()) write(h, "approves ${plain.map { it.id }} on $channel", { _, _ -> emptySet() }) { gate.approve(side.personId, plain.map { it.id }.toSet()) }
        if (no.isNotEmpty()) write(h, "declines ${no.map { it.id }} on $channel", { _, _ -> emptySet() }) { gate.decline(side.personId, no.map { it.id }.toSet()) }
        if (had.isNotEmpty()) change(h, "has ${had.map { it.id }} on $channel already") { it.answer(channel, emptySet(), emptySet(), around, had.map { c -> c.id }.toSet()) }
        forOthers.forEach { approveForOthers(h, side, it) }
    }

    /** Their half of a move this phone made: the others in it are asked too. */
    private fun approveForOthers(h: Handset, side: Side, change: Change) {
        val before = h.phone
        h.home.told = Outcome.Done
        // Only now is it known whom this yes asks, and they have to have been asked before any of it counts.
        everyone[change.id] = setOf(h.name)
        write(h, "approves ${change.id} for the others too", { _, _ -> emptySet() }) { gate.approve(side.personId, setOf(change.id)) }
        (h.home.told as? Outcome.Refused)?.let {
            if (h.phone != before) fail("$h was told ${it.why}, and something changed")
            count("refused ${it.why}")
            return
        }
        noteAgreed(h, side.channelId, change)
        val others = h.phone.sides.values.filter { it !== h.phone.sides[side.channelId] }.mapNotNull { s -> s.changes[change.id]?.let { s to it } }
        others.forEach { (s, part) -> part.lines.forEach { asked.getOrPut(wish(h, s.channelId, it)) { HashSet() } += h.name } }
        everyone[change.id] = others.map { other(h, it.first.channelId).name }.toSet() + h.name
        // Whatever goes from here goes from the other person in the move too, by as much.
        val gone = before.ledger(side.personId).getValue(side.entries.getValue(change.lines.single().uid).localUid)
        val halves = others.flatMap { (s, part) -> part.lines.map { s.rows.getValue(s.entries.getValue(it.uid).localUid) } } +
            h.phone.loose[change.id].orEmpty().map { h.phone.ledger(it.personId).getValue(it.line.localUid) }
        if (gone.moveId.isNotEmpty() && halves.isNotEmpty() && halves.sumOf { it.amountMinor } != -gone.amountMinor) fail("$h deletes $gone with $halves")
        count("approved and asked ${others.size}")
    }

    private fun sameOne(h: Handset, side: Side) {
        val pairs = side.toAnswer().flatMap { theirs ->
            side.changes.values.filter { it.mine && it.open && it.lines.size == 1 && theirs.lines.size == 1 && looksLikeTheSame(it.lines[0], theirs.lines[0]) }
                .map { theirs to it }
        }
        val (theirs, mine) = pairs.randomOrNull(random) ?: return
        change(h, "says that ${theirs.id} and its own ${mine.id} are the same") { phone ->
            phone.sayTheSame(side.channelId, theirs.id, mine.id, around).also {
                if (it != phone) {
                    noteAgreed(h, side.channelId, theirs)
                    count("said the same")
                }
            }
        }
    }

    private fun afterwards(h: Handset) {
        val side = h.phone.sides.values.filter { it.ended }.randomOrNull(random) ?: return
        val left = side.leftWaiting()
        if (left.isEmpty()) return
        change(h, "keeps some of what was waiting", left.flatMap { c -> c.lines.map { it.localUid } }.toSet()) {
            it.with(side.channelId, side.keepLeftWaiting(left.filter { random.nextBoolean() }.map { c -> c.id }.toSet()))
        }
    }

    // ---------------------------------------------------------------------------------------------
    // The run
    // ---------------------------------------------------------------------------------------------

    private fun connect(channel: String, them: Handset, person: Long) {
        val yourRows = ArrayList<Row>()
        val theirRows = ArrayList<Row>()
        val yourCleared = HashSet<String>()
        val theirCleared = HashSet<String>()
        repeat(random.nextInt(7)) {
            val mine = newRow(amount())
            val theirs = mine.copy(amountMinor = -mine.amountMinor, fromPeer = true)
            when (random.nextInt(7)) {
                0 -> { yourRows += mine; theirRows += theirs }
                1 -> { yourRows += mine; theirRows += theirs.copy(amountMinor = amount()) }
                2, 3 -> { yourRows += mine; theirRows += newRow(-mine.amountMinor).copy(timestamp = mine.timestamp + random.nextLong(3 * DAY)) }
                4 -> yourRows += mine
                5 -> theirRows += theirs.copy(fromPeer = false)
                else -> if (random.nextBoolean()) { yourRows += mine; theirRows += newRow(theirs.amountMinor, Kind.Opening); theirCleared += mine.uid }
                else { theirRows += theirs; yourRows += newRow(mine.amountMinor, Kind.Opening); yourCleared += mine.uid }
            }
        }
        val yoursInvites = random.nextBoolean()
        val (maker, joiner) = if (yoursInvites) you to them else them to you
        relay.invite(maker.name, "invite $channel", 600)
        relay.join(joiner.name, "invite $channel", channel, "key")
        relay.accept(maker.name, "invite $channel")
        fun side(h: Handset, personId: Long, rows: List<Row>, cleared: Set<String>) {
            val side = Side(channel, personId, inviter = h === maker, rows = rows.associateBy { it.uid }, cleared = cleared)
            h.home.connect(side)
            h.phone = h.home.load()
            if (h === maker) change(h, "makes the QR for $channel") { it.with(channel, it.sides.getValue(channel).greet(h.name, "INR", around)) }
            h.oldLedgers[channel] = side.rows
            side.rows.values.forEach { had += Triple(channel, h.name, it.amountMinor) }
        }
        side(you, person, yourRows, yourCleared)
        side(them, YOU, theirRows, theirCleared)
    }

    private fun people(h: Handset, names: Map<Long, String>) = h.home.run {
        names.forEach { (id, name) -> h.home.people.insertPerson(Person(id = id, name = name, isSelf = id == SELF)) }
    }

    fun run() = try {
        begin()
    } catch (e: Exception) {
        fail("$e", e)
    }

    private fun begin() {
        handsets.forEach { relay.register(it.name) }
        people(you, mapOf(RONDU to "Rondu", SASTI to "Sasti", FRIEND to "Friend", SELF to "You"))
        people(rondu, mapOf(YOU to "Parth", FRIEND to "Friend", SELF to "You"))
        people(sasti, mapOf(YOU to "Parth", FRIEND to "Friend", SELF to "You"))
        you.home.run {
            you.home.groups.insertGroup(Group(id = GROUP, name = "Goa", createdAt = 0, simplifyDebts = seed % 2 == 0L))
            you.home.groups.addMembers(listOf(SELF, RONDU, SASTI, FRIEND).map { GroupMember(GROUP, it) })
        }
        connect(WITH_RONDU, rondu, RONDU)
        connect(WITH_SASTI, sasti, SASTI)
        // Half the runs are about the first connection, and half about what comes after it.
        if (random.nextBoolean()) everyoneAnswers()
        val taps = 2 + random.nextInt(6)
        // In half of them it all comes to rest midway, so that what was agreed gets taken back as well.
        val rest = if (random.nextBoolean()) steps / 2 else -1
        repeat(steps) { step ->
            if (step == rest) {
                story += "--- an evening when everyone answers"
                handsets.forEach { it.online = true }
                repeat(2) { everyoneAnswers() }
            }
            val h = handsets.random(random)
            when (random.nextInt(24)) {
                in 0 until taps -> tap(if (random.nextBoolean()) you else h)
                22 -> h.online = random.nextInt(4) > 0
                23 -> {
                    // The app was killed. Only what was stored is left.
                    h.answers.clear()
                    relay.now += random.nextLong(DAY / 4)
                }
                else -> network(h)
            }
        }
        finish()
    }

    private fun everyoneAnswers() {
        drain()
        handsets.forEach { h -> h.phone.sides.keys.forEach { answer(h, h.phone.sides.getValue(it), all = true) } }
        drain()
    }

    private fun finish() {
        story += "--- everyone is online"
        handsets.forEach { it.online = true }
        repeat(30) {
            drain()
            // A comparing that a phone starts by itself may have to wait for the next day.
            relay.now += 2 * DAY
            drain()
            if (handsets.all { h -> h.phone.sides.values.none { s -> s.changes.values.any { it.open } } }) return checkEnd()
            handsets.forEach { h -> h.phone.sides.keys.forEach { answer(h, h.phone.sides.getValue(it), all = true) } }
        }
        fail("stuck: " + handsets.joinToString { h -> "$h ${h.phone.sides.mapValues { s -> s.value.changes.values.filter { it.open } }}" })
    }

    private fun drain() {
        repeat(200) {
            val before = handsets.map { it.phone }
            for (h in handsets) {
                h.phone.sides.keys.filter { it !in h.toldRelay }.forEach { post(h, it, 32) }
                h.answers.toList().forEach { take(h, it) }
                h.answers.clear()
                do {
                    fetch(h)
                    val answer = h.answers.removeLastOrNull() ?: break
                    take(h, answer)
                } while (answer.more)
            }
            if (before == handsets.map { it.phone }) return
        }
        fail("the phones never stop talking")
    }

    private fun checkEnd() {
        for ((channel, them) in others) {
            val mine = you.phone.sides.getValue(channel)
            val theirs = them.phone.sides.getValue(channel)
            for ((h, side) in listOf(you to mine, them to theirs)) {
                if (side.outbox.isNotEmpty()) fail("$h still has something to send on $channel: ${side.outbox}")
                if (side.ended) continue
                if (side.stage != Stage.Active) fail("$h is left ${side.stage} on $channel")
                if (side.wantsCompare) fail("$h is left wanting to compare $channel")
                val adrift = side.onlyHere().filter { it.uid !in side.marks }
                if (adrift.isNotEmpty()) fail("$h has entries that were never offered: $adrift")
            }
            if (mine.ended != theirs.ended) fail("$channel ended for one of them only")
            val a = mine.entries.values.filter { !it.deleted }.associate { it.uid to (it.version to it.amountMinor) }
            val b = theirs.entries.values.filter { !it.deleted }.associate { it.uid to (it.version to -it.amountMinor) }
            if (a != b && !(mine.ended && channel in lost)) fail("$channel: you count $a and $them counts $b")
            checkOrder(channel, them, mine, theirs)
        }
        checkMoves()
        relay.cleanup()
        val open = others.keys.count { !you.phone.sides.getValue(it).ended }
        val left = relay.counts
        if (left["channels"] != open || left["envelopes"] != 0) fail("the relay still keeps $left with $open connected")
    }

    /** The first word about a change is the one that counts, in the order the relay gave them. */
    private fun checkOrder(channel: String, them: Handset, mine: Side, theirs: Side) {
        if (channel in lost) return
        for (id in mine.changes.keys intersect theirs.changes.keys) {
            val (a, b) = mine.changes.getValue(id) to theirs.changes.getValue(id)
            // Taken back just as the histories were compared, which is all that the other phone knows of it.
            val tookBack = setOf(a.state, b.state) == setOf(ChangeState.Withdrawn, ChangeState.Void)
            if (a.state != b.state && !tookBack) fail("$channel: $id ended as ${a.state} for you and ${b.state} for $them")
        }
        val author = HashMap<String, String>()
        val word = HashMap<String, String>()
        for ((seq, entry) in log[channel].orEmpty()) {
            val (who, op) = entry
            when (op) {
                is Op.Change -> author.putIfAbsent(op.id, who)
                is Op.Pairs -> mine.changes.values.filter { it.what == What.Offer && it.seq == seq }.forEach { author[it.id] = who }
                is Op.Answer -> {
                    op.yes.forEach { if (it in author) word.putIfAbsent(it, "yes") }
                    (op.no + op.had).forEach { if (it in author) word.putIfAbsent(it, "no") }
                }
                is Op.Withdraw -> if (op.id in author) word.putIfAbsent(op.id, "withdrawn")
                // Another yes may have ended the one it keeps, which no message says in words. A yes to the
                // one it drops decides only if that counted: it can have come after the offer was void.
                is Op.Same -> if (
                    word[op.keep] == null && mine.changes[op.keep]?.state == ChangeState.Applied &&
                    mine.changes[op.drop]?.state != ChangeState.Applied
                ) {
                    word[op.keep] = "yes"
                    word.putIfAbsent(op.drop, "same")
                }
                // Everything that waits ends here.
                is Op.Hello, is Op.Compare, is Op.Leave -> author.keys.forEach { word.putIfAbsent(it, "over") }
                else -> Unit
            }
        }
        for ((id, first) in word) {
            val change = mine.changes[id] ?: continue
            if (id !in theirs.changes) continue
            count("first word $first")
            val counts = change.state == ChangeState.Applied
            if (first != "yes" && counts) fail("$channel: $change counts, and the first word on it was $first")
            val alone = change.decider == Decider.Nobody && change.what != What.Offer
            if (first == "yes" && alone && !counts) fail("$channel: the first word on $change was yes, and it doesn't count")
        }
    }

    /** A move is on every phone it belongs to, or on none. */
    private fun checkMoves() {
        for ((id, people) in everyone) {
            if (people.size < 2) continue
            val states = others.keys.mapNotNull { channel ->
                val sides = listOf(you, others.getValue(channel)).map { it.phone.sides.getValue(channel) }
                // Someone who removed the connection in between is the one gap, and a compare asks again.
                if (channel in lost || sides.any { it.ended } || log.getValue(channel).values.count { it.second is Op.Compare } > 0) null
                else sides.map { it.changes[id]?.state }
            }.flatten().filterNotNull()
            if (states.toSet().size > 1 && states.any { it == ChangeState.Applied }) fail("the move $id is $states")
            if (states.isNotEmpty() && states.all { it == ChangeState.Applied }) count("moved for everyone")
        }
    }

    companion object {
        /** Later than any day a test runs on, so that the app's own clock never gets ahead of it. */
        const val START = 2_000_000_000_000L
        const val WITH_RONDU = "you-rondu"
        const val WITH_SASTI = "you-sasti"
        const val YOU = 1L
        const val RONDU = 1L
        const val SASTI = 2L

        /** Someone nobody is connected with. */
        const val FRIEND = 3L
        const val SELF = 9L
        const val GROUP = 5L
        const val FROM_GROUP = "From Goa"

        /** Leads what the others in a move are told of it. */
        const val SAID = "Words for you."

        /** How many steps it takes, on average, until a phone dies in the middle of one. */
        const val DIES_ONE_IN = 40
        val NOTES = listOf("Lunch", "Auto", "Chai", "")

        /** How much of what happened a failure prints. */
        val STORY_LINES = System.getenv("SIMULATOR_STORY")?.toInt() ?: 60
    }
}
