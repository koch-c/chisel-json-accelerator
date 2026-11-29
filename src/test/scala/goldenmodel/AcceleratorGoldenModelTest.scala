import org.scalatest.flatspec.AnyFlatSpec

class AcceleratorGoldenModelSpec extends AnyFlatSpec {
  "AcceleratorGoldenModel" should "encode a mixed record with a multi-byte status header" in {
    val config = JsonPathConfig(
      Seq(
        FieldSpec(Seq("n")),
        FieldSpec(Seq("s"), ValueType.String, 4),
        FieldSpec(Seq("big"), ValueType.Int64),
        FieldSpec(Seq("repeat")),
        FieldSpec(Seq("missing")),
        FieldSpec(Seq("wide"), ValueType.Int64)
      )
    )
    val line =
      """{"wide":-9223372036854775808,"s":"é\n","n":-2,"repeat":1,"repeat":1e0,"big":9223372036854775808}""" + "\n"
    // Kept; valid, valid, out of range, invalid; missing, valid.
    val header = Seq(1, 0xb5, 0x04)
    val number = Seq(0xfe, 0xff, 0xff, 0xff) // -2
    val text = Seq(3, 0, 0xc3, 0xa9, 10, 0) // é followed by LF, then padding
    val wide = Seq(0, 0, 0, 0, 0, 0, 0, 0x80) // Int64 min
    val expected = header ++ number ++ text ++ Seq.fill(16)(0) ++ wide
    assert(AcceleratorGoldenModel.expectedBytes(config, line) == expected)
  }

  it should "compare signed integers and require a valid field" in {
    val path = Seq("n")
    val cases = Seq(
      (CompareOp.Eq, -1, 0),
      (CompareOp.Lt, -2, -1),
      (CompareOp.Le, -1, 0),
      (CompareOp.Gt, 0, -1),
      (CompareOp.Ge, -1, -2)
    )
    for ((op, pass, fail) <- cases) {
      withClue(s"Operator: $op: ") {
        val config = JsonPathConfig(
          Seq(FieldSpec(path)),
          filters = Seq(FilterSpec(path, op, IntLit(-1)))
        )
        def response(line: String): Seq[Int] =
          AcceleratorGoldenModel.expectedBytes(config, line)

        val payload =
          if (pass == 0) Seq(0, 0, 0, 0)
          else Seq(pass & 0xff, 0xff, 0xff, 0xff)
        assert(response(s"""{"n":$pass}""") == (Seq(1, 1) ++ payload))
        assert(response(s"""{"n":$fail}""") == Seq(0))
        assert(response("{}") == Seq(0))
        assert(response("""{"n":-1.0}""") == Seq(0))
        assert(response("""{"n":-2147483649}""") == Seq(0))
      }
    }
  }

  it should "match decoded strings exactly and ignore arrays on object-key paths" in {
    val path = Seq("obj", "s")
    val config = JsonPathConfig(
      Seq(FieldSpec(path, ValueType.String, 5)),
      filters = Seq(FilterSpec(path, CompareOp.Eq, StrLit("é\t")))
    )
    def response(line: String): Seq[Int] =
      AcceleratorGoldenModel.expectedBytes(config, line)

    val kept = Seq(1, 1, 3, 0, 0xc3, 0xa9, 9, 0, 0)
    assert(response("""{"obj":{"s":"é\t"}}""") == kept)
    assert(response("""{"obj":{"s":"é\n"}}""") == Seq(0))
    assert(response("""{"obj":{"s":"é\tx"}}""") == Seq(0))
    assert(response("""{"obj":[{"s":"é\t"}]}""") == Seq(0))
  }
}
