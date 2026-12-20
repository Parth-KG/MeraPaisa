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
import com.kg.merapaisa.sync.wire.Standing
import com.kg.merapaisa.sync.wire.What
import com.kg.merapaisa.sync.wire.decodeMessage
import com.kg.merapaisa.sync.wire.encodeMessage
import com.kg.merapaisa.sync.wire.mirrored
import com.kg.merapaisa.sync.store.GroupPayment
import com.kg.merapaisa.sync.store.toTransaction
import kotlin.random.Random

/**
 * Three phones, two connections, and you in the middle, doing things in any order while the network
 * loses answers, repeats and delays them, and phones die between any two steps.
 *
 * Every tap goes the way it does in the app: through the repositories, the gate and the rules into a
 * ledger, which [home] makes, and back out of it before the next step.
 *
 * What it checks:
 * - a tap leaves the ledger as it would have before anyone could connect, at once, or changes nothing;
 * - a message changes only the entries it is about;
 * - both phones have the same of every message, and it is what [Reference] makes of it;
 * - a comparing adds to each phone what only the other one had, or nothing where the two balances agree;
 * - nothing that is disputed counts, and a move counts for everyone in it or for nobody.
 *
 * Everything follows from [seed], so a failure can be run again.
 *
 * Two who are connected no more, or one of whom has a new phone, connect again now and then.
 *
 * With [trouble] the relay also forgets what nobody fetched for 30 days, ledgers are replaced by old
 * backups, and people ask to compare again.
 */
