package com.kg.merapaisa.sync.wire

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class MessageTest {

    private val put = Line.Put("u1", 0, 500_00, 1_700_000_000_000, "lunch")
    private val everyOp: List<Op> = listOf(
        Op.Hello("Parth", "INR"),
        Op.Compare,
        Op.History(
            7, 1, 2,
            listOf(
                HistoryEntry("u1", -500_00, 1_700_000_000_000, "चाय, \"with\" \uD83D\uDE42\nand more"),
                HistoryEntry("u2", 0, 0, "", Kind.Move, kept = true, made = true),
                HistoryEntry("open-1", 1, 5, "Opening balance", Kind.Opening)
            ),
            listOf("c1", "c2")
        ),
        Op.Pairs(7, listOf(0 to 4, 3 to 1), listOf(2), emptyList()),
        Op.Change("x1", What.Add, listOf(put)),
        Op.Change("x2", What.Edit, listOf(Line.Put("u1", 3, 200_00, null, null), Line.Put("u2", 1, 0, null, "dinner", Kind.Move))),
        Op.Change("x3", What.Reverse, listOf(put), listOf(Cover("u3", 1), Cover("u4", 9)), others = 2),
        Op.Change("x4", What.Delete, listOf(Line.Remove("u1", 2))),
        Op.Answer(listOf("a", "b"), listOf("c"), listOf("d")),
        Op.Withdraw("x1"),
        Op.Decide("x1", true),
        Op.Same("x1", "x2"),
        Op.Leave
    )

    private fun read(text: String) = decodeMessage(text.toByteArray())
    private fun roundTrip(op: Op): Op = (decodeMessage(encodeMessage(Message(3, Tally(9, 4, -120_00), op))) as Reading.Ok)
        .message.also { assertEquals(3L, it.number); assertEquals(Tally(9, 4, -120_00), it.tally) }.op

    @Test
    fun `every message reads back as it was written`() {
        everyOp.forEach { assertEquals(it, roundTrip(it)) }
        assertEquals("one of each", 10, everyOp.map { it::class }.toSet().size)
        What.entries.forEach { what -> assertEquals(Op.Change("x", what, listOf(put)), roundTrip(Op.Change("x", what, listOf(put)))) }
        assertEquals(Message(1, null, Op.Leave), (decodeMessage(encodeMessage(Message(1, null, Op.Leave))) as Reading.Ok).message)
    }

    @Test
    fun `mirroring turns every amount round and nothing else, and twice is where it began`() {
        everyOp.forEach { assertEquals(it, it.mirrored().mirrored()) }
        assertEquals(Op.Change("x1", What.Add, listOf(put.copy(amountMinor = -500_00))), everyOp[4].mirrored())
        assertEquals(listOf(500_00L, 0L, -1L), (everyOp[2].mirrored() as Op.History).entries.map { it.amountMinor })
    }

    @Test
    fun `a message from a later version stops here instead of being guessed at`() {
        assertEquals(Reading.Newer, read("""{"v":2,"n":1,"t":"leave"}"""))
        assertEquals(Reading.Newer, read("""{"v":1,"n":1,"t":"rename"}"""))
        assertEquals(Reading.Newer, read("""{"v":1,"n":1,"t":"change","id":"x","what":"forgive","lines":[{"remove":"u","base":1}],"covers":[],"others":0}"""))
        assertEquals(Reading.Newer, read("""{"v":1,"n":1,"t":"change","id":"x","what":"add","lines":[{"put":"u","base":0,"amount":1,"time":1,"note":"","kind":"loan"}],"covers":[],"others":0}"""))
        assertTrue("a field it doesn't know is only a field", read("""{"v":1,"n":1,"t":"leave","why":"moved"}""") is Reading.Ok)
    }

    @Test
    fun `what the app couldn't have written is refused`() {
        fun change(line: String, rest: String = ""","covers":[],"others":0""") =
            read("""{"v":1,"n":1,"t":"change","id":"x","what":"add","lines":[$line]$rest}""")
        assertTrue(change("""{"put":"u","base":0,"amount":1,"time":1,"note":""}""") is Reading.Ok)
        listOf(
            change("""{"put":"u","base":0,"amount":99999999999999,"time":1,"note":""}"""),
            change("""{"put":"u","base":0,"amount":${Long.MIN_VALUE},"time":1,"note":""}"""),
            change("""{"put":"u","base":0,"amount":1,"time":1,"note":"${"a".repeat(501)}"}"""),
            change("""{"put":"u","base":0,"amount":1,"note":""}"""),
            change("""{"put":"u","base":0,"amount":1,"time":1}"""),
            change("""{"put":"u","base":0,"amount":1,"time":-1,"note":""}"""),
            change("""{"put":"","base":0,"amount":1,"time":1,"note":""}"""),
            change("""{"put":"${"u".repeat(65)}","base":0,"amount":1,"time":1,"note":""}"""),
            change("""{"put":"u","base":-1,"amount":1,"time":1,"note":""}"""),
            change("""{"remove":"u","base":0}"""),
            change(""),
            change("""{"put":"u","base":0,"amount":1,"time":1,"note":""}""", ""","covers":[["u"]],"others":0"""),
            change("""{"put":"u","base":0,"amount":1,"time":1,"note":""}""", ""","covers":[["u",0]],"others":0"""),
            change("""{"put":"u","base":0,"amount":1,"time":1,"note":""}""", ""","covers":[],"others":-1"""),
            read("""{"v":1,"n":0,"t":"leave"}"""),
            read("""{"v":1,"t":"leave"}"""),
            read("""{"v":0,"n":1,"t":"leave"}"""),
            read("""{"v":1,"n":1,"c":[1,2],"t":"leave"}"""),
            read("""{"v":1,"n":1,"c":[1,-2,3],"t":"leave"}"""),
            read("""{"v":1,"n":1,"t":"hello","name":"${"a".repeat(101)}","currency":"INR"}"""),
            read("""{"v":1,"n":1,"t":"pairs","start":1,"same":[1,2,3],"keepA":[],"keepB":[]}"""),
            read("""{"v":1,"n":1,"t":"pairs","start":1,"same":[1,-2],"keepA":[],"keepB":[]}"""),
            read("""{"v":1,"n":1,"t":"history","start":1,"part":3,"of":2,"entries":[],"cleared":[]}"""),
            read("""{"v":1,"n":1,"t":"answer","yes":[""],"no":[],"had":[]}"""),
            read("""{"v":1,"n":1,"t":"decide","id":"x","apply":"yes"}"""),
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
            if (op is Op.Change) op.lines.filterIsInstance<Line.Put>().forEach { line ->
                assertTrue(isSendable(line.amountMinor, line.timestamp ?: 0, line.note.orEmpty()))
            }
        }
    }

    @Test
    fun `what can't be sent is told before it is sent`() {
        assertTrue(isSendable(99_999_999_999L, 1, "a".repeat(500)))
        assertFalse(isSendable(100_000_000_000L, 1, ""))
        assertFalse(isSendable(1, 1, "a".repeat(501)))
        assertFalse(isSendable(1, -1, ""))
    }

    /** A message has no room for what only this phone should know. `MoveLinkStaysHomeTest` is the same for links. */
    @Test
    fun `nothing that stays on this phone has a field here`() {
        val names = listOf(HistoryEntry::class.java, Line.Put::class.java, Line.Remove::class.java, Op.Change::class.java, Op.Hello::class.java)
            .flatMap { type -> type.declaredFields.map { it.name.lowercase() } }
        listOf("move", "upi", "photo", "pfp", "person", "group", "local", "share").forEach { word ->
            assertTrue(word, names.none { word in it })
        }
    }
}
