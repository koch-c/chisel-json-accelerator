import java.nio.charset.StandardCharsets.UTF_8
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN

/** Encoding and decoding for the accelerator's UART protocol. */
object Protocol {

  val BaudRate: Int = 115200

  /** The board buffers one record, including its line feed. */
  val MaxLineBytes: Int = 4096

  /** The outcome byte that starts every reply. */
  val RejectedByte: Byte = 0
  val KeptByte: Byte = 1

  /** Turns a JSON document into the bytes to write to the UART: UTF-8 encoded
    * and ended by a line feed. The board treats a line feed as the end of the
    * record, so the document itself must not contain one.
    */
  def encode(json: String): Array[Byte] = {
    require(!json.contains('\n'), "the document must be on a single line")
    val line = json.getBytes(UTF_8) :+ '\n'.toByte
    require(
      line.length <= MaxLineBytes,
      s"the document is ${line.length} bytes with its line feed, the limit is $MaxLineBytes"
    )
    line
  }

  /** True once `received` holds a whole reply and the client can stop reading.
    * A reply that starts with an unknown outcome byte also counts as complete,
    * so the client hands it to `decode` instead of waiting for a timeout.
    */
  def isComplete(received: Array[Byte], config: JsonPathConfig): Boolean =
    received.headOption match {
      case None           => false
      case Some(KeptByte) => received.length >= 1 + config.recordBytes
      case Some(_)        => true
    }

  /** Turns a complete reply into a result. */
  def decode(reply: Array[Byte], config: JsonPathConfig): QueryResult =
    reply.headOption match {
      case Some(RejectedByte) if reply.length == 1 =>
        Rejected
      case Some(KeptByte) if reply.length == 1 + config.recordBytes =>
        val values =
          config.fields.indices.map(i => fieldValue(reply.tail, config, i))
        if (values.contains(None)) UnexpectedReply(reply.toSeq)
        else Kept(values.flatten)
      case _ =>
        UnexpectedReply(reply.toSeq)
    }

  /** Reads field `index` out of a record (the reply without its outcome byte).
    * None means the slot can't have come from the board.
    */
  private def fieldValue(
      record: Array[Byte],
      config: JsonPathConfig,
      index: Int
  ): Option[FieldValue] = {
    // Two status bits per field, four fields per byte, lowest bits first.
    val status = (record(index / 4) >> (2 * (index % 4))) & 3
    val field = config.fields(index)
    val slot = ByteBuffer
      .wrap(
        record,
        config.statusBytes + config.offsets(index),
        config.sizes(index)
      )
      .order(LITTLE_ENDIAN)

    status match {
      case 0 => Some(Missing)
      case 2 => Some(Invalid)
      case 3 => Some(TooLarge)
      case _ =>
        field.valueType match {
          case ValueType.Int32  => Some(IntValue(slot.getInt))
          case ValueType.Int64  => Some(IntValue(slot.getLong))
          case ValueType.String =>
            val length = slot.getShort & 0xffff
            if (length > field.stringBytes) None
            else {
              val text = new Array[Byte](length)
              slot.get(text)
              Some(StringValue(new String(text, UTF_8)))
            }
        }
    }
  }
}
