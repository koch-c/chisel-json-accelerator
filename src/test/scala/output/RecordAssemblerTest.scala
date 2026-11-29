import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class RecordAssemblerSpec extends AnyFlatSpec with ChiselScalatestTester {
  private class Driver(c: RecordAssembler) {
    c.io.record.ready.poke(false.B)
    c.io.reorder.valid.poke(false.B)
    c.io.numbers.foreach(_.valid.poke(false.B))
    c.io.strings.foreach(_.valid.poke(false.B))

    def head(attribute: Int, channel: Int, end: Boolean = false): Unit = {
      c.io.reorder.bits.attributeId.poke(attribute.U)
      c.io.reorder.bits.channel.poke(channel.U)
      c.io.reorder.bits.endOfRecord.poke(end.B)
      c.io.reorder.valid.poke(true.B)
    }

    def number(
        channel: Int,
        magnitude: BigInt,
        negative: Boolean = false,
        isFloat: Boolean = false,
        overflow: Boolean = false
    ): Unit = {
      val in = c.io.numbers(channel)
      in.bits.integer.poke(magnitude.U)
      in.bits.negative.poke(negative.B)
      in.bits.mantissa.poke(0.U)
      in.bits.exp10.poke(0.S)
      in.bits.isFloat.poke(isFloat.B)
      in.bits.overflow.poke(overflow.B)
      in.bits.notANumber.poke(false.B)
      in.valid.poke(true.B)
    }

    def acceptNumber(channel: Int): Unit = {
      c.io.numbers(channel).ready.expect(true.B)
      c.io.reorder.ready.expect(true.B)
      c.clock.step()
      c.io.numbers(channel).valid.poke(false.B)
      c.io.reorder.valid.poke(false.B)
    }

    def text(data: Int, last: Boolean = false): Unit = {
      val in = c.io.strings(0)
      in.bits.data.poke(data.U)
      in.bits.last.poke(last.B)
      in.valid.poke(true.B)
      in.ready.expect(true.B)
      c.io.reorder.ready.expect(last.B)
      c.clock.step()
      in.valid.poke(false.B)
      if (last) c.io.reorder.valid.poke(false.B)
    }

    def finish(): Unit = {
      c.io.record.valid.expect(false.B)
      head(0, 0, end = true)
      c.io.reorder.ready.expect(true.B)
      c.clock.step()
      c.io.reorder.valid.poke(false.B)
    }

    def expectRecord(bytes: Seq[Int]): Unit = {
      assert(bytes.size == c.io.record.bits.length)
      c.io.record.valid.expect(true.B)
      c.io.record.bits.zip(bytes).foreach { case (port, byte) =>
        port.expect(byte.U)
      }
    }

    def acceptRecord(): Unit = {
      c.io.record.ready.poke(true.B)
      c.clock.step()
      c.io.record.ready.poke(false.B)
      c.io.record.valid.expect(false.B)
    }
  }

  "RecordAssembler" should "drain an overlong string before taking the next descriptor" in {
    val config = JsonPathConfig(
      Seq(FieldSpec(Seq("n")), FieldSpec(Seq("s"), ValueType.String, 2)),
      numericParsers = 2
    )
    test(new RecordAssembler(config)) { c =>
      val d = new Driver(c)
      d.head(1, 2)
      d.number(1, 0x12345678)
      for (byte <- "abc") {
        c.io.numbers(1).ready.expect(false.B)
        d.text(byte.toInt)
      }
      d.text(0, last = true)

      d.head(0, 1)
      c.io.numbers(0).ready.expect(false.B)
      d.acceptNumber(1)
      d.finish()

      val expected = Seq(0x0d, 0x78, 0x56, 0x34, 0x12, 0, 0, 0, 0)
      d.head(1, 2)
      for (_ <- 0 until 3) {
        d.expectRecord(expected)
        c.io.reorder.ready.expect(false.B)
        c.io.strings(0).ready.expect(false.B)
        c.clock.step()
      }
      d.acceptRecord()

      d.text('x'.toInt)
      d.text(0, last = true)
      d.finish()
      d.expectRecord(Seq(4, 0, 0, 0, 0, 1, 0, 'x'.toInt, 0))
    }
  }

  it should "encode signed limits and zero the payload of invalid numbers" in {
    val config = JsonPathConfig(Seq(FieldSpec(Seq("n"))))
    test(new RecordAssembler(config)) { c =>
      val d = new Driver(c)
      val limit = BigInt(1) << 31
      def check(
          magnitude: BigInt,
          bytes: Seq[Int],
          negative: Boolean = false,
          isFloat: Boolean = false,
          overflow: Boolean = false
      ): Unit = {
        d.head(0, 0)
        d.number(0, magnitude, negative, isFloat, overflow)
        d.acceptNumber(0)
        d.finish()
        d.expectRecord(bytes)
        d.acceptRecord()
      }

      check(limit - 1, Seq(1, 255, 255, 255, 127))
      check(limit, Seq(1, 0, 0, 0, 128), negative = true)
      check(limit, Seq(3, 0, 0, 0, 0))
      check(limit + 1, Seq(3, 0, 0, 0, 0), negative = true)
      check(1, Seq(3, 0, 0, 0, 0), overflow = true)
      check(1, Seq(2, 0, 0, 0, 0), isFloat = true)
    }
  }
}
