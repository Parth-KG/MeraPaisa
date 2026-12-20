package com.kg.merapaisa.sync

import com.kg.merapaisa.sync.relay.FakeRelay
import com.kg.merapaisa.sync.relay.PretendNetwork
import com.kg.merapaisa.sync.rules.Side
import kotlinx.coroutines.runBlocking

private object Blocking : Runner {
    override fun <T> run(step: suspend () -> T): T = runBlocking { step() }
}

/** A whole phone whose ledger is in memory. */
fun memoryHandset(name: String, network: PretendNetwork): Handset {
    val ledger = MemoryLedger()
    val around = TestTime(network)
    val home = Home(ledger, ledger.groups, ledger.book, around, Blocking, close = { ledger.connections.deleteChannel(it) }) { channelId, personId, inviter ->
        ledger.now = ledger.now.copy(sides = ledger.now.sides + (channelId to Side(channelId, personId, inviter)))
    }
    return Handset(name, home, ledger.connections, network, around)
}

class SyncEngineTest : EngineChecks() {
    override fun handset(name: String) = memoryHandset(name, network)
}

class RestoringTest : RestoringChecks() {
    override fun handset(name: String) = memoryHandset(name, network)
}

class PairingTest : PairingChecks() {
    override fun handset(name: String) = memoryHandset(name, network)
}

/** The same with a relay that hands over one message at a time. */
class SyncEnginePieceByPieceTest : EngineChecks() {
    override val relay = FakeRelay(System.currentTimeMillis(), maxSyncEnvelopes = 1)
    override fun handset(name: String) = memoryHandset(name, network)
}
