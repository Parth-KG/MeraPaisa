package com.kg.merapaisa.sync.rules

import com.kg.merapaisa.sync.relay.FakeRelay
import com.kg.merapaisa.sync.relay.FakeRelay.Companion.DAY
import com.kg.merapaisa.sync.relay.Refused
import com.kg.merapaisa.sync.wire.Cover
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
 * What it checks comes from the taps and from the order the relay gave the messages. It never asks the
 * rules whether they were right. Everything follows from [seed], so a failure can be run again.
 *
 * With [trouble] the relay also forgets what nobody fetched for 30 days, ledgers are replaced by old
 * backups, and people ask to compare again.
 */
class Simulator(private val seed: Long, private val trouble: Boolean, private val steps: Int = 500) {

    private val random = Random(seed)
    private val relay = FakeRelay(START, maxSyncEnvelopes = 1 + random.nextInt(6))
    private val story = ArrayList<String>()
    private var made = 0

    /** What became of the run, so a test can tell that the things it is about really happened. */
    val seen = HashMap<String, Int>()

    private class Handset(val name: String, var phone: Phone) {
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

    private val you = Handset("you", Phone())
    private val rondu = Handset("rondu", Phone())
    private val sasti = Handset("sasti", Phone())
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

    private fun fail(why: String): Nothing = throw AssertionError(
        "Simulator(seed = $seed, trouble = $trouble): $why\n" + story.takeLast(STORY_LINES).joinToString("\n")
    )

    private fun count(what: String) { seen[what] = (seen[what] ?: 0) + 1 }

    // ---------------------------------------------------------------------------------------------
    // One step of one phone, all of it or none, as a database transaction is
    // ---------------------------------------------------------------------------------------------

