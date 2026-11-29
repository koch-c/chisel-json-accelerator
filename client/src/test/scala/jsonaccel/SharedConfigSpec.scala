import org.scalatest.flatspec.AnyFlatSpec

/** Checks that the client sees the same JsonPathConfig as the hardware, and
  * pins down the reply sizes that Protocol has to work with.
  */
class SharedConfigSpec extends AnyFlatSpec {

  private val config = FpgaProfile.config

  "The board profile" should "give each field a fixed-size slot" in {
    // Int64, String(32), String(32), String(16). A string slot is its
    // capacity plus a two-byte length.
    assert(config.sizes == Seq(8, 34, 34, 18))
  }

  it should "pack four field statuses into one byte" in {
    assert(config.statusBytes == 1)
  }

  it should "have a 95 byte record" in {
    assert(config.recordBytes == 95)
  }

  "A board reply" should "be one outcome byte, plus the record when kept" in {
    for (request <- FpgaTestCases.requests) {
      val expected = request.expected
      if (expected.head == 0) assert(expected.length == 1, request.name)
      else assert(expected.length == 1 + config.recordBytes, request.name)
    }
  }
}
