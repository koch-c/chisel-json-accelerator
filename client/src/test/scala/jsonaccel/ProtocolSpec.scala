import java.nio.charset.StandardCharsets.UTF_8
import org.scalatest.flatspec.AnyFlatSpec

class ProtocolSpec extends AnyFlatSpec {

  /** One Int32 field: a kept reply is the outcome byte, one status byte and
    * four value bytes.
    */
  val config = JsonPathConfig(Seq(FieldSpec(Seq("id"))))

  def bytes(values: Int*): Array[Byte] = values.map(_.toByte).toArray

  val rejected = bytes(0)
  val kept = bytes(1, 1, 42, 0, 0, 0)

  "Protocol.encode" should "end the document with a line feed and no padding" in {
    val json = """{"id":42}"""
    assert(Protocol.encode(json).toSeq == (json + "\n").getBytes(UTF_8).toSeq)
  }

  it should "encode the document as UTF-8" in {
    val json = """{"city":"Århus"}""" // 16 characters, but Å is 2 bytes
    assert(Protocol.encode(json).length == 17 + 1)
  }

  it should "refuse a document with a line break in it" in {
    assertThrows[IllegalArgumentException] {
      Protocol.encode("{\"id\":\n42}")
    }
  }

  it should "accept a line of exactly 4096 bytes and refuse a longer one" in {
    def document(size: Int): String = {
      val padding = " " * (size - """{"id":42}""".length)
      s"""{"id":${padding}42}"""
    }
    assert(Protocol.encode(document(4095)).length == 4096)
    assertThrows[IllegalArgumentException] {
      Protocol.encode(document(4096))
    }
  }

  "Protocol.isComplete" should "wait for the outcome byte" in {
    assert(!Protocol.isComplete(bytes(), config))
  }

  it should "treat a rejected reply as complete after one byte" in {
    assert(Protocol.isComplete(rejected, config))
  }

  it should "wait for the whole record of a kept reply" in {
    for (length <- 1 until kept.length) {
      assert(!Protocol.isComplete(kept.take(length), config), s"at $length")
    }
    assert(Protocol.isComplete(kept, config))
  }

  it should "stop on an unknown outcome byte" in {
    assert(Protocol.isComplete(bytes(7), config))
  }

  it should "agree with the board test vectors" in {
    for (request <- FpgaTestCases.requests) {
      val reply = bytes(request.expected: _*)
      assert(Protocol.isComplete(reply, FpgaProfile.config), request.name)
      if (reply.length > 1) {
        assert(
          !Protocol.isComplete(reply.init, FpgaProfile.config),
          request.name
        )
      }
    }
  }

  "Protocol.decode" should "report a rejected record" in {
    assert(Protocol.decode(rejected, config) == Rejected)
  }

  it should "decode an Int32 field" in {
    assert(Protocol.decode(kept, config) == Kept(Seq(IntValue(42))))
  }

  it should "decode a negative integer" in {
    val reply = bytes(1, 1, 0xff, 0xff, 0xff, 0xff)
    assert(Protocol.decode(reply, config) == Kept(Seq(IntValue(-1))))
  }

  it should "turn the other status codes into Missing, Invalid and TooLarge" in {
    def withStatus(status: Int) = bytes(1, status, 0, 0, 0, 0)
    assert(Protocol.decode(withStatus(0), config) == Kept(Seq(Missing)))
    assert(Protocol.decode(withStatus(2), config) == Kept(Seq(Invalid)))
    assert(Protocol.decode(withStatus(3), config) == Kept(Seq(TooLarge)))
  }

  it should "decode the example from the README" in {
    val readme = JsonPathConfig(
      Seq(
        FieldSpec(Seq("id"), ValueType.Int64),
        FieldSpec(Seq("user", "name"), ValueType.String, stringBytes = 32)
      )
    )
    val reply = bytes(1, 0x05) ++ bytes(0x2a, 0, 0, 0, 0, 0, 0, 0) ++
      bytes(3, 0, 0x41, 0x64, 0x61) ++ new Array[Byte](29)
    assert(
      Protocol.decode(reply, readme) ==
        Kept(Seq(IntValue(42), StringValue("Ada")))
    )
  }

  it should "decode a string as UTF-8" in {
    val city = JsonPathConfig(
      Seq(FieldSpec(Seq("city"), ValueType.String, stringBytes = 8))
    )
    val text = "Århus".getBytes(UTF_8) // 6 bytes
    val reply = bytes(1, 1, text.length, 0) ++ text ++ new Array[Byte](2)
    assert(Protocol.decode(reply, city) == Kept(Seq(StringValue("Århus"))))
  }

  it should "find the status of a fifth field in the second status byte" in {
    val five = JsonPathConfig("abcde".map(key => FieldSpec(Seq(key.toString))))
    // Fields 0 to 3 have status 1, 0, 2, 3, packed lowest bits first: 11 10 00 01.
    val reply = bytes(1, 0xe1, 0x01) ++
      bytes(7, 0, 0, 0) ++ new Array[Byte](12) ++ bytes(9, 0, 0, 0)
    assert(
      Protocol.decode(reply, five) ==
        Kept(Seq(IntValue(7), Missing, Invalid, TooLarge, IntValue(9)))
    )
  }

  it should "decode the board test vectors" in {
    def decoded(index: Int): QueryResult = {
      val reply = bytes(FpgaTestCases.requests(index).expected: _*)
      Protocol.decode(reply, FpgaProfile.config)
    }
    assert(
      decoded(0) == Kept(
        Seq(
          IntValue(4294967303L),
          StringValue("Ada"),
          StringValue("Aarhus"),
          StringValue("ready")
        )
      )
    )
    assert(decoded(1) == Rejected)
    assert(decoded(2) == Rejected)
    assert(
      decoded(3) == Kept(
        Seq(
          IntValue(4294967296L),
          StringValue("Bo"),
          Missing,
          StringValue("ready")
        )
      )
    )
  }

  it should "reject a string that claims to be longer than its slot" in {
    val short = JsonPathConfig(
      Seq(FieldSpec(Seq("s"), ValueType.String, stringBytes = 2))
    )
    val reply = bytes(1, 1, 3, 0, 0x41, 0x42)
    assert(Protocol.decode(reply, short) == UnexpectedReply(reply.toSeq))
  }

  it should "reject a reply that does not follow the protocol" in {
    val broken = Seq(
      bytes(), // nothing
      bytes(7), // unknown outcome byte
      bytes(0, 0), // bytes after a rejected reply
      kept.init, // kept reply cut short
      kept :+ 0.toByte // bytes after a kept reply
    )
    for (reply <- broken) {
      assert(Protocol.decode(reply, config) == UnexpectedReply(reply.toSeq))
    }
  }
}
