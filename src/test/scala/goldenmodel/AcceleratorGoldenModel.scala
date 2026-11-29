import com.fasterxml.jackson.core.{
  JsonFactory,
  JsonParser,
  JsonToken,
  StreamReadConstraints
}
import com.fasterxml.jackson.core.JsonToken._
import java.nio.charset.StandardCharsets.UTF_8

/** Byte-level reference for well-formed JSON object lines in the RTL's
  * supported subset. Use plain ASCII keys and literal UTF-8 for non-ASCII
  * string values: the RTL does not decode escaped keys or Unicode escapes in
  * string values.
  */
object AcceleratorGoldenModel {
  // An integer token can occupy most of the accelerator's 4 KiB line buffer.
  private val json = new JsonFactory().setStreamReadConstraints(
    StreamReadConstraints.builder().maxNumberLength(4096).build()
  )

  private sealed abstract class Field(val status: Int)
  private case object Missing extends Field(0)
  private final case class Integer(value: BigInt) extends Field(1)
  private final case class Text(bytes: Vector[Int]) extends Field(1)
  private case object Invalid extends Field(2)
  private case object OutOfRange extends Field(3)

  def expectedBytes(config: JsonPathConfig, jsonLine: String): Seq[Int] = {
    val fields = project(config.fields, jsonLine)
    val keep = config.filters.forall { filter =>
      matches(fields(filter.path), filter)
    }
    if (keep) encode(config.fields, fields) else Vector(0)
  }

  private def project(
      specs: Seq[FieldSpec],
      jsonLine: String
  ): Map[Seq[String], Field] = {
    val byPath = specs.map(spec => spec.path -> spec).toMap
    val found = scala.collection.mutable.Map.empty[Seq[String], Field]
    val parser = json.createParser(jsonLine)

    def visitObject(prefix: Seq[String]): Unit = {
      var token = parser.nextToken()
      while (token == FIELD_NAME) {
        val path = prefix :+ parser.currentName()
        val valueToken = parser.nextToken()
        byPath.get(path) match {
          case Some(spec) =>
            // Update for every matching member, even when the new value is invalid.
            found(path) = classify(spec, valueToken, parser)
            parser.skipChildren()
          case None if valueToken == START_OBJECT => visitObject(path)
          case None                               =>
            // Object-key paths do not descend into arrays.
            parser.skipChildren()
        }
        token = parser.nextToken()
      }
      require(token == END_OBJECT, "Expected end of JSON object")
    }

    try {
      require(parser.nextToken() == START_OBJECT, "Expected a JSON object")
      visitObject(Vector.empty)
      require(parser.nextToken() == null, "Expected exactly one JSON object")
      specs.iterator.map { spec =>
        spec.path -> found.getOrElse(spec.path, Missing)
      }.toMap
    } finally parser.close()
  }

  private def classify(
      spec: FieldSpec,
      token: JsonToken,
      parser: JsonParser
  ): Field = spec.valueType match {
    case ValueType.String if token == VALUE_STRING =>
      val bytes = utf8(parser.getText)
      if (bytes.size <= spec.stringBytes) Text(bytes) else OutOfRange
    case ValueType.Int32 | ValueType.Int64 if token == VALUE_NUMBER_INT =>
      // The token kind distinguishes 1 from 1.0 or 1e0.
      val value = BigInt(parser.getText)
      val limit = BigInt(1) << (8 * slotBytes(spec) - 1)
      if (value >= -limit && value < limit) Integer(value) else OutOfRange
    case _ => Invalid
  }

  private def matches(field: Field, filter: FilterSpec): Boolean =
    (field, filter.value) match {
      case (Integer(value), IntLit(literal)) =>
        filter.op match {
          case CompareOp.Eq => value == literal
          case CompareOp.Lt => value < literal
          case CompareOp.Le => value <= literal
          case CompareOp.Gt => value > literal
          case CompareOp.Ge => value >= literal
        }
      case (Text(bytes), StrLit(literal)) =>
        filter.op == CompareOp.Eq && bytes == utf8(literal)
      case _ => false
    }

  private def encode(
      specs: Seq[FieldSpec],
      fields: Map[Seq[String], Field]
  ): Seq[Int] = {
    val ordered = specs.map(spec => fields(spec.path))
    val header = ordered
      .grouped(4)
      .map { group =>
        group.zipWithIndex.map { case (field, i) =>
          field.status << (2 * i)
        }.sum
      }
      .toVector
    val slots = specs.zip(ordered).flatMap { case (spec, field) =>
      field match {
        case Integer(value) => littleEndian(value, slotBytes(spec))
        case Text(bytes)    =>
          littleEndian(BigInt(bytes.size), 2) ++ bytes.padTo(
            spec.stringBytes,
            0
          )
        case _ => Vector.fill(slotBytes(spec))(0)
      }
    }
    Vector(1) ++ header ++ slots
  }

  private def slotBytes(spec: FieldSpec): Int = spec.valueType match {
    case ValueType.Int32  => 4
    case ValueType.Int64  => 8
    case ValueType.String => 2 + spec.stringBytes
  }

  private def littleEndian(value: BigInt, size: Int): Vector[Int] =
    Vector.tabulate(size)(i => ((value >> (8 * i)) & 0xff).toInt)

  private def utf8(text: String): Vector[Int] =
    text.getBytes(UTF_8).iterator.map(_ & 0xff).toVector
}
