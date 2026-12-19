package com.kg.merapaisa.sync.rules

import com.kg.merapaisa.sync.wire.Op

/** Applies a message to the connection it came on, and then to any move that was waiting for it. */
fun Phone.receive(channelId: String, seq: Long, arrived: Arrived, around: Surroundings): Phone {
    val side = sides[channelId] ?: return this
    return with(channelId, side.receive(seq, arrived, around).matchIfReady(around)).settleMoves(around)
}

/**
 * What the relay said of a connection, once everything it handed over has been applied. [last] is its
 * highest number, and [closed] that the other phone is gone, perhaps without a word.
 */
fun Phone.caughtUp(channelId: String, last: Long, closed: Boolean, around: Surroundings): Phone {
    val side = sides[channelId] ?: return this
    if (side.newer) return this
    val told = if (last > side.cursor) side.missed(last, around) else side
    return with(channelId, if (closed && !told.ended) told.end(Stage.PeerLeft, around) else told).settleMoves(around)
}

internal fun Phone.with(channelId: String, side: Side): Phone = copy(sides = sides + (channelId to side))

/**
 * Takes every change that reaches more than one person as far as its answers allow.
 *
 * The phone that made the move is the only one that knows everyone in it, so it gathers the answers. With
 * every yes in, it writes the whole move here, at once, and tells the others. That is the one time a
 * phone acts before the relay has numbered what it sent. Nothing numbered first can spoil it: each
 * entry in the move is held on every phone until this word arrives, and a yes can't be taken back.
 */
internal fun Phone.settleMoves(around: Surroundings): Phone {
    val ids = sides.values.flatMap { side -> side.changes.values.filter { it.open && it.decider == Decider.Me }.map { it.id } }.toSet()
    return ids.fold(this) { phone, id -> phone.settleMove(id, around) }.writeLoose()
}

private fun Phone.parts(id: String): List<Pair<String, Change>> =
    sides.mapNotNull { (channelId, side) -> side.changes[id]?.let { channelId to it } }

private fun Phone.settleMove(id: String, around: Surroundings): Phone {
    val parts = parts(id)
    val states = parts.map { it.second.state }
    if (states.any { it == ChangeState.Decided || it == ChangeState.Applied }) return this
    if (states.any { !it.open } || parts.any { sides.getValue(it.first).leaving }) return drop(id, around)

    val askedByOther = parts.firstOrNull { !it.second.mine }
    if (askedByOther != null && askedByOther.second.state == ChangeState.Approved) {
        // They can't withdraw it any more, so it is time to ask the others.
        val later = parts.filter { it.second.state == ChangeState.Later }
        if (later.isNotEmpty()) {
            return later.fold(this) { phone, (channelId, change) ->
                val asked = change.copy(state = ChangeState.Unsent)
                phone.with(channelId, phone.sides.getValue(channelId).put(asked).send(asked.toOp(), around, urgent = true))
            }
        }
    }

    val everyoneSaidYes = states.all { it == ChangeState.Approved } && parts.none { sides.getValue(it.first).isDropping(id) }
    // A phone that is comparing can't tell what the other one has. Its part ends there by itself.
    val everyoneIsListening = parts.all { sides.getValue(it.first).stage == Stage.Active }
    if (!everyoneSaidYes || !everyoneIsListening) return this
    return parts.fold(this) { phone, (channelId, change) ->
        val side = phone.sides.getValue(channelId)
        phone.with(
            channelId,
            side.writeRows(change)
                .put(change.copy(state = ChangeState.Decided))
                .send(Op.Decide(id, apply = true), around, urgent = true)
        )
    }
}

/** One no, or the mover changing their mind, and none of it happens. */
internal fun Phone.drop(id: String, around: Surroundings): Phone {
    val parts = parts(id)
    if (parts.any { it.second.state == ChangeState.Decided || it.second.state == ChangeState.Applied }) return this
    return parts.filter { it.second.open && !sides.getValue(it.first).isDropping(id) }.fold(this) { phone, (channelId, change) ->
        val side = phone.sides.getValue(channelId)
        phone.with(
            channelId,
            when {
                side.stillHere(change) -> side.unsend(change).finish(change, ChangeState.Dropped, around)
                // It ends with the connection, a moment from now.
                side.leaving -> side
                else -> side.send(Op.Decide(id, apply = false), around)
            }
        )
    }
}

/** This phone has said that it won't happen. Until the relay has numbered that, answers still arrive. */
private fun Side.isDropping(id: String): Boolean = outbox.any { out -> (out.op as? Op.Decide)?.let { it.id == id && !it.apply } == true }

/** The lines that needed nobody's yes land with the rest, or go with it. */
private fun Phone.writeLoose(): Phone = loose.entries.fold(this) { phone, (id, lines) ->
    val states = parts(id).map { it.second.state }
    when {
        states.any { it == ChangeState.Decided || it == ChangeState.Applied } ->
            lines.fold(phone.copy(loose = phone.loose - id)) { p, (personId, line) -> p.writeAlone(personId, line) }
        states.none { it.open } -> phone.copy(loose = phone.loose - id)
        else -> phone
    }
}

/** Writes a line that is nobody else's to approve. */
internal fun Phone.writeAlone(personId: Long, line: ChangeLine): Phone {
    val side = sideOf(personId)
        ?: return copy(ledgers = ledgers + (personId to ledgers[personId].orEmpty().write(listOf(line), fromPeer = false)))
    // Their phone never had that half, so what is written for it is this phone's alone as well.
    val mark = if (line.remove) side.marks - line.localUid else side.marks + (line.localUid to (side.marks[line.localUid] ?: Mark.Kept))
    val names = if (line.remove) side.names - line.localUid else side.names
    return with(side.channelId, side.copy(rows = side.rows.write(listOf(line), fromPeer = false), marks = mark, names = names))
}

/** It was never sent, not even once, so it can go without anyone being told. */
internal fun Side.stillHere(change: Change): Boolean =
    change.seq == 0L && outbox.none { it.number > 0 && (it.op as? Op.Change)?.id == change.id }

internal fun Side.unsend(change: Change): Side =
    copy(outbox = outbox.filterNot { (it.op as? Op.Change)?.id == change.id })
