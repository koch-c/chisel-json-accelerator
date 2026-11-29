import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class RecordFilterSpec extends AnyFlatSpec with ChiselScalatestTester {
  private def check(c: RecordFilter, bytes: Seq[Int], keep: Boolean): Unit = {
    assert(bytes.size == c.io.record.length)
    c.io.record.zip(bytes).foreach { case (port, byte) => port.poke(byte.U) }
    c.io.keep.expect(keep.B)
  }

  private val n = Seq("n")
  private val comparisons = Seq(
    CompareOp.Eq -> Seq(false, true, false),
    CompareOp.Lt -> Seq(true, false, false),
    CompareOp.Le -> Seq(true, true, false),
    CompareOp.Gt -> Seq(false, false, true),
    CompareOp.Ge -> Seq(false, true, true)
  )

  for ((op, outcomes) <- comparisons) {
    "RecordFilter" should s"apply $op to signed little-endian Int64 values" in {
      val config = JsonPathConfig(
        Seq(FieldSpec(n, ValueType.Int64)),
        filters = Seq(FilterSpec(n, op, IntLit(-256)))
      )
      test(new RecordFilter(config)) { c =>
        for ((value, keep) <- Seq(-257L, -256L, 1L).zip(outcomes)) {
          val payload = (0 until 8).map(i => ((value >>> (8 * i)) & 0xff).toInt)
          withClue(s"$value $op -256: ") { check(c, 1 +: payload, keep) }
        }
      }
    }
  }

  it should "AND numeric and exact UTF-8 predicates and require valid slots" in {
    val s = Seq("s")
    val config = JsonPathConfig(
      Seq(
        FieldSpec(n),
        FieldSpec(Seq("a")),
        FieldSpec(Seq("b")),
        FieldSpec(Seq("c")),
        FieldSpec(s, ValueType.String, 3)
      ),
      filters = Seq(
        FilterSpec(n, CompareOp.Eq, IntLit(42)),
        FilterSpec(s, CompareOp.Eq, StrLit("é"))
      )
    )
    test(new RecordFilter(config)) { c =>
      // s is field 4: its status lives in the second status byte.
      val record = Seq(1, 1, 42, 0, 0, 0) ++ Seq.fill(12)(0) ++
        Seq(2, 0, 0xc3, 0xa9, 0xff) // unused padding isn't compared
      check(c, record, keep = true)
      check(c, record.updated(2, 41), keep = false)
      check(c, record.updated(18, 3), keep = false) // same prefix, extra byte
      check(c, record.updated(19, 1), keep = false) // length uses both bytes
      check(
        c,
        record.updated(21, 0xa8),
        keep = false
      ) // same length, wrong byte
      for (status <- Seq(0, 2, 3); statusByte <- Seq(0, 1)) {
        check(c, record.updated(statusByte, status), keep = false)
      }
    }
  }

  it should "keep records with no predicates even if fields are missing" in {
    test(new RecordFilter(JsonPathConfig(Seq(FieldSpec(n))))) { c =>
      check(c, Seq.fill(5)(0), keep = true)
    }
  }
}
