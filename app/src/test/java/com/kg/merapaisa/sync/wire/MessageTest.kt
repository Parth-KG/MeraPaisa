package com.kg.merapaisa.sync.wire

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class MessageTest {

    private val put = Line.Put("u1", 500_00, 1_700_000_000_000, "lunch")
    private val everyOp: List<Op> = listOf(
        Op.Hello("Parth", "INR"),
        Op.Compare,
        Op.History(
            7, 1, 2,
            listOf(
                HistoryEntry("u1", -500_00, 1_700_000_000_000, "चाय, \"with\" \uD83D\uDE42\nand more"),
                HistoryEntry("u2", 0, 0, "", Kind.Move, kept = true, made = true, fresh = true, standing = Standing.Held),
                HistoryEntry("u3", 1, 1, "", standing = Standing.Disputed, changed = 41),
                HistoryEntry("u4", 1, 1, "", standing = Standing.Fixed),
                HistoryEntry("u5", 1, 1, "", standing = Standing.Deleted),
                HistoryEntry("u6", 1, 1, "", standing = Standing.Back),
                HistoryEntry("open-1", 1, 5, "Opening balance", Kind.Opening)
            ),
            listOf("g1"), listOf("c1", "c2")
        ),
        Op.Pairs(7, listOf(0 to 4, 3 to 1), listOf(2), emptyList()),
        Op.Change("x1", What.Add, 3, listOf(put)),
        Op.Change("x2", What.Edit, 0, listOf(Line.Edit("u1", 200_00, null, null), Line.Edit("u2", 0, 5, "dinner"))),
        Op.Change("x3", What.Reverse, 9, listOf(put.copy(kind = Kind.Move)), listOf("u3", "u4")),
        Op.Change(
            "x4", What.Withdraw, 7,
            listOf(Line.Remove("u1"), Line.Dispute("u1", true), Line.Dispute("u2", false), Line.Accept("u1"), Line.Withdraw("u1"), Line.Count("u1", true), Line.Count("u2", false))
        ),
        Op.Leave
    )

    private fun read(text: String) = decodeMessage(text.toByteArray())
    private fun roundTrip(op: Op): Op = (decodeMessage(encodeMessage(Message(3, Tally(9, 4, -120_00), op))) as Reading.Ok)
        .message.also { assertEquals(3L, it.number); assertEquals(Tally(9, 4, -120_00), it.tally) }.op

    @Test
    fun `a settle with no new entry in it is damaged`() {
        val settle = """{"v":1,"n":1,"t":"change","id":"x","what":"settle","seen":1,"lines":[LINE],"covers":[]}"""
        assertEquals(Reading.Damaged, read(settle.replace("LINE", """{"remove":"u"}""")))
        assertTrue(read(settle.replace("LINE", """{"remove":"u"},{"put":"v","amount":1,"time":1,"note":""}""")) is Reading.Ok)
    }

    @Test
    fun `only an entry whose uid a message can carry is sendable`() {
        assertTrue(isSendable(1, 1, "", "u"))
        listOf("", " ", "u".repeat(65)).forEach { assertFalse(it, isSendable(1, 1, "", it)) }
    }

    @Test
    fun `every message reads back as it was written`() {
        everyOp.forEach { assertEquals(it, roundTrip(it)) }
        assertEquals("one of each", 6, everyOp.map { it::class }.toSet().size)
        What.entries.forEach { what -> assertEquals(Op.Change("x", what, 1, listOf(put)), roundTrip(Op.Change("x", what, 1, listOf(put)))) }
        assertEquals(Message(1, null, Op.Leave), (decodeMessage(encodeMessage(Message(1, null, Op.Leave))) as Reading.Ok).message)
    }

    @Test
    fun `mirroring turns every amount round and nothing else, and twice is where it began`() {
        everyOp.forEach { assertEquals(it, it.mirrored().mirrored()) }
        assertEquals(Op.Change("x1", What.Add, 3, listOf(put.copy(amountMinor = -500_00))), everyOp[4].mirrored())
        assertEquals(listOf(-200_00L, 0L), ((everyOp[5].mirrored() as Op.Change).lines.map { (it as Line.Edit).amountMinor }))
        assertEquals(listOf(500_00L, 0L, -1L, -1L, -1L, -1L, -1L), (everyOp[2].mirrored() as Op.History).entries.map { it.amountMinor })
    }

    @Test
    fun `a message from a later version stops here instead of being guessed at`() {
        assertEquals(Reading.Newer, read("""{"v":2,"n":1,"t":"leave"}"""))
        assertEquals(Reading.Newer, read("""{"v":1,"n":1,"t":"rename"}"""))
        assertEquals("nobody answers anything any more", Reading.Newer, read("""{"v":1,"n":1,"t":"answer","yes":["a"],"no":[]}"""))
        assertEquals(Reading.Newer, read("""{"v":1,"n":1,"t":"change","id":"x","what":"forgive","seen":1,"lines":[{"remove":"u"}],"covers":[]}"""))
        assertEquals(Reading.Newer, read("""{"v":1,"n":1,"t":"change","id":"x","what":"add","seen":1,"lines":[{"put":"u","amount":1,"time":1,"note":"","kind":"loan"}],"covers":[]}"""))
        assertEquals(Reading.Newer, read("""{"v":1,"n":1,"t":"history","start":1,"part":1,"of":1,"entries":[{"uid":"u","amount":1,"time":1,"note":"","standing":"paused"}],"gone":[],"cleared":[]}"""))
        assertTrue("a field it doesn't know is only a field", read("""{"v":1,"n":1,"t":"leave","why":"moved"}""") is Reading.Ok)
    }

    @Test
    fun `what the app couldn't have written is refused`() {
        fun change(line: String, rest: String = ""","covers":[]""", seen: String = "1") =
            read("""{"v":1,"n":1,"t":"change","id":"x","what":"add","seen":$seen,"lines":[$line]$rest}""")
        assertTrue(change("""{"put":"u","amount":1,"time":1,"note":""}""") is Reading.Ok)
        listOf(
            change("""{"put":"u","amount":99999999999999,"time":1,"note":""}"""),
            change("""{"put":"u","amount":${Long.MIN_VALUE},"time":1,"note":""}"""),
            change("""{"put":"u","amount":1,"time":1,"note":"${"a".repeat(501)}"}"""),
            change("""{"put":"u","amount":1,"note":""}"""),
            change("""{"put":"u","amount":1,"time":1}"""),
            change("""{"put":"u","amount":1,"time":-1,"note":""}"""),
            change("""{"put":"","amount":1,"time":1,"note":""}"""),
            change("""{"put":"${"u".repeat(65)}","amount":1,"time":1,"note":""}"""),
            change("""{"put":"u","amount":1,"time":1,"note":""}""", seen = "-1"),
            change("""{"put":"u","amount":1,"time":1,"note":""}""", seen = "null"),
            change("""{"edit":"u"}"""),
            change("""{"edit":"u","amount":1,"note":"${"a".repeat(501)}"}"""),
            change("""{"edit":"u","amount":1,"time":-1}"""),
            change("""{"dispute":"u"}"""),
            change("""{"dispute":"u","whole":"yes"}"""),
            change("""{"count":"u"}"""),
            change("""{"forget":"u"}"""),
            change(""),
            change("""{"put":"u","amount":1,"time":1,"note":""}""", ""","covers":[["u"]]"""),
            change("""{"put":"u","amount":1,"time":1,"note":""}""", ""","covers":[""]"""),
            change("""{"put":"u","amount":1,"time":1,"note":""}""", ""),
            read("""{"v":1,"n":0,"t":"leave"}"""),
            read("""{"v":1,"t":"leave"}"""),
            read("""{"v":0,"n":1,"t":"leave"}"""),
            read("""{"v":1,"n":1,"c":[1,2],"t":"leave"}"""),
            read("""{"v":1,"n":1,"c":[1,-2,3],"t":"leave"}"""),
            read("""{"v":1,"n":1,"t":"hello","name":"${"a".repeat(101)}","currency":"INR"}"""),
            read("""{"v":1,"n":1,"t":"pairs","start":1,"same":[1,2,3],"keepA":[],"keepB":[]}"""),
            read("""{"v":1,"n":1,"t":"pairs","start":1,"same":[1,-2],"keepA":[],"keepB":[]}"""),
            read("""{"v":1,"n":1,"t":"history","start":1,"part":3,"of":2,"entries":[],"gone":[],"cleared":[]}"""),
            read("""{"v":1,"n":1,"t":"history","start":1,"part":1,"of":1,"entries":[{"uid":"u","amount":1,"time":1,"note":"","made":"yes"}],"gone":[],"cleared":[]}"""),
            read("""[]"""), read("""{"v":1"""), read("")
        ).forEachIndexed { i, reading -> assertEquals("case $i", Reading.Damaged, reading) }
    }

    @Test
    fun `random damage never crashes and never passes a bad amount`() {
        val random = Random(4)
        val originals = everyOp.map { encodeMessage(Message(5, Tally(1, 2, 3), it)) }
        repeat(20_000) {
            val bytes = originals[random.nextInt(originals.size)].copyOf()
            repeat(1 + random.nextInt(3)) { bytes[random.nextInt(bytes.size)] = random.nextInt(256).toByte() }
            val op = (decodeMessage(if (random.nextInt(4) == 0) bytes.copyOf(random.nextInt(bytes.size)) else bytes) as? Reading.Ok)?.message?.op
            if (op is Op.Change) op.lines.forEach { line ->
                if (line is Line.Put) assertTrue(isSendable(line.amountMinor, line.timestamp, line.note, line.uid))
                if (line is Line.Edit) assertTrue(isSendable(line.amountMinor, line.timestamp ?: 0, line.note.orEmpty(), line.uid))
            }
        }
    }

    @Test
    fun `what can't be sent is told before it is sent`() {
        assertTrue(isSendable(99_999_999_999L, 1, "a".repeat(500), "u"))
        assertFalse(isSendable(100_000_000_000L, 1, "", "u"))
        assertFalse(isSendable(1, 1, "a".repeat(501), "u"))
        assertFalse(isSendable(1, -1, "", "u"))
    }

    /** A message has no room for what only this phone should know. `MoveLinkStaysHomeTest` is the same for links. */
    @Test
    fun `nothing that stays on this phone has a field here`() {
        val names = listOf(HistoryEntry::class.java, Line.Put::class.java, Line.Edit::class.java, Line.Dispute::class.java, Op.Change::class.java, Op.Hello::class.java)
            .flatMap { type -> type.declaredFields.map { it.name.lowercase() } }
        listOf("move", "upi", "photo", "pfp", "person", "group", "local", "share").forEach { word ->
            assertTrue(word, names.none { word in it })
        }
    }
}
