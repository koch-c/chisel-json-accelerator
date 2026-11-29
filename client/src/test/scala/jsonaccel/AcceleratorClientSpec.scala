import org.scalatest.flatspec.AnyFlatSpec

/** Drives AcceleratorClient through FakeTransport, so these tests check the
  * client's logic (writing, collecting, timing out) without a board. The reply
  * formats themselves are covered by ProtocolSpec.
  */
class AcceleratorClientSpec extends AnyFlatSpec {

  val config = JsonPathConfig(Seq(FieldSpec(Seq("id"))))
  val json = """{"id":42}"""

  val rejected: Seq[Byte] = Seq[Byte](0)
  val kept: Seq[Byte] = Seq[Byte](1, 1, 42, 0, 0, 0)

  def clientFor(
      transport: Transport,
      timeoutMillis: Int = 200
  ): AcceleratorClient =
    new AcceleratorClient(transport, config, timeoutMillis)

  /** Runs `body` and returns its result with the elapsed wall-clock time. */
  def timed[A](body: => A): (A, Long) = {
    val start = System.nanoTime()
    val result = body
    (result, (System.nanoTime() - start) / 1000000)
  }

  "AcceleratorClient" should "write the encoded document exactly once" in {
    val transport = new FakeTransport(Seq(kept))
    clientFor(transport).query(json)
    assert(transport.written.toSeq == Protocol.encode(json).toSeq)
  }

  it should "return the record from a reply that arrives in one piece" in {
    val transport = new FakeTransport(Seq(kept))
    assert(clientFor(transport).query(json) == Kept(Seq(IntValue(42))))
  }

  it should "collect a reply that arrives in several chunks" in {
    val transport =
      new FakeTransport(Seq(kept.take(1), kept.slice(1, 4), kept.drop(4)))
    assert(clientFor(transport).query(json) == Kept(Seq(IntValue(42))))
  }

  it should "report a rejected record" in {
    val transport = new FakeTransport(Seq(rejected))
    assert(clientFor(transport).query(json) == Rejected)
  }

  it should "stop reading as soon as the reply is complete" in {
    val transport = new FakeTransport(Seq(kept, Seq[Byte](9, 9)))
    assert(clientFor(transport).query(json) == Kept(Seq(IntValue(42))))
    assert(transport.unreadChunks == 1)
  }

  it should "pass an unknown outcome byte on without waiting" in {
    val transport = new FakeTransport(Seq(Seq[Byte](7)))
    val (result, elapsed) =
      timed(clientFor(transport, timeoutMillis = 1000).query(json))
    assert(result == UnexpectedReply(Seq[Byte](7)))
    assert(elapsed < 500, s"waited $elapsed ms on a reply that was complete")
  }

  it should "time out with nothing received when the board never answers" in {
    val transport = new FakeTransport(Seq.empty)
    val (result, elapsed) =
      timed(clientFor(transport, timeoutMillis = 100).query(json))
    assert(result == Timeout(Seq.empty))
    assert(elapsed >= 100, s"gave up after only $elapsed ms")
    assert(elapsed < 1000, s"took $elapsed ms for a 100 ms timeout")
  }

  it should "keep what arrived before timing out" in {
    val transport = new FakeTransport(Seq(kept.take(3)))
    val result = clientFor(transport, timeoutMillis = 100).query(json)
    assert(result == Timeout(kept.take(3)))
  }

  it should "apply the timeout to the whole reply, not to each read" in {
    // A kept reply that trickles in one byte every 20 ms, with a record far
    // longer than the timeout allows: each read finishes well within the
    // timeout, but the client must still give up after about 100 ms.
    val slow = JsonPathConfig(
      Seq(FieldSpec(Seq("s"), ValueType.String, stringBytes = 200))
    )
    val chunks = Seq[Byte](1) +: Seq.fill(200)(Seq[Byte](0))
    val transport = new FakeTransport(chunks, delayMillis = 20)
    val client = new AcceleratorClient(transport, slow, timeoutMillis = 100)
    val (result, elapsed) = timed(client.query(json))
    assert(result.isInstanceOf[Timeout], s"expected a Timeout, got $result")
    assert(elapsed < 1500, s"took $elapsed ms for a 100 ms timeout")
  }

  it should "answer one query after another without a reset" in {
    val transport = new FakeTransport(Seq(kept, rejected))
    val client = clientFor(transport)
    assert(client.query(json) == Kept(Seq(IntValue(42))))
    assert(client.query(json) == Rejected)
  }
}
