/** What the board reported for one field of a kept record. */
sealed trait FieldValue

/** An Int32 or Int64 field. A Long holds both. */
final case class IntValue(value: Long) extends FieldValue

/** A String field, decoded from UTF-8. */
final case class StringValue(value: String) extends FieldValue

/** The key was not in the document. */
case object Missing extends FieldValue

/** The value was not of the configured type, such as a string, a float or null
  * in an integer field, or a string with an escape the board can't decode.
  */
case object Invalid extends FieldValue

/** The value was of the right type but did not fit: an integer outside the
  * field's range, or a string longer than its capacity.
  */
case object TooLarge extends FieldValue

/** What one query to the board can end in. */
sealed trait QueryResult

/** The board answered 00: the record did not pass the filters. */
case object Rejected extends QueryResult

/** The board answered 01 followed by the record. `values` has one entry per
  * field, in the order of `JsonPathConfig.fields`.
  */
final case class Kept(values: Seq[FieldValue]) extends QueryResult

/** No complete reply arrived in time. `received` is what did arrive. */
final case class Timeout(received: Seq[Byte]) extends QueryResult

/** The reply does not follow the protocol. */
final case class UnexpectedReply(received: Seq[Byte]) extends QueryResult