    private fun change(h: Handset, why: String, direct: Set<String> = emptySet(), step: (Phone) -> Phone) {
        val before = h.phone
        val after = step(before)
        if (after == before) return
        story += "$h: $why"
        h.phone = after
        checkStep(h, before, after, direct)
    }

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
                val line = allowed[uid]
                val closes = was == null && new.marks[uid] == Mark.Closed && done.any { it.what == What.Settle || it.closing != null }
                if (closes) continue
                if (line == null) fail("$h's ledger changed with nobody asking: $was became $now")
                if (line.remove != (now == null) || (now != null && now.amountMinor != line.amountMinor)) {
                    // A delete or an edit of something removed by hand after the connection ended.
                    if (!(was == null && now == null)) fail("$h: $line was agreed, and $was became $now")
                }
            }
            if (done.any { it.what == What.Settle }) {
                val left = new.onlyHere().filter { new.marks[it.uid] != Mark.Closed }
                if (left.isNotEmpty()) fail("$h settled up, and $left is still open")
            }
            new.rows.values.forEach { had += Triple(channel, h.name, it.amountMinor) }
            checkSide(h, channel, new)
        }
        for (person in before.ledgers.keys + after.ledgers.keys) {
            val was = before.ledgers[person].orEmpty()
            val now = after.ledgers[person].orEmpty()
            val allowed = looseLines(before, after, person).map { it.localUid }.toSet() + direct
            val changed = (was.keys + now.keys).filter { was[it] != now[it] && it !in allowed }
            if (changed.isNotEmpty()) fail("$h's ledger for $person changed with nobody asking: $changed")
        }
        for (id in doneNow) {
            val parts = after.sides.values.mapNotNull { it.changes[id] }
            if (id in after.loose) fail("$h: $id counts, and some of it was left waiting")
            if (parts.any { it.decider == Decider.Me } && parts.any { !wasDone(it.state) }) fail("$h: $id counts for some and not for others")
        }
        val onlyMoves = doneNow.isNotEmpty() && doneNow.all { id ->
            val parts = after.sides.values.mapNotNull { it.changes[id] }
            parts.all { it.what in setOf(What.Move, What.TakeBack) } && (parts.size > 1 || id in before.loose)
        }
        if (onlyMoves && total(before) != total(after)) fail("$h: a move changed the total from ${total(before)} to ${total(after)}")
    }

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
        // A Settle up and a Reverse leave nothing of what they close, on this phone alone either.
        val closed = side.marks.filterValues { it == Mark.Closed }.keys.sumOf { side.rows[it]?.amountMinor ?: 0 }
        if (closed != 0L && channel !in lost) fail("$h closed what is only here, and $closed is left of it")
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

    private fun ask(h: Handset, why: String, parts: List<Part>, loose: List<Loose> = emptyList()) {
        change(h, "$why: $parts $loose") { phone ->
            when (val result = phone.propose(parts, loose, around)) {
                is Proposed.No -> phone.also { count("refused ${result.why}") }
                is Proposed.Ok -> result.phone.also {
                    val id = (result.phone.sides.values.flatMap { it.changes.keys } - phone.sides.values.flatMap { it.changes.keys }.toSet()).first()
                    noteAsked(h, id, parts)
                    count("asked ${parts.first().what}")
                }
            }
        }
    }

    private fun noteAsked(h: Handset, id: String, parts: List<Part>) {
        parts.forEach { part -> part.lines.forEach { asked.getOrPut(wish(h, part.channelId, it)) { HashSet() } += h.name } }
        if (parts.size > 1) everyone[id] = parts.map { other(h, it.channelId).name }.toSet()
    }

    private fun newRow(amount: Long, kind: Kind = Kind.Plain, moveId: String = "") = Row(
        around.newUid(), amount, around.now - random.nextLong(3 * DAY), NOTES.random(random), kind, moveId
    )

    private fun amount() = listOf(100L, 200L, 300L, -100L, -200L, -300L).random(random)

    private fun free(h: Handset, side: Side): List<Shared> {
        val held = h.phone.heldRows(side.personId)
        return side.entries.values.filter { !it.deleted && it.localUid !in held && it.localUid in side.rows }
    }

    private fun tap(h: Handset) {
        val side = h.phone.sides.values.filter { it.connected }.randomOrNull(random) ?: return afterwards(h)
        val channel = side.channelId
        when (random.nextInt(if (trouble) 34 else 31)) {
            in 0..4 -> ask(h, "records", listOf(Part(channel, What.Add, listOf(newRow(amount()).asNewLine()))))
            7 -> h.phone.sides.values.filter { it.connected }.forEach {
                ask(h, "splits", listOf(Part(it.channelId, What.Add, listOf(newRow(amount()).asNewLine()))))
            }
            8, 9 -> free(h, side).randomOrNull(random)?.let { entry ->
                val row = side.rows.getValue(entry.localUid)
                val after = if (entry.kind == Kind.Move || random.nextBoolean()) row.copy(note = NOTES.random(random)) else row.copy(amountMinor = amount())
                if (after != row) ask(h, "edits", listOf(Part(channel, What.Edit, listOf(side.editLine(after)!!))))
            }
            10, 11 -> free(h, side).let { all -> all.filter { it.kind == Kind.Move && random.nextBoolean() }.ifEmpty { all } }
                .randomOrNull(random)?.let { delete(h, side, it) }
            5 -> settle(h, side)
            // Their half of a move you made, which takes everyone's yes to delete.
            12 -> free(h, side).filter { it.kind == Kind.Move && !it.hub }.randomOrNull(random)?.let { delete(h, side, it) } ?: settle(h, side)
            6 -> takeBack(h)
            13 -> reverse(h, side)
            in 14..16 -> move(h)
            17 -> takeBack(h)
            18 -> side.marks.filterValues { it == Mark.Kept }.keys.randomOrNull(random)?.let { uid ->
                side.offerPart(uid, around)?.let { ask(h, "offers again", listOf(it)) }
            }
            19 -> changeOwn(h, side)
            in 20..26 -> answer(h, side)
            27 -> sameOne(h, side)
            28, 29 -> side.changes.values.filter { it.open && (it.mine || it.decider == Decider.Me) }.randomOrNull(random)?.let { c ->
                change(h, "withdraws ${c.id}") { it.withdraw(channel, c.id, around) }
            }
            30 -> if (random.nextInt(25) == 0) {
                change(h, "removes $channel") { it.remove(channel, around) }
                count("removed")
            }
            31 -> if (random.nextInt(4) == 0) change(h, "compares $channel again") { it.with(channel, side.askToCompare(around)) }
            32 -> if (random.nextInt(8) == 0) {
                relay.now += 31 * DAY
                relay.cleanup()
                story += "relay: a month goes by"
            }
            33 -> if (random.nextInt(8) == 0 && side.stage != Stage.Pairing) {
                val old = h.oldLedgers.getValue(channel)
                change(h, "restores $channel", (old.keys + side.rows.keys)) { it.with(channel, side.replaced(old, side.cleared, around)) }
                count("restored")
            }
        }
    }

    /** Both halves of a move, wherever they are: shared ones are asked about, others only written. */
    private fun halves(h: Handset, moveId: String): List<Pair<Long, Row>> =
        h.phone.sides.values.flatMap { s -> s.rows.values.filter { it.moveId == moveId }.map { s.personId to it } } +
            h.phone.ledgers.flatMap { (p, rows) -> rows.values.filter { it.moveId == moveId }.map { p to it } }

    private fun canTouch(h: Handset, halves: List<Pair<Long, Row>>) = halves.none { (person, row) ->
        row.uid in h.phone.heldRows(person) || h.phone.sideOf(person)?.let { it.connected && it.stage != Stage.Active } == true
    }

    private fun sharedIn(h: Handset, person: Long, row: Row): Pair<Side, Shared>? {
        val side = h.phone.sideOf(person)?.takeIf { it.connected } ?: return null
        return side.entries.values.firstOrNull { it.localUid == row.uid && !it.deleted }?.let { side to it }
    }

    private fun removal(h: Handset, halves: List<Pair<Long, Row>>): Pair<List<Part>, List<Loose>> {
        val (shared, rest) = halves.partition { (person, row) -> sharedIn(h, person, row) != null }
        return shared.map { (person, row) ->
            val (side, _) = sharedIn(h, person, row)!!
            Part(side.channelId, What.Delete, listOf(side.removeLine(row.uid)!!))
        } to rest.map { (person, row) -> Loose(person, ChangeLine(row.uid, remove = true)) }
    }

    private fun delete(h: Handset, side: Side, entry: Shared) {
        val row = side.rows.getValue(entry.localUid)
        if (entry.kind != Kind.Move || !entry.hub || row.moveId.isEmpty()) {
            return ask(h, "deletes", listOf(Part(side.channelId, What.Delete, listOf(side.removeLine(row.uid)!!))))
        }
        val halves = halves(h, row.moveId)
        if (!canTouch(h, halves)) return
        val (parts, loose) = removal(h, halves)
        ask(h, "deletes a move", parts, loose)
    }

    private fun move(h: Handset) {
        val connected = h.phone.sides.values.map { it.personId }
        // Between the two who are connected more often than not, since that is the hard one.
        val people = (if (connected.size > 1 && random.nextBoolean()) connected else connected + FRIEND).shuffled(random).take(2)
        if (people.any { p -> h.phone.sideOf(p)?.let { it.connected && it.stage != Stage.Active } == true }) return
        val moveId = around.newUid()
        val amount = amount()
        spread(h, "moves", What.Move, people.zip(listOf(-amount, amount)).map { (p, a) -> Triple(p, newRow(a, Kind.Move, moveId), null) })
    }

    private fun takeBack(h: Handset) {
        val moveId = (h.phone.sides.values.flatMap { it.rows.values } + h.phone.ledgers.values.flatMap { it.values })
            .map { it.moveId }.filter { it.isNotEmpty() }.distinct().randomOrNull(random) ?: return
        val halves = halves(h, moveId)
        if (!canTouch(h, halves)) return
        val again = around.newUid()
        spread(h, "takes back", What.TakeBack, halves.map { (person, row) ->
            Triple(person, newRow(-row.amountMinor, Kind.Move, again), sharedIn(h, person, row)?.second)
        })
    }

    /** New entries for several people: asked of the connected, written with the rest for the others. */
    private fun spread(h: Handset, why: String, what: What, lines: List<Triple<Long, Row, Shared?>>) {
        // Where the other phone never had the first half, taking it back is nothing to it either.
        val (asks, rest) = lines.partition { (person, _, covered) ->
            h.phone.sideOf(person)?.connected == true && (what == What.Move || covered != null)
        }
        val loose = rest.map { (person, row, _) -> Loose(person, row.asNewLine()) }
        if (asks.isEmpty()) return
        ask(h, why, asks.map { (person, row, covered) ->
            Part(h.phone.sideOf(person)!!.channelId, what, listOf(row.asNewLine()), listOfNotNull(covered?.let { Cover(it.uid, it.version) }))
        }, loose)
    }

    private fun settle(h: Handset, side: Side) {
        val part = side.settlePart(newRow(0))
        if (part != null) return ask(h, "settles up", listOf(part))
        val waits = side.changes.values.any { it.open && it.what == What.Offer }
        if (side.stage != Stage.Active || waits || h.phone.heldRows(side.personId).isNotEmpty()) return
        closeHere(h, side, side.onlyHere())
    }

    private fun closeHere(h: Handset, side: Side, rows: List<Row>) {
        val closing = newRow(0)
        change(h, "closes what is only here", setOf(closing.uid)) { it.with(side.channelId, side.closeAlone(rows, closing)) }
    }

    private fun reverse(h: Handset, side: Side) {
        val from = side.rows.values.randomOrNull(random)?.timestamp ?: return
        val range = side.rows.values.filter { it.timestamp >= from }
        val held = h.phone.heldRows(side.personId)
        if (side.stage != Stage.Active || range.any { it.uid in held }) return
        val part = side.reversePart(range, newRow(0), around.newUid()) ?: return closeHere(h, side, range)
        val moved = range.filter { it.moveId.isNotEmpty() }.flatMap { r -> halves(h, r.moveId) }.filter { it.first != side.personId }
        if (!canTouch(h, moved)) return
        val again = around.newUid()
        val (theirs, rest) = moved.partition { (person, row) -> sharedIn(h, person, row) != null }
        val parts = theirs.groupBy { it.first }.map { (person, rows) ->
            Part(
                h.phone.sideOf(person)!!.channelId, What.TakeBack,
                rows.map { newRow(-it.second.amountMinor, Kind.Move, again).asNewLine() },
                rows.map { (_, row) -> sharedIn(h, person, row)!!.second.let { Cover(it.uid, it.version) } }
            )
        }
        ask(h, "reverses", listOf(part) + parts, rest.map { (person, row) -> Loose(person, newRow(-row.amountMinor, Kind.Move, again).asNewLine()) })
    }

    /** An entry only this phone has can be changed at once. */
    private fun changeOwn(h: Handset, side: Side) {
        val uid = side.marks.filterValues { it == Mark.Kept }.keys.randomOrNull(random) ?: return
        val row = side.rows.getValue(uid)
        if (side.stage == Stage.Matching || uid in h.phone.heldRows(side.personId) || row.moveId.isNotEmpty()) return
        change(h, "changes $uid, only here", setOf(uid)) {
            it.with(side.channelId, if (random.nextBoolean()) side.copy(rows = side.rows - uid, marks = side.marks - uid)
            else side.copy(rows = side.rows + (uid to row.copy(amountMinor = amount()))))
        }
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
        val (mine, plain) = yes.partition { it.decider == Decider.Me }
        plain.forEach { noteAgreed(h, side.channelId, it) }
        change(h, "answers on ${side.channelId}: yes ${plain.map { it.id }}, no ${no.map { it.id }}, had ${had.map { it.id }}") {
            it.answer(side.channelId, plain.map { c -> c.id }.toSet(), no.map { c -> c.id }.toSet(), around, had.map { c -> c.id }.toSet())
        }
        mine.forEach { approveForOthers(h, side.channelId, it) }
    }

    /** Their half of a move this phone made: the others in it are asked too. */
    private fun approveForOthers(h: Handset, channel: String, change: Change) {
        val side = h.phone.sides.getValue(channel)
        val row = side.rows.getValue(side.entries.getValue(change.lines.single().uid).localUid)
        val rest = if (row.moveId.isEmpty()) emptyList() else halves(h, row.moveId).filter { it.second.uid != row.uid }
        if (!canTouch(h, rest)) return
        val (parts, loose) = removal(h, rest)
        change(h, "approves ${change.id} and asks $parts $loose") { phone ->
            when (val result = phone.approveAndAsk(channel, change.id, parts, loose, around)) {
                is Proposed.No -> phone
                is Proposed.Ok -> {
                    noteAgreed(h, channel, change)
                    if (parts.isNotEmpty()) {
                        noteAsked(h, change.id, parts)
                        everyone[change.id] = parts.map { other(h, it.channelId).name }.toSet() + h.name
                    }
                    count("approved and asked ${parts.size}")
                    result.phone
                }
            }
        }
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
            var side = Side(channel, personId, inviter = h === maker, rows = rows.associateBy { it.uid }, cleared = cleared)
            if (h === maker) side = side.greet(h.name, "INR", around)
            h.phone = h.phone.with(channel, side)
            h.oldLedgers[channel] = side.rows
            side.rows.values.forEach { had += Triple(channel, h.name, it.amountMinor) }
        }
        side(you, person, yourRows, yourCleared)
        side(them, YOU, theirRows, theirCleared)
    }

    fun run() {
        handsets.forEach { relay.register(it.name) }
        connect(WITH_RONDU, rondu, RONDU)
        connect(WITH_SASTI, sasti, SASTI)
        // Half the runs are about the first connection, and half about what comes after it.
        if (random.nextBoolean()) {
            drain()
            handsets.forEach { h -> h.phone.sides.keys.forEach { answer(h, h.phone.sides.getValue(it), all = true) } }
            drain()
        }
        val taps = 2 + random.nextInt(6)
        repeat(steps) {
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
        const val START = 1_800_000_000_000L
        const val WITH_RONDU = "you-rondu"
        const val WITH_SASTI = "you-sasti"
        const val YOU = 1L
        const val RONDU = 1L
        const val SASTI = 2L

        /** Someone nobody is connected with. */
        const val FRIEND = 3L
        val NOTES = listOf("Lunch", "Auto", "Chai", "")

        /** How much of what happened a failure prints. */
        val STORY_LINES = System.getenv("SIMULATOR_STORY")?.toInt() ?: 60
    }
}
