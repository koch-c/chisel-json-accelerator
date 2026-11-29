import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class RecordSerializerSpec extends AnyFlatSpec with ChiselScalatestTester {
  "RecordSerializer" should "hold each byte under backpressure and retire only at the end of each frame" in {
    test(new RecordSerializer(3)) { c =>
      def offer(keep: Boolean, payload: Seq[Int]): Unit = {
        c.io.record.valid.poke(true.B)
        c.io.keep.poke(keep.B)
        c.io.record.bits.zip(payload).foreach { case (port, byte) =>
          port.poke(byte.U)
        }
      }

      def take(byte: Int, last: Boolean, stall: Int = 0): Unit = {
        def expectByte(): Unit = {
          c.io.out.valid.expect(true.B)
          c.io.out.bits.expect(byte.U)
        }
        c.io.out.ready.poke(false.B)
        for (_ <- 0 until stall) {
          expectByte()
          c.io.record.ready.expect(false.B)
          c.clock.step()
        }
        c.io.out.ready.poke(true.B)
        expectByte()
        c.io.record.ready.expect(last.B)
        c.clock.step()
      }

      c.io.record.valid.poke(false.B)
      c.io.out.ready.poke(true.B)
      c.io.out.valid.expect(false.B)
      c.clock.step(2)

      // Change the producer's bits only after its handshake, with no idle gap.
      offer(keep = true, Seq(0x12, 0x34, 0x56))
      take(1, last = false, stall = 2)
      take(0x12, last = false)
      take(0x34, last = false, stall = 2)
      take(0x56, last = true, stall = 3)

      offer(keep = false, Seq(0xaa, 0xbb, 0xcc))
      take(0, last = true, stall = 2)

      offer(keep = true, Seq(0xff, 0, 0x80))
      take(1, last = false)
      take(0xff, last = false)
      take(0, last = false)
      take(0x80, last = true)

      c.io.record.valid.poke(false.B)
      c.io.out.valid.expect(false.B)
    }
  }
}
