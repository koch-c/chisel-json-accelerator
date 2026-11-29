import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class AcceleratorSpec extends AnyFlatSpec with ChiselScalatestTester {
  private class Driver(c: Accelerator, config: JsonPathConfig, stall: Boolean) {
    val output = scala.collection.mutable.ArrayBuffer.empty[Int]
    var completions = 0
    var allowOutput = true
    private var cycles = 0
    private var heldByte: Option[Int] = None

    def tick(): Unit = {
      val ready = allowOutput && (!stall || cycles % 5 == 0)
      c.io.out.ready.poke(ready.B)
      val valid = c.io.out.valid.peek().litToBoolean
      heldByte.foreach { byte =>
        assert(valid, "Output valid dropped while stalled")
        c.io.out.bits.expect(byte.U)
      }
      if (valid) {
        val byte = c.io.out.bits.peek().litValue.toInt
        if (ready) output += byte
        heldByte = if (ready) None else Some(byte)
      } else heldByte = None
      if (c.io.done.peek().litToBoolean) completions += 1
      c.clock.step()
      cycles += 1
    }

    def send(text: String): Unit = {
      val bytes = text.getBytes("UTF-8").map(_ & 0xff)
      for (batch <- bytes.grouped(8)) {
        c.io.in.valid.poke(true.B)
        c.io.in.bits.count.poke(batch.length.U)
        for (lane <- 0 until 8) {
          c.io.in.bits
            .bytes(lane)
            .poke(
              (if (lane < batch.length) batch(lane) else 0).U
            )
        }
        var waited = 0
        while (!c.io.in.ready.peek().litToBoolean && waited < 2000) {
          tick()
          waited += 1
        }
        assert(waited < 2000, "Input remained stalled")
        tick()
        c.io.in.valid.poke(false.B)
      }
    }

    def waitFor(condition: => Boolean): Unit = {
      var waited = 0
      while (!condition && waited < 2000) {
        tick()
        waited += 1
      }
      assert(condition, "Timed out waiting for extraction")
    }

    def expectBytes(bytes: Seq[Int]): Unit = {
      assert(output.toSeq == bytes, s"Expected $bytes, got ${output.toSeq}")
      output.clear()
    }

    def record(json: String): Unit = {
      val line = json + "\n"
      withClue(s"Input: $json: ") {
        recordBytes(line, AcceleratorGoldenModel.expectedBytes(config, line))
      }
    }

    def recordBytes(json: String, expected: Seq[Int]): Unit = {
      val previous = completions
      send(json)
      waitFor(completions > previous)
      for (_ <- 0 until 4) tick()
      assert(completions == previous + 1, "Expected exactly one done pulse")
      expectBytes(expected)
    }
  }

  private def run(config: JsonPathConfig, stall: Boolean = false)(
      body: Driver => Unit
  ): Unit = {
    test(new Accelerator(config)) { c =>
      c.io.in.valid.poke(false.B)
      c.io.in.bits.count.poke(0.U)
      for (lane <- 0 until 8) c.io.in.bits.bytes(lane).poke(0.U)
      c.io.out.ready.poke(true.B)
      body(new Driver(c, config, stall))
    }
  }

  "Accelerator" should "assemble mixed fields in config order under stalls" in {
    val config = JsonPathConfig(
      Seq(
        FieldSpec(Seq("obj", "n")),
        FieldSpec(Seq("obj", "s"), ValueType.String, 4),
        FieldSpec(Seq("w"), ValueType.Int64)
      ),
      numericParsers = 2
    )
    run(config, stall = true) { d =>
      d.record("""{"w":-1,"obj":{"s":"éé","n":-2147483648}}""")
      d.record("""{"obj":{"n":2147483647,"s":"ééa"},"w":3}""")
      d.record("""{"obj":{"s":"xy","s":"a","n":2147483648}}""")
      d.record("""{"obj":{"n":-2147483649,"s":""}}""")
      d.record("""{"obj":{"n":7,"s":"é\n"},"obj":{"n":1e0}}""")
      d.record("""{"n":42,"s":"unrelated","obj":{"s":1}}""")
    }
  }

  it should "hold completion until LF and output acceptance" in {
    run(JsonPathConfig(Seq(FieldSpec(Seq("v"))))) { d =>
      d.allowOutput = false
      d.send("{\"v\": 1}")
      for (_ <- 0 until 80) d.tick()
      assert(d.completions == 0)
      d.allowOutput = true
      d.waitFor(d.output.length == 6)
      for (_ <- 0 until 10) d.tick()
      assert(d.completions == 0)
      d.recordBytes("\n", Seq(1, 1, 1, 0, 0, 0))
    }
  }

  it should "AND signed integer and exact string predicates" in {
    val n = Seq("n")
    val s = Seq("s")
    val config = JsonPathConfig(
      Seq(FieldSpec(n), FieldSpec(s, ValueType.String, 4)),
      filters = Seq(
        FilterSpec(n, CompareOp.Lt, IntLit(0)),
        FilterSpec(s, CompareOp.Eq, StrLit("é\t"))
      )
    )
    run(config, stall = true) { d =>
      d.record("""{"s":"é\t","n":-1}""")
      d.record("""{"s":"é\tx","n":-1}""")
      d.record("""{"s":"é\t","n":1}""")
      d.record("""{"s":"é\t"}""")
      d.record("""{"s":"é\t","n":2147483648}""")
      d.record("""{"s":"é\t","n":-1,"n":null}""")
      d.record("""{"s":"é\t","n":-2147483648}""")
    }
  }

  it should "send a rejection byte between two kept records" in {
    val path = Seq("v")
    val config = JsonPathConfig(
      Seq(FieldSpec(path)),
      filters = Seq(FilterSpec(path, CompareOp.Gt, IntLit(0)))
    )
    run(config) { d =>
      d.record("""{"v":1}""")
      d.record("""{"v":0}""")
      d.record("""{"v":2}""")
    }
  }

  it should "emit Int64 slots for boundary, invalid, and missing values" in {
    val config = JsonPathConfig(Seq(FieldSpec(Seq("v"), ValueType.Int64)))
    run(config) { d =>
      d.record("""{"v":-9223372036854775808}""")
      d.record("""{"v":9223372036854775807}""")
      d.record("""{"v":-9223372036854775809}""")
      d.record("""{"v":9223372036854775808}""")
      d.record("""{"v":-12.5}""")
      d.record("{}")
    }
  }

  it should "wait for the rejection byte or final kept byte to be accepted" in {
    val path = Seq("v")
    val config = JsonPathConfig(
      Seq(FieldSpec(path)),
      filters = Seq(FilterSpec(path, CompareOp.Eq, IntLit(1)))
    )
    run(config) { d =>
      d.allowOutput = false
      d.send("{}\n")
      for (_ <- 0 until 30) d.tick()
      assert(d.completions == 0 && d.output.isEmpty)
      d.allowOutput = true
      d.waitFor(d.completions == 1)
      d.expectBytes(Seq(0))
      d.send("{\"v\":1}\n")
      d.waitFor(d.output.length == 5)
      d.allowOutput = false
      for (_ <- 0 until 20) d.tick()
      assert(d.completions == 1 && d.output.length == 5)
      d.allowOutput = true
      d.waitFor(d.completions == 2)
      d.expectBytes(Seq(1, 1, 1, 0, 0, 0))
    }
  }
}
