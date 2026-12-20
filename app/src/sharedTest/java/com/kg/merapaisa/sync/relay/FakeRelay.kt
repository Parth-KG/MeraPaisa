package com.kg.merapaisa.sync.relay

/** What the relay refuses, with its status and its word for it. */
class Refused(val status: Int, val error: String) : Exception("$status $error") {
    override fun fillInStackTrace(): Throwable = this
}

/**
 * The relay in `relay/src`, in memory and without the network, for the simulator.
 *
 * It must behave as the real one does, so both have to pass `relay/cases/relay-cases.json`. Limits are
 * the real ones unless a test makes them smaller, to get messages in pieces.
 */
class FakeRelay(
    var now: Long = 0,
    private val maxSyncEnvelopes: Int = 256,
    private val maxSyncSize: Int = 262_144
) {
    private class Device(var lastSeen: Long, var wakeId: String? = null)
    private class Invite(val creator: String, val createdAt: Long, val expiresAt: Long) {
        var state = "open"
        var joiner: String? = null
        var joinedAt: Long? = null
        var channel: String? = null
        var blob: String? = null
    }
    private class Member(var acked: Long = 0, var left: Boolean = false)
    private class Stored(val seq: Long, val id: String, val sender: String, val at: Long, val body: String)
    private class Channel(val members: Map<String, Member>) {
        var next = 1L
        var closedAt: Long? = null
        val envelopes = ArrayList<Stored>()
    }

    data class Posting(val id: String, val body: String)
    data class Envelope(val seq: Long, val id: String, val body: String?)
    data class Synced(val last: Long, val closed: Boolean, val envelopes: List<Envelope>)
    data class Answer(val channels: Map<String, Synced>, val gone: List<String>, val more: Boolean)
    data class InviteSeen(
        val state: String, val joiner: String? = null, val channel: String? = null, val blob: String? = null, val expiresAt: Long? = null
    )

    private val devices = HashMap<String, Device>()
    private val invites = LinkedHashMap<String, Invite>()
    private val channels = LinkedHashMap<String, Channel>()

    val counts: Map<String, Int>
        get() = mapOf(
            "devices" to devices.size, "invites" to invites.size, "channels" to channels.size,
            "members" to channels.values.sumOf { it.members.size },
            "envelopes" to channels.values.sumOf { it.envelopes.size }
        )

    private fun known(device: String) {
        val seen = devices[device] ?: throw Refused(401, "unknown_device")
        if (now - seen.lastSeen > DAY) seen.lastSeen = now
    }

    private fun channelOf(device: String, channel: String): Channel {
        known(device)
        return channels[channel]?.takeIf { it.members[device]?.left == false } ?: throw Refused(403, "not_connected")
    }

    /** What was woken, by Firebase's name for it, and whether that was for something a person did. */
    val woken = ArrayList<Pair<String, Boolean>>()

    fun register(device: String, wakeId: String? = null) {
        val known = devices.getOrPut(device) { Device(now) }
        known.lastSeen = now
        known.wakeId = wakeId
    }

    fun wakeBy(device: String, wakeId: String?) {
        known(device)
        if ((wakeId?.length ?: 0) > 4_096) throw Refused(400, "malformed")
        devices.getValue(device).wakeId = wakeId
    }

    private fun wake(device: String?, urgent: Boolean) {
        devices[device]?.wakeId?.let { woken += it to urgent }
    }

    fun unregister(device: String) {
        known(device)
        channels.values.filter { device in it.members }.forEach {
            it.members.getValue(device).left = true
            if (it.closedAt == null) it.closedAt = now
        }
        sweep()
        invites.values.removeAll { it.creator == device || it.joiner == device }
        devices.remove(device)
    }

    // --- Invites -------------------------------------------------------------------------------

    private fun Invite.stateNow() = if (state == "open" && expiresAt <= now) "expired" else state
    private fun mine(device: String, id: String): Invite {
        known(device)
        return invites[id]?.takeIf { it.creator == device } ?: throw Refused(404, "no_invite")
    }

    fun invite(device: String, id: String, seconds: Int): InviteSeen {
        known(device)
        val already = invites[id]
        if (already != null && already.creator != device) throw Refused(409, "taken")
        val invite = already ?: Invite(device, now, now + seconds * 1_000L).also { invites[id] = it }
        return InviteSeen(invite.stateNow(), expiresAt = invite.expiresAt)
    }

    fun look(device: String, id: String): InviteSeen {
        known(device)
        val invite = invites[id]?.takeIf { it.creator == device || it.joiner == device } ?: throw Refused(404, "no_invite")
        return if (invite.creator != device || invite.state != "joined") InviteSeen(invite.stateNow())
        else InviteSeen("joined", invite.joiner, invite.channel, invite.blob)
    }

    fun join(device: String, id: String, channel: String, blob: String): InviteSeen {
        known(device)
        val invite = invites[id] ?: throw Refused(404, "no_invite")
        when {
            invite.creator == device -> throw Refused(409, "own_invite")
            invite.joiner == device -> return InviteSeen(invite.state)
            invite.joiner != null -> throw Refused(409, "used")
            invite.stateNow() != "open" -> throw Refused(410, invite.stateNow())
        }
        invite.state = "joined"
        invite.joiner = device
        invite.joinedAt = now
        invite.channel = channel
        invite.blob = blob
        wake(invite.creator, urgent = true)
        return InviteSeen("joined")
    }

    fun accept(device: String, id: String): InviteSeen {
        val invite = mine(device, id)
        if (invite.state == "accepted") return InviteSeen("accepted", channel = invite.channel)
        if (invite.state != "joined") throw Refused(409, invite.stateNow())
        val channel = invite.channel!!
        if (channel in channels) throw Refused(409, "taken")
        channels[channel] = Channel(mapOf(invite.creator to Member(), invite.joiner!! to Member()))
        invite.state = "accepted"
        invite.blob = null
        wake(invite.joiner, urgent = true)
        return InviteSeen("accepted", channel = channel)
    }

    fun decline(device: String, id: String) = close(device, id, "joined", "declined")
    fun cancel(device: String, id: String) = close(device, id, "open", "cancelled")

    private fun close(device: String, id: String, from: String, to: String): InviteSeen {
        val invite = mine(device, id)
        if (invite.state == from) invite.state = to
        if (invite.state != to) throw Refused(409, invite.stateNow())
        return InviteSeen(to)
    }

    // --- Messages ------------------------------------------------------------------------------

    fun post(device: String, channel: String, envelopes: List<Posting>, urgent: Boolean = false): Map<String, Long> {
        val into = channelOf(device, channel)
        if (into.closedAt != null) throw Refused(410, "closed")
        if (envelopes.isEmpty() || envelopes.map { it.id }.toSet().size != envelopes.size) throw Refused(400, "malformed")
        if (envelopes.size > 32 || envelopes.any { it.body.length > 90_000 } || envelopes.sumOf { it.body.length } > 131_072) {
            throw Refused(413, "too_large")
        }
        envelopes.filter { e -> into.envelopes.none { it.id == e.id } }.forEach {
            into.envelopes += Stored(into.next++, it.id, device, now, it.body)
        }
        into.members.filter { (id, member) -> id != device && !member.left }.keys.forEach { wake(it, urgent) }
        val ids = envelopes.map { it.id }.toSet()
        return into.envelopes.filter { it.id in ids }.associate { it.id to it.seq }
    }

    fun sync(device: String, cursors: Map<String, Long>): Answer {
        known(device)
        val found = cursors.filterKeys { channels[it]?.members?.get(device)?.left == false }
        found.forEach { (id, cursor) ->
            val channel = channels.getValue(id)
            val member = channel.members.getValue(device)
            member.acked = maxOf(member.acked, minOf(cursor, channel.next - 1))
        }
        val waiting = found.toSortedMap().flatMap { (id, cursor) ->
            channels.getValue(id).envelopes.filter { it.seq > cursor }.map { id to it }
        }
        var size = 0
        val sent = waiting.withIndex().takeWhile { (i, item) ->
            size += if (item.second.sender == device) 0 else item.second.body.length
            i == 0 || (i < maxSyncEnvelopes && size <= maxSyncSize)
        }.map { it.value }
        return Answer(
            channels = found.keys.associateWith { id ->
                val channel = channels.getValue(id)
                Synced(
                    last = channel.next - 1,
                    closed = channel.closedAt != null,
                    envelopes = sent.filter { it.first == id }
                        .map { (_, e) -> Envelope(e.seq, e.id, e.body.takeIf { e.sender != device }) }
                )
            },
            gone = cursors.keys.filter { it !in found },
            more = waiting.size > sent.size
        )
    }

    fun leave(device: String, channel: String) {
        val from = channelOf(device, channel)
        from.members.getValue(device).left = true
        if (from.closedAt == null) from.closedAt = now
        sweep()
    }

    private fun sweep() {
        channels.values.removeAll { c -> c.closedAt != null && c.members.values.all { it.left } }
    }

    /** Once a day. */
    fun cleanup() {
        val unseen = devices.filterValues { it.lastSeen < now - 180 * DAY }.keys.toSet()
        channels.values.forEach { c ->
            c.members.filterKeys { it in unseen }.values.forEach { it.left = true }
            if (c.closedAt == null && c.members.values.any { it.left }) c.closedAt = now
            if (c.closedAt?.let { it < now - 30 * DAY } == true) c.members.values.forEach { it.left = true }
        }
        sweep()
        channels.values.forEach { c ->
            val read = c.members.values.filter { !it.left }.minOfOrNull { it.acked } ?: 0
            c.envelopes.removeAll { it.at < now - 30 * DAY || it.seq <= read }
        }
        invites.values.removeAll { i -> i.joinedAt?.let { it < now - 7 * DAY } ?: (i.expiresAt < now - DAY) }
        devices.entries.removeAll { (id, d) ->
            d.lastSeen < now - 7 * DAY &&
                channels.values.none { it.members[id]?.left == false } &&
                invites.values.none { it.creator == id || it.joiner == id }
        }
    }

    companion object {
        const val MINUTE = 60_000L
        const val DAY = 24 * 60 * MINUTE
    }
}