class Simulator(
    private val seed: Long,
    private val trouble: Boolean,
    private val steps: Int = 500,
    start: Long = START,
    /** Given each phone after every step of it, for a test of what its screens would say. */
    private val look: (phone: Phone, now: Long) -> Unit = { _, _ -> },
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

        /** Moves made here, by the turn, with the two people in them and the row that is each one's half. */
        val turns = HashMap<String, Map<Long, String>>()

        /** What it was told had come to nothing. */
        val told = HashSet<String>()
        var online = true
        val answers = ArrayList<FakeRelay.Answer>()
        val toldRelay = HashSet<String>()
        val oldLedgers = HashMap<String, Map<String, Row>>()

        /** Connections that both have said yes to, and that this phone hasn't begun. */
        val toBegin = ArrayList<() -> Unit>()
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
    /** Who is at the other end, by connection. */
    private val ends = HashMap(mapOf(WITH_RONDU to rondu, WITH_SASTI to sasti))

    /** The same without those that a newer one has taken the place of. */
    private val others = LinkedHashMap(ends)

    private fun other(h: Handset, channel: String) = if (h === you) ends.getValue(channel) else you

    // ---------------------------------------------------------------------------------------------
    // What people did, written down apart from the rules
    // ---------------------------------------------------------------------------------------------

    /** What the relay numbered, kept even after it forgets. */
    private val log = HashMap<String, MutableMap<Long, Pair<String, Op>>>()

    /** Changes that the relay got a second time, after it had forgotten the first. They do nothing then. */
    private val repeats = HashSet<Pair<String, Long>>()

    /** Connections on which something went missing, or a ledger was replaced. */
    private val lost = HashSet<String>()

    /** What both phones have after each message, from whichever was there first. */
    private class Both(val looks: Map<String, Look>, val versions: Map<String, List<Reference.Said>>, val squared: Pair<Long, Long>)

    private val after = HashMap<String, HashMap<Long, Both>>()
    private val reference = HashMap<String, Pair<Long, Reference>>()

    /** Changes that came to nothing, by connection and who made them. */
    private val void = HashSet<Triple<String, String, String>>()

    private fun fail(why: String, cause: Throwable? = null): Nothing = throw AssertionError(
        "Simulator(seed = $seed, trouble = $trouble): $why\n" + story.takeLast(STORY_LINES).joinToString("\n"), cause
    )

    private fun count(what: String) { seen[what] = (seen[what] ?: 0) + 1 }

    // ---------------------------------------------------------------------------------------------
    // One step of one phone, all of it or none, as a database transaction is
    // ---------------------------------------------------------------------------------------------

    private fun change(h: Handset, why: String, about: (Phone, Phone) -> Set<String>? = { _, _ -> emptySet() }, step: (Phone) -> Phone) =
        write(h, why, about) {
            book.transaction {
                val before = book.load()
                val after = step(before)
                if (after != before) book.save(before, after)
            }
        }

    /** [about] is which rows this may change, or null for a tap whose effect is checked by itself. */
    private fun write(h: Handset, why: String, about: (Phone, Phone) -> Set<String>?, act: suspend Home.() -> Unit) {
        val before = h.phone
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
        story += "$h: $why" + if (STORY_LINES > FEW) whatChanged(before, after) else ""
        h.phone = after
        about(before, after)?.let { checkRows(h, before, after, it) }
        checkStep(h, before, after)
        look(after, around.now)
        if (h === you) checkGroup(before, after)
    }

    /** For reading a run again: the rows that came and went with a step, by person. */
    private fun whatChanged(before: Phone, after: Phone): String = (before.people + after.people).joinToString("") { person ->
        val was = before.ledger(person)
        val now = after.ledger(person)
        val parts = (was.keys - now.keys).map { "-$it" } + (now.keys - was.keys).map { "+$it" } + was.keys.filter { it in now && now[it] != was[it] }.map { "~$it" }
        if (parts.isEmpty()) "" else " {$person: ${parts.joinToString(" ")}}"
    } + (before.aside.keys - after.aside.keys).joinToString("") { " {aside -$it}" } + (after.aside.keys - before.aside.keys).joinToString("") { " {aside +$it ${after.aside[it]?.turn}}" }

    private fun Phone.ledger(person: Long): Map<String, Row> = sideOf(person)?.rows ?: ledgers[person].orEmpty()

    private val Phone.people: Set<Long> get() = sides.values.map { it.personId }.toSet() + ledgers.keys

    /** Rows that go with these entries: their own, what closed along with them, and all the halves of a move made here. */
    private fun Phone.rowsOf(channel: String, uids: Collection<String>): Set<String> {
        val side = sides[channel] ?: return emptySet()
        return uids.flatMap { uid ->
            val entries = listOfNotNull(side.agreed.entries[uid], side.shown.entries[uid])
            val moves = entries.filter { it.hub && it.turn.isNotEmpty() }.map { moveOf(it.turn) }.toSet()
            // What a Settle up had closed here isn't closed any more once both have it.
            val here = entries.map { it.localUid }.toSet()
            val opens = (side.agreed.entries.values + side.shown.entries.values).filter { it.closes.keys.any { uid -> uid in here } }.mapNotNull { it.closing?.uid }
            opens + entries.flatMap { listOfNotNull(it.localUid, it.closing?.uid) } +
                people.flatMap { ledger(it).values }.filter { it.moveId in moves }.map { it.uid } +
                aside.values.map { it.row }.filter { it.moveId in moves }.map { it.uid } +
                sides.values.flatMap { s -> s.shown.entries.values.filter { it.turn.isNotEmpty() && moveOf(it.turn) in moves }.map { it.localUid } }
        }.toSet()
    }

    private fun about(channel: String, uids: (Phone) -> Collection<String>): (Phone, Phone) -> Set<String> =
        { before, after -> uids(before).let { before.rowsOf(channel, it) + after.rowsOf(channel, it) } + uids(after).let { before.rowsOf(channel, it) + after.rowsOf(channel, it) } }

    private fun checkRows(h: Handset, before: Phone, after: Phone, allowed: Set<String>) {
        for (person in before.people + after.people) {
            val was = before.ledger(person)
            val now = after.ledger(person)
            val changed = (was.keys + now.keys).filter { was[it] != now[it] && it !in allowed && was[it]?.let { old -> now[it]?.isStill(old) } != true }
            if (changed.isNotEmpty()) fail("$h's ledger for $person changed with nobody saying so: ${changed.map { was[it] to now[it] }}")
        }
    }

    /**
     * Half of a move whose other half is gone stops being one, which is nobody else's business. What kind of
     * entry it is, is only stored for those that both phones have.
     */
    private fun Row.isStill(old: Row) = this == old.copy(moveId = moveId.takeIf { it.isEmpty() } ?: old.moveId, kind = kind)

    private fun checkStep(h: Handset, before: Phone, after: Phone) {
        for ((channel, new) in after.sides) {
            val old = before.sides[channel]
            if (new.stage == Stage.Lost && old?.stage != Stage.Lost) lost += channel
            h.told += new.undone.map { it.id }
            checkSide(h, channel, new)
            val still = old != null && old.stage == Stage.Active && new.stage == Stage.Active && new.connected && new.cursor == old.cursor
            if (still && looks(h, new) != looks(h, old!!)) fail("$h changed what both have on $channel without a message")
            // Once the connection is being removed, whatever is done here is for this ledger alone.
            if (new.stage == Stage.Active && new.connected && new.cursor != old?.cursor) compareWithOther(h, channel, new)
        }
        checkTurns(h, after)
        checkAside(h, after)
    }

    /** Half of a move set aside goes by its own turn wherever a connection has that, by the one before only while none does. */
    private fun checkAside(h: Handset, phone: Phone) {
        if (phone.aside.isEmpty()) return
        val turns = phone.turns().keys
        val behind = phone.aside.values.filter { it.row.turn() in turns && it.turn != it.row.turn() }
        if (behind.isNotEmpty()) fail("$h has $behind set aside by an older turn than their own, which a connection has")
    }

    /** Nothing that is disputed counts, and what does is in the ledger as both have it. */
    private fun checkSide(h: Handset, channel: String, side: Side) {
        val counting = side.shown.entries.values.filter { it.counting != null }
        for (entry in side.shown.entries.values) {
            val row = side.rows[entry.localUid]
            val wanted = when {
                entry.dispute == Dispute.Entry || entry.held == false -> null
                entry.dispute == Dispute.Change -> entry.before?.row
                entry.held == true -> entry.now.row ?: entry.before?.row
                else -> entry.now.row
            }
            // Another entry of the same name can be this phone's own.
            if (row != wanted && side.personId > 0 && !(wanted == null && counting.any { it.localUid == entry.localUid })) fail("$h has $row for $entry")
            val closing = entry.closing
            if (closing != null && closing.amountMinor != 0L && (side.rows[closing.uid] != null) != (wanted != null) && side.personId > 0) fail("$h has ${side.rows[closing.uid]} closing for $entry")
            if (entry.dispute == Dispute.Entry && entry.maker == By.Nobody) fail("$h has nobody to settle $entry with")
        }
        if (counting.map { it.localUid }.toSet().size != counting.size) fail("$h counts a row for two entries")
        val closed = counting.map { it.localUid }.filter { side.isClosed(it) }
        if (closed.isNotEmpty() && side.personId > 0) fail("$h has closed $closed here, and the other person counts it")
        if (!side.connected || side.personId < 0) return
        if (side.stage == Stage.Active && side.wantsCompare && channel !in lost) fail("$h thinks that the two phones disagree on $channel, at ${side.tallies}, having heard ${side.heard}")
        val stray = side.marks.keys - side.rows.keys
        if (stray.isNotEmpty()) fail("$h marks rows that are gone: $stray")
        val both = counting.map { it.localUid }.filter { it in side.marks }
        if (both.isNotEmpty()) fail("$h marks $both as only here")
    }

    /** On the phone that made a move, its two halves come to nothing together, whoever has disputed it. */
    private fun checkTurns(h: Handset, phone: Phone) {
        if (h.turns.isEmpty()) return
        val broken = phone.sides.values.filter { it.channelId in lost || it.personId < 0 }.map { it.personId }.toSet()
        h.turns.entries.removeAll { (turn, people) ->
            if (people.keys.any { it in broken || it !in phone.people }) return@removeAll false
            val halves = people.mapNotNull { (person, uid) -> phone.ledger(person)[uid] }
            // Without its link a half stands for itself, as it always did.
            if (halves.any { it.moveId.isEmpty() }) return@removeAll true
            if (halves.sumOf { it.amountMinor } != 0L) fail(
                "$h has only $halves of the move $turn between $people: " + phone.people.associateWith { p -> phone.ledger(p).values.filter { it.moveId == moveOf(turn) } } +
                    " and ${phone.aside} and " + phone.sides.values.map { s -> s.shown.entries.values.filter { it.turn.startsWith(moveOf(turn) + "@") } }
            )
            false
        }
    }

    private fun nameOf(h: Handset, channel: String, by: By) = when (by) { By.Me -> h.name; By.Them -> other(h, channel).name; By.Nobody -> null }
    private fun seen(h: Handset, row: Row?) = row?.amountMinor?.let { if (h === you) it else -it }

    /** What each entry was and is, and whoever made it that. */
    private fun versions(h: Handset, side: Side): Map<String, List<Reference.Said>> = side.agreed.entries.mapValues { (_, e) ->
        listOfNotNull(e.before, e.now).map { Reference.Said(nameOf(h, side.channelId, it.by), it.seq, seen(h, it.row)) }
    }

    private fun looks(h: Handset, side: Side): Map<String, Look> {
        fun seen(row: Row?) = seen(h, row)
        return side.agreed.entries.mapValues { (_, e) ->
            Look(nameOf(h, side.channelId, e.maker), seen(e.counting), seen(e.now.row), when (e.dispute) { Dispute.None -> ""; Dispute.Change -> "change"; Dispute.Entry -> "whole" }, e.fixed, e.held)
        }
    }

    /** After the same message both phones have the same, and it is what the second reading of the rules says. */
    private fun compareWithOther(h: Handset, channel: String, side: Side) {
        val seq = side.cursor
        val squared = side.agreed.squaredByMe to side.agreed.squaredByThem
        val mine = Both(
            looks(h, side),
            versions(h, side),
            if (h === you) squared else squared.second to squared.first
        )
        val theirs = after.getOrPut(channel) { HashMap() }.putIfAbsent(seq, mine)
        if (theirs != null) {
            count("both the same")
            if (theirs.looks != mine.looks) fail("$channel after $seq: $h has ${mine.looks.entries - theirs.looks.entries} and the other ${theirs.looks.entries - mine.looks.entries}")
            if (theirs.versions != mine.versions) fail("$channel after $seq: $h has the versions ${mine.versions.entries - theirs.versions.entries} and the other ${theirs.versions.entries - mine.versions.entries}")
            if (theirs.squared != mine.squared) fail("$channel after $seq: $h last squared ${mine.squared} and the other ${theirs.squared}")
            return
        }
        val messages = log.getValue(channel)
        val last = messages.getValue(seq)
        if (last.second is Op.Pairs) {
            val moves = side.agreed.entries.values.filter { it.kind == Kind.Move }.map { it.uid }.toSet()
            reference[channel] = seq to Reference(you.name, other(you, channel).name, mine.looks, moves, mine.versions)
            return
        }
        val (from, read) = reference[channel] ?: return
        // Where the other phone was first to get past this message, the reading has been there.
        if (seq <= from) return
        for (n in from + 1..seq) {
            if (channel to n in repeats) continue
            val (who, op) = messages.getValue(n)
            if (!read.read(n, who, op) && op is Op.Change && op.what != What.Count) void += Triple(channel, who, op.id)
        }
        reference[channel] = seq to read
        val wanted = read.looks()
        if (wanted != mine.looks) fail("$channel after $seq: $h has ${mine.looks.entries - wanted.entries}, and it should be ${wanted.entries - mine.looks.entries}")
    }

    /** The group's side of Move to your ledger: paid there for as long as its entry hasn't been taken back. */
    private fun checkGroup(before: Phone, after: Phone) {
        val paid = you.home.run { you.home.groups.expensesNow(GROUP) }.map { it.uid }.toSet()
        fun Side.payments() = shown.entries.values.filter { it.payment.isNotEmpty() }.associate { it.localUid to (it to GroupPayment.read(it.payment)!!.expense.uid) }
        for ((channel, side) in after.sides) {
            if (side.personId < 0 || side.personId !in you.home.run { you.home.groups.memberIdsNow(GROUP) }) continue
            val now = side.payments()
            now.filterKeys { it !in paidByHand }.forEach { (uid, e) -> if (e.second !in paid) fail("the group isn't paid for $uid, ${e.first}") }
            before.sideOf(side.personId)?.payments().orEmpty().filterKeys { it !in now && it !in side.rows }.values
                .filter { it.first.dispute == Dispute.Entry && it.second in paid }
                .forEach { fail("the group is still paid for ${it.first}, which was taken back") }
        }
    }

    /** Entries whose payment went by undoing the move. */
    private val paidByHand = HashSet<String>()

    // ---------------------------------------------------------------------------------------------
    // The network
    // ---------------------------------------------------------------------------------------------

    private fun post(h: Handset, channel: String, atMost: Int) {
        // The numbers are stored before anything is sent, so a phone that dies sends the same again.
        change(h, "numbers its messages on $channel") { it.with(channel, it.sides.getValue(channel).compareIfNeeded(around).stamped()) }
        val batch = h.phone.sides.getValue(channel).toSend.take(atMost)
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
            val id = (out.op as? Op.Change)?.id
            if (id != null && place.any { (seq, said) -> seq < numbers.getValue(out.envelopeId) && (said.second as? Op.Change)?.id == id }) repeats += channel to numbers.getValue(out.envelopeId)
            if (place.put(numbers.getValue(out.envelopeId), h.name to out.op) == null) {
                story += "relay: $channel ${numbers[out.envelopeId]} from $h: ${out.op}${out.tally?.let { " $it" }.orEmpty()} number ${out.number}"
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
            if (channel !in h.phone.sides) continue
            for (envelope in got.envelopes) {
                if (left-- == 0) return
                if (envelope.seq > h.phone.sides.getValue(channel).cursor + 1) lost += channel
                val arrived = envelope.body?.let { body ->
                    val reading = decodeMessage(body.toByteArray())
                    Arrived.Theirs((reading as? Reading.Ok ?: fail("$h can't read $body")).message)
                } ?: Arrived.Own(envelope.id)
                val before = h.phone
                change(h, "applies $channel ${envelope.seq}", aboutMessage(h, channel, envelope.seq)) { it.receive(channel, envelope.seq, arrived, around) }
                checkCompared(h, channel, envelope.seq, before, h.phone)
                checkTold(h, before.sides.getValue(channel), h.phone.sides.getValue(channel), (arrived as? Arrived.Theirs)?.message?.op)
            }
            if (left-- == 0) return
            if (!answer.more || (got.envelopes.lastOrNull()?.seq == got.last)) {
                if (got.last > h.phone.sides.getValue(channel).cursor) lost += channel
                change(h, "has caught up on $channel") { it.caughtUp(channel, got.last, got.closed, around) }
            }
        }
        for (channel in answer.gone.filter { it in h.phone.sides }) {
            // Away for so long that the relay gave up on the last of it.
            if ((log[channel]?.keys?.max() ?: 0) > h.phone.sides.getValue(channel).cursor) lost += channel
            change(h, "hears that $channel is gone") { it.caughtUp(channel, 0, closed = true, around) }
            h.toldRelay += channel
        }
        tellRelay(h)
    }

    /** Which rows a message may change: those it names, and those of anything this phone did that it got ahead of. */
    private fun aboutMessage(h: Handset, channel: String, seq: Long): (Phone, Phone) -> Set<String> {
        val op = log.getValue(channel).getValue(seq).second
        val named: List<String> = when (op) {
            is Op.Change -> op.lines.map { it.uid } + op.id
            is Op.Pairs -> {
                val (yours, theirs) = histories(channel, op.start)
                val parts = yours + theirs
                val twice = yours.flatMap { it.entries }.associateBy { it.uid }.let { mine ->
                    theirs.flatMap { it.entries }.filter { e -> mine[e.uid].let { it != null && it.amountMinor != e.amountMinor } }.map { it.uid }
                }
                val alone = parts.flatMap { it.entries }.groupBy { it.uid }.filterValues { it.size == 1 }.keys
                parts.flatMap { part -> part.entries.filter { it.fresh || it.standing != Standing.Counts }.map { it.uid } + part.gone } + twice + alone
            }
            // A comparing, and the end of a connection, change nothing by themselves.
            else -> return { _, _ -> emptySet() }
        }
        val pending = h.phone.sides.getValue(channel).pending.flatMap { out ->
            when (val own = out.op) {
                is Op.Change -> own.lines.map { it.uid }
                else -> emptyList()
            }
        }
        val gone = if (op !is Op.Pairs) emptySet() else h.phone.sides.getValue(channel).ownHistory?.let { own ->
            own.localUids.filterIndexed { i, _ -> own.entries[i].uid in named }.toSet()
        }.orEmpty()
        return { before, after -> about(channel) { named + pending }(before, after) + gone }
    }

    /** Both histories of the comparing that [start] asked for, yours first, with all amounts as you see them. A part can have come twice. */
    private fun histories(channel: String, start: Long): Pair<List<Op.History>, List<Op.History>> {
        val parts = log.getValue(channel).values.mapNotNull { (who, op) -> (op as? Op.History)?.takeIf { it.start == start }?.let { who to it } }.distinctBy { (who, it) -> who to it.part }
        val (yours, theirs) = parts.partition { it.first == you.name }
        return yours.map { it.second } to theirs.map { it.second.mirrored() as Op.History }
    }

    /**
     * Nothing that somebody else did may change what is owed here without a word, and whatever can be disputed there
     * can be. Where messages were missed, the comparing that follows says what is different.
     */
    private fun checkTold(h: Handset, before: Side, after: Side, op: Op?) {
        val news = newsOf(before, after, op)
        val changed = op is Op.Change && after.stage == Stage.Active && before.agreed.sumMinor != after.agreed.sumMinor
        if (changed && news == null && after.personId >= 0) fail("$h isn't told of $op, which took ${before.agreed} to ${after.agreed}")
        val how = news?.disputes ?: return
        val asked = h.phone.disputeSeen(news.personId, news.uid, how == Dispute.Entry, news.seq, around)
        if (asked !is Asked.Ok && after.pending.none { it.mentions(news.uid) }) fail("$h can't dispute $news")
    }

    /**
     * A comparing in which nothing was disputed, deleted or under way: each phone gets what only the other one had,
     * or nothing, where the two came to the same without it. What each had stays, but for the amount of one that had two.
     */
    private fun checkCompared(h: Handset, channel: String, seq: Long, before: Phone, after: Phone) {
        val (inviter, op) = log.getValue(channel).getValue(seq)
        // It may have had this one before, or be past comparing.
        if (op !is Op.Pairs || before.sides.getValue(channel).cursor >= seq || before.sides.getValue(channel).stage != Stage.Matching || before.sides.getValue(channel).start != op.start || !before.sides.getValue(channel).connected || after.sides.getValue(channel).stage != Stage.Active) return
        val (yours, theirs) = histories(channel, op.start).let { (a, b) -> if (inviter == you.name) a to b else b to a }
            .let { (a, b) -> a.sortedBy { it.part }.flatMap { it.entries } to b.sortedBy { it.part }.flatMap { it.entries } }
        if ((yours + theirs).any { it.fresh || it.standing != Standing.Counts } || log.getValue(channel).values.any { (_, it) -> it is Op.History && it.start == op.start && it.gone.isNotEmpty() }) return
        if (before.aside.isNotEmpty() || after.aside.isNotEmpty()) return
        val left = yours.filterIndexed { i, _ -> op.same.none { it.first == i } } to theirs.filterIndexed { j, _ -> op.same.none { it.second == j } }
        val agree = left.first.sumOf { it.amountMinor } == left.second.sumOf { it.amountMinor }
        val mine = (inviter == h.name)
        val comes = (if (mine) theirs else yours).filterIndexed { i, _ ->
            op.same.none { (if (mine) it.second else it.first) == i } && i !in (if (mine) op.joinerKeeps else op.inviterKeeps)
        }
        val person = after.sides.getValue(channel).personId
        if (person < 0) return
        val was = before.ledger(person)
        val now = after.ledger(person)
        if ((was.keys - now.keys).isNotEmpty()) fail("$h lost ${was.filterKeys { it !in now }} by comparing $channel")
        val came = now.filterKeys { it !in was }.values.map { seen(h, it) }.sortedBy { it }
        val should = if (agree) emptyList() else comes.map { it.amountMinor as Long? }.sortedBy { it }
        if (came != should) fail("$h got $came by comparing $channel, and should have got $should")
        count(if (agree && comes.isNotEmpty()) "left as they were" else if (comes.isNotEmpty()) "added from the other phone" else "nothing to add")
        val goes = (if (mine) yours else theirs).filterIndexed { i, _ ->
            op.same.none { (if (mine) it.first else it.second) == i } && i !in (if (mine) op.inviterKeeps else op.joinerKeeps)
        }
        val first = before.sides.getValue(channel).agreed.entries.isEmpty()
        val told = Compared(
            matched = if (first) op.same.size else 0, theirs = if (agree) 0 else comes.size, mine = if (agree) 0 else goes.size,
            keptHere = if (agree) goes.size else 0, keptThere = if (agree) comes.size else 0
        ).takeIf { it != Compared() } ?: before.sides.getValue(channel).compared
        if (after.sides.getValue(channel).compared != told) fail("$h is told ${after.sides.getValue(channel).compared} of comparing $channel, and not $told")
        val twice = op.same.filter { (i, j) -> yours[i].amountMinor != theirs[j].amountMinor }
        if (twice.isEmpty() && was.any { (uid, row) -> now.getValue(uid).amountMinor != row.amountMinor }) fail("$h has other amounts after comparing $channel")
        if (twice.isNotEmpty()) count("two amounts")
    }

    private fun tellRelay(h: Handset) = h.phone.sides.values.filter { it.ended }.forEach { leaves(h, it.channelId) }

    private fun leaves(h: Handset, channel: String) {
        if (!h.toldRelay.add(channel)) return
        try {
            relay.leave(h.name, channel)
        } catch (e: Refused) {
            // It forgets a phone that has left every connection, so there is nothing to tell it then.
            if (e.error != "not_connected" && e.error != "unknown_device") fail("$h: the relay said $e")
        }
    }

    private fun network(h: Handset) {
        if (!h.online) return
        if (h.toBegin.isNotEmpty() && random.nextInt(3) == 0) return h.toBegin.removeAt(0)()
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
    private fun does(h: Handset, what: String, tell: String, act: suspend PersonRepository.() -> Unit): Boolean {
        val wanted = h.home.without(act)
        val before = h.phone
        h.home.told = Outcome.Done
        // Where the halves no longer match, the ledger has always let go of one without the other.
        val single = h.turns.filterValues { halves ->
            halves.values.count { uid -> wanted.any { it.uid == uid } } == 1 && halves.all { (person, uid) -> uid in before.ledger(person) }
        }
        h.turns -= single.keys
        write(h, "$what $tell", { _, _ -> null }) { ledger.act() }
        val told = h.home.told
        if (told is Outcome.Refused) {
            h.turns += single
            if (h.phone != before) fail("$h was told ${told.why}, and something changed")
            count("refused ${told.why}")
            return false
        }
        if (h.phone != before) count(what)
        checkEffect(h, what, before, h.phone, wanted)
        noteTurns(h, before)
        return true
    }

    /** Something said about an entry, which is nobody's business but that entry's. */
    private fun says(h: Handset, what: String, channel: String, uids: Collection<String>, act: suspend Home.() -> Unit): Boolean {
        val before = h.phone
        h.home.told = Outcome.Done
        write(h, "$what $uids on $channel", about(channel) { uids }, act)
        val told = h.home.told
        if (told is Outcome.Refused) {
            if (h.phone != before) fail("$h was told ${told.why}, and something changed")
            count("refused ${told.why}")
            return false
        }
        if (h.phone != before) count(what)
        return true
    }

    /** The ledger is at once what the same tap made it before anyone could connect. */
    private fun checkEffect(h: Handset, what: String, before: Phone, after: Phone, wanted: List<Transaction>) {
        val should = wanted.groupBy { it.personId }
        for (person in before.people + after.people) {
            val old = before.ledger(person)
            val new = after.ledger(person)
            // What a Settle up closed here alone was one entry with it before, and goes with it.
            val closed = old.keys.filter { uid -> uid !in new && should[person].orEmpty().none { it.uid == uid } }
                .mapNotNull { before.sideOf(person)?.shown?.byRow(it)?.closing?.uid }
            val theirs = should[person].orEmpty().filter { it.uid !in closed }.associateBy { it.uid }
            for (uid in old.keys) {
                val row = new[uid]
                val want = theirs[uid]
                if (row?.amountMinor != want?.amountMinor || row?.note != want?.note || row?.timestamp != want?.timestamp) fail("$h $what, and $row should be $want")
            }
            var sum = theirs.values.sumOf { it.amountMinor }
            // What a Settle up closed here stays closed, so a Reverse leaves it out.
            val side = before.sideOf(person)
            if ((what == "reverses" || what == "puts back") && person == reversing?.first && side?.connected == true && side.stage != Stage.Pairing) {
                val closings = side.shown.entries.values.mapNotNull { it.closing?.uid }
                // Except for what it took back as part of a move.
                val turned = theirs.values.filter { it.uid !in old }.map { it.moveId }.filter { it.isNotEmpty() }
                sum += old.values.filter { it.timestamp >= reversing!!.second && it.moveId !in turned && (side.isClosed(it.uid) || it.uid in closings) }.sumOf { it.amountMinor }
            }
            val comes = new.values.sumOf { it.amountMinor }
            if (comes != sum) fail("$h $what, and $person comes to $comes instead of $sum: ${new.values}, marked ${side?.marks}, closing ${side?.shown?.entries?.values?.filter { it.closing != null || it.closes.isNotEmpty() }?.map { listOf(it.uid, it.counting?.amountMinor, it.closing?.uid, it.closing?.amountMinor, it.closes) }}, before ${old.values}")
        }
    }

    /** Both halves of every turn of a move made just now. */
    private fun noteTurns(h: Handset, before: Phone) {
        val new = h.phone.people.flatMap { person ->
            h.phone.ledger(person).values.filter { it.moveId.isNotEmpty() && it.uid !in before.ledger(person) }.map { it.turn() to (person to it.uid) }
        }
        new.groupBy({ it.first }, { it.second }).filterValues { it.size == 2 }.forEach { (turn, halves) -> h.turns[turn] = halves.toMap() }
    }

    private var reversing: Pair<Long, Long>? = null

    private fun newRow(amount: Long, kind: Kind = Kind.Plain, moveId: String = "") = Row(
        around.newUid(), amount, around.now - random.nextLong(3 * DAY), NOTES.random(random), kind, moveId
    )

    private fun amount() = listOf(100L, 200L, 300L, -100L, -200L, -300L).random(random)

    /** An entry as a history shows it. */
    private fun entry(h: Handset, person: Long, which: (Row) -> Boolean = { true }): Transaction? {
        val row = h.phone.ledger(person).values.filter(which).randomOrNull(random) ?: return null
        return h.home.run { h.home.people.getTransactionsForPersonNow(person).first { it.uid == row.uid } }
    }

    private fun Phone.hasHalf(person: Long, row: Row): Boolean =
        sideOf(person)?.shown?.byRow(row.uid)?.let { it.kind == Kind.Move && !it.hub } == true

    private fun tap(h: Handset) {
        val side = h.phone.sides.values.filter { it.connected }.randomOrNull(random) ?: return afterwards(h)
        val channel = side.channelId
        // Once in a while it is someone nobody is connected with.
        val person = if (random.nextInt(12) == 0) FRIEND else side.personId
        // A move that counts is rare enough, so it doesn't stay alone for long.
        if (random.nextInt(6) == 0 && h.phone.sides.values.any { s -> s.personId > 0 && s.rows.values.any { it.moveId.isNotEmpty() } }) return takeBack(h)
        when (random.nextInt(if (trouble) 39 else 35)) {
            in 0..3 -> newRow(amount()).let { row -> does(h, "records", "$row for $person") { recordEntries(listOf(row.entry(person))) } }
            4 -> (h.phone.sides.values.filter { it.connected }.map { it.personId } + FRIEND).map { newRow(amount()).entry(it) }
                .let { rows -> does(h, "records", "a split $rows") { recordEntries(rows) } }
            in 5..7 -> entry(h, person)?.let { entry ->
                val after = if (random.nextInt(3) == 0) entry.copy(note = NOTES.random(random)) else entry.copy(amountMinor = amount())
                does(h, "edits", "$entry to $after") { editTransaction(after) }
            }
            in 8..10 -> entry(h, person) { random.nextBoolean() || it.kind == Kind.Move }?.let { delete(h, it) }
            11, 12 -> does(h, "settles up", "with $person") { settle(person) }
            13 -> h.phone.ledger(person).values.randomOrNull(random)?.let { from ->
                reversing = person to from.timestamp
                does(h, "reverses", "with $person from ${from.uid}") { rollbackTo(person, from.timestamp) }
            }
            in 14..16 -> move(h)
            17 -> takeBack(h)
            18 -> side.alone.keys.randomOrNull(random)?.let { uid -> says(h, "adds for both", channel, listOf(side.names[uid] ?: uid)) { gate.addForBoth(side.personId, uid) } }
            19 -> h.phone.ledger(person).values.sumOf { it.amountMinor }.takeIf { it > 0 }?.let { owed ->
                val paid = if (random.nextInt(4) > 0) owed else 100L
                val row = newRow(-paid).entry(person).copy(paidByUpi = true)
                does(h, "is paid", "by $person through the QR, $paid") { recordEntries(listOf(row)) }
            }
            20, 21 -> sameOne(h, side)
            in 22..26 -> dispute(h, side)
            in 27..30 -> settleDispute(h, side)
            31 -> if (random.nextInt(12) == 0) leave(h, side)
            32 -> if (h === you) moveFromGroup()
            33 -> if (h === you) undoFromGroup()
            34 -> if (random.nextBoolean()) afterwards(h) else connectAgain(h)
            35 -> if (random.nextInt(4) == 0) change(h, "compares $channel again") { it.with(channel, it.sides.getValue(channel).askToCompare(around)) }
            36 -> if (random.nextInt(8) == 0) {
                relay.now += 31 * DAY
                relay.cleanup()
                story += "relay: a month goes by"
            }
            37 -> if (random.nextInt(8) == 0 && side.stage != Stage.Pairing) {
                val old = h.oldLedgers.getValue(channel)
                lost += channel
                write(h, "restores $channel", { _, _ -> null }) {
                    book.transaction {
                        val before = book.load()
                        book.save(before, before.with(channel, before.sides.getValue(channel).replaced(old, side.cleared, around)).settleMoves(around))
                    }
                }
                count("restored")
            }
            38 -> if (random.nextInt(4) == 0 && side.stage != Stage.Pairing) merge(h, side)
        }
    }

    /** What an old backup has and the ledger hasn't comes back, and what is disputed stays out. */
    private fun merge(h: Handset, side: Side) {
        val (channel, person) = side.channelId to side.personId
        val outside = h.phone.outside().map { (whose, row) -> whose to row.uid }.toSet()
        val back = h.oldLedgers.getValue(channel).values.filter { it.uid !in side.rows && (person to it.uid) !in outside }
        if (back.isEmpty()) return
        // Half of a move that was gone counts again without the other one, as it does in any ledger.
        h.turns.entries.removeAll { (_, halves) -> halves.values.any { uid -> back.any { it.uid == uid } } }
        val was = h.phone.ledger(person)
        write(h, "merges ${back.map { it.uid }} into $channel", { before, after -> after.ledger(person).keys - before.ledger(person).keys }) {
            book.transaction {
                val before = book.load()
                people.insertTransactions(back.map { it.toTransaction(person) })
                val written = book.load()
                book.save(written, written.added(before, around))
            }
        }
        val came = h.phone.ledger(person).values.sumOf { it.amountMinor } - was.values.sumOf { it.amountMinor }
        if (came != back.sumOf { it.amountMinor }) fail("$h merged $back, and $came came")
        count("merged")
    }

    private fun dispute(h: Handset, side: Side) {
        val theirs = side.shown.entries.values.filter { !it.open && it.maker != By.Me || it.now.by == By.Them }
        val entry = (theirs.filter { it.kind == Kind.Move }.takeIf { random.nextInt(3) == 0 && it.isNotEmpty() } ?: theirs).randomOrNull(random) ?: return
        val whole = random.nextBoolean()
        if (says(h, if (entry.kind == Kind.Move) "disputes a move" else if (whole) "disputes an entry" else "disputes a change", side.channelId, listOf(entry.uid)) { gate.dispute(side.personId, entry.uid, whole) }) {
            if (whole && h.phone.sides.getValue(side.channelId).shown.entries[entry.uid]?.counting != null && entry.now.row != null) fail("$h disputed $entry, and it still counts")
        }
    }

    /** Accepts, fixes or takes back something that is disputed. */
    private fun settleDispute(h: Handset, side: Side, always: Boolean = false) {
        val entry = side.shown.entries.values.filter { it.dispute != Dispute.None }.randomOrNull(random) ?: return
        val uid = entry.uid
        val channel = side.channelId
        when {
            entry.fixer != By.Me -> if (always || entry.fixed || random.nextInt(3) == 0) says(h, "accepts", channel, listOf(uid)) { gate.accept(side.personId, uid) }
            always || random.nextBoolean() || entry.now.row == null -> says(h, "withdraws", channel, listOf(uid)) { gate.withdraw(side.personId, uid) }
            else -> entry.now.row!!.let { row ->
                val to = if (entry.kind == Kind.Move && random.nextInt(4) > 0) row.copy(note = NOTES.random(random)) else row.copy(amountMinor = amount())
                says(h, "fixes", channel, listOf(uid)) { gate.fix(side.personId, uid, to) }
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
        val theirs = h.phone.rowsOf(side.channelId, side.shown.entries.keys)
        val before = h.phone
        write(h, "deletes ${person.name}", { _, _ -> gone + theirs }) { ledger.deletePerson(person) }
        // Whatever they disputed, the other half of a move with them counts as it did without a connection.
        val turns = side.shown.entries.values.filter { it.hub && it.now.row != null }.map { it.turn }
        before.aside.values.filter { it.turn in turns && it.personId != person.id }.forEach { half ->
            val disputed = h.phone.sides.values.any { s -> s.shown.entries.values.any { it.hub && it.open && moveOf(it.turn) == half.row.moveId } }
            if (h.phone.ledger(half.personId)[half.row.uid] == null && !(disputed && half.row.uid in h.phone.aside)) fail("$h deleted ${person.name}, and $half is gone")
        }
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
        if (turns.size % 2 == 1) { does(h, "takes back", "$entry") { takeBackMove(entry) }; return }
        reversing = person to turns.last().timestamp
        does(h, "puts back", "with $person from ${turns.last().uid}, which took a move back") { rollbackTo(person, turns.last().timestamp) }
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
        val lines = moveLinesFor(plan.transfers, SELF).map { (person, owed) -> MoveLine(person, owed, owed) }
        if (lines.isEmpty()) return
        val before = you.phone
        var receipt: MoveReceipt? = null
        write(you, "moves the group to the ledger: $lines", { _, _ -> null }) { receipt = trips.moveToLedger(GROUP, "Goa", lines) }
        val moved = receipt ?: fail("the group wouldn't move $lines")
        for (person in before.people + you.phone.people) {
            val came = you.phone.ledger(person).values.sumOf { it.amountMinor } - before.ledger(person).values.sumOf { it.amountMinor }
            val should = lines.filter { it.personId == person }.sumOf { it.ledgerAmountMinor }
            if (came != should) fail("the group moved $should to $person, and $came came")
        }
        you.moved = moved
        count("moved from the group")
    }

    private fun undoFromGroup() {
        val receipt = you.moved ?: return
        you.moved = null
        val before = you.phone
        you.home.told = Outcome.Done
        paidByHand += receipt.entryUids
        write(you, "undoes the group's move", { _, _ -> receipt.entryUids.toSet() }) { trips.undoMove(receipt) }
        if (you.home.told is Outcome.Refused) {
            paidByHand -= receipt.entryUids.toSet()
            if (you.phone != before) fail("the undo was refused, and something changed")
            return
        }
        val left = you.phone.people.flatMap { you.phone.ledger(it).keys }.filter { it in receipt.entryUids }
        if (left.isNotEmpty()) fail("undone, and $left are still here")
        count("undone in the group")
    }

    private fun sameOne(h: Handset, side: Side) {
        val (theirs, mine) = side.shown.entries.values.mapNotNull { theirs -> side.sameAs(theirs)?.let { theirs to it } }.randomOrNull(random) ?: return
        val before = h.phone.ledger(side.personId).values.sumOf { it.amountMinor }
        if (says(h, "says the same", side.channelId, listOf(theirs.uid, mine.uid)) { gate.sayTheSame(side.personId, theirs.uid, mine.uid) }) {
            val now = h.phone.ledger(side.personId).values.sumOf { it.amountMinor }
            if (now != before - mine.counting!!.amountMinor) fail("$h said that $theirs and $mine are the same, and went from $before to $now")
        }
    }

    /** With the connection gone, a disputed entry is for each of them to count or delete. */
    private fun afterwards(h: Handset, always: Boolean = false) {
        val side = h.phone.sides.values.filter { s -> s.ended && s.personId > 0 && s.agreed.entries.isNotEmpty() }.randomOrNull(random) ?: return
        val entry = side.agreed.entries.values.random(random)
        // Half of a move this phone made waits for the one who disputed it.
        if (entry.hub && entry.dispute == Dispute.None && !always) return
        val keep = random.nextBoolean()
        says(h, if (keep) "counts it here" else "deletes it here", side.channelId, listOf(entry.uid)) { gate.settleHere(side.personId, entry.uid, keep) }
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
        }
        side(you, person, yourRows, yourCleared)
        side(them, YOU, theirRows, theirCleared)
    }

    /**
     * A new QR or link between two who were connected, or who are and one of them has another phone now. Each
     * phone begins when it hears the yes, and until then goes on with the old one.
     */
    private fun connectAgain(h: Handset) {
        val side = h.phone.sides.values.filter { it.personId > 0 && it.channelId in others && (it.ended || random.nextInt(6) == 0) }.randomOrNull(random) ?: return
        val old = side.channelId
        val them = others.getValue(old)
        val theirs = if (them === rondu) RONDU else SASTI
        val both = listOf(you to theirs, them to YOU)
        if (both.any { (phone, person) -> phone.toBegin.isNotEmpty() || phone.phone.sideOf(person) == null }) return
        val channel = "$old again"
        val maker = both.random(random).first
        val joiner = if (maker === you) them else you
        fun asks(who: Handset, what: () -> Unit) = try { what() } catch (e: Refused) {
            if (e.error != "unknown_device") fail("$who: the relay said $e")
            relay.register(who.name)
            what()
        }
        asks(maker) { relay.invite(maker.name, "invite $channel", 600) }
        asks(joiner) { relay.join(joiner.name, "invite $channel", channel, "key") }
        asks(maker) { relay.accept(maker.name, "invite $channel") }
        story += "$maker and $joiner connect again as $channel"
        count(if (side.ended) "connected again" else "connected another phone")
        ends[channel] = them
        others[channel] = them
        both.forEach { (phone, person) -> phone.toBegin += { begin(phone, channel, person, inviter = phone === maker) } }
    }

    private fun begin(h: Handset, channel: String, person: Long, inviter: Boolean) {
        val last = h.phone.sideOf(person)
        // Deleted while the yes was on its way, so the relay tells the other phone.
        if (last == null) return leaves(h, channel)
        // What an old backup or a message that never came did to a move isn't put right by connecting again.
        if (last.channelId in lost) h.turns.entries.removeAll { (_, people) -> person in people }
        leaves(h, last.channelId)
        write(h, "begins $channel", { _, _ -> emptySet() }) { connectAgain(channel, person, inviter) { it.greet(h.name, "INR", around) } }
        h.oldLedgers[channel] = h.phone.sides.getValue(channel).rows
        others -= last.channelId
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
        if (random.nextBoolean()) drain()
        val taps = 2 + random.nextInt(6)
        // In half of them it all comes to rest midway, so that what was agreed gets taken back as well.
        val rest = if (random.nextBoolean()) steps / 2 else -1
        repeat(steps) { step ->
            if (step == rest) {
                story += "--- an evening when everyone is online"
                handsets.forEach { it.online = true }
                drain()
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

    private fun finish() {
        story += "--- everyone is online"
        handsets.forEach { it.online = true }
        // A dispute can stay for as long as two people like. In the other half of the runs they all get settled.
        val settles = random.nextBoolean()
        repeat(30) {
            drain()
            // A comparing that a phone starts by itself may have to wait for the next day.
            relay.now += 2 * DAY
            drain()
            val disputed = settles && handsets.any { h -> h.phone.sides.values.any { s -> s.personId > 0 && s.shown.entries.values.any { it.open } } }
            if (!disputed) return checkEnd(settles)
            settleEverything()
        }
        fail("stuck: " + handsets.joinToString { h -> "$h ${h.phone.sides.mapValues { s -> s.value.shown.entries.values.filter { it.open } }}" })
    }

    private fun settleEverything() = handsets.forEach { h ->
        h.phone.sides.keys.forEach { channel ->
            repeat(h.phone.sides.getValue(channel).shown.entries.values.count { it.dispute != Dispute.None }) {
                h.phone.sides.getValue(channel).takeIf { it.connected }?.let { settleDispute(h, it, always = true) }
            }
        }
        repeat(h.phone.sides.values.sumOf { it.agreed.entries.size }) { afterwards(h, always = true) }
    }

    private fun drain() {
        repeat(200) {
            val before = handsets.map { it.phone }
            for (h in handsets) {
                while (h.toBegin.isNotEmpty()) h.toBegin.removeAt(0)()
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

    private fun checkEnd(settled: Boolean) {
        for ((channel, them) in others) {
            val mine = you.phone.sides[channel]
            val theirs = them.phone.sides[channel]
            for ((h, side) in listOf(you to mine, them to theirs)) {
                if (side == null) continue
                if (side.outbox.isNotEmpty()) fail("$h still has something to send on $channel: ${side.outbox}")
                if (settled && side.personId > 0 && side.agreed.entries.values.any { it.open }) fail("$h has something disputed left on $channel")
                if (side.ended) continue
                if (side.stage != Stage.Active) fail("$h is left ${side.stage} on $channel")
                if (side.wantsCompare) fail("$h is left wanting to compare $channel")
                val adrift = side.alone.keys.filter { it !in side.marks && !side.isClosed(it) }
                if (adrift.isNotEmpty()) fail("$h has entries that the other phone was never told of: $adrift")
                val untold = void.filter { it.first == channel && it.second == h.name }.map { it.third } - h.told
                if (untold.isNotEmpty() && channel !in lost) fail("$h was never told that $untold came to nothing")
            }
            if (mine?.ended != false || theirs?.ended != false) {
                if (mine?.ended == false || theirs?.ended == false) fail("$channel ended for one of them only")
                continue
            }
            val a = mine.agreed.entries.values.filter { it.counting != null }.associate { it.uid to mine.rows[it.localUid]?.amountMinor }
            val b = theirs.agreed.entries.values.filter { it.counting != null }.associate { it.uid to theirs.rows[it.localUid]?.amountMinor?.unaryMinus() }
            if (a != b || null in a.values) fail("$channel: you count $a and $them counts $b")
            if (looks(you, mine) != looks(them, theirs)) fail("$channel: you have ${looks(you, mine)} and $them has ${looks(them, theirs)}")
            count("ended alike")
        }
        for (h in handsets) {
            // Half of a move that was deleted is kept for as long as the other person can say that it shouldn't have been.
            val deleted = h.phone.sides.values.flatMap { it.agreed.entries.values }.filter { it.hub && it.now.row == null }.map { it.turn }
            val left = h.phone.aside.values.filter { it.turn !in deleted }
            if (settled && left.isNotEmpty()) fail("$h has half of a move still set aside: $left")
        }
        relay.cleanup()
        val open = others.keys.count { you.phone.sides[it]?.ended == false }
        val left = relay.counts
        if (left["channels"] != open || left["envelopes"] != 0) fail("the relay still keeps $left with $open connected")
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
        const val FEW = 60
        val STORY_LINES = System.getenv("SIMULATOR_STORY")?.toInt() ?: FEW
    }
}
