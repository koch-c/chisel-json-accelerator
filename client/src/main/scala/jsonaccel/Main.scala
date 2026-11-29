import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Paths}
import scala.util.{Failure, Success, Try, Using}

// Command-line entry point: sends one JSON file to the board and prints the reply.

//Run with `sbt "client/runMain Main <port> <json-file>"`.

object Main {

  val ExitKept = 0
  val ExitRejected = 1
  val ExitUsage = 2
  val ExitError = 3

  def main(args: Array[String]): Unit = {
    if (args.length != 2) {
      System.err.println("usage: Main <port> <json-file>")
      System.err.println(
        "  port       COM4 style on Windows, /dev/ttyUSB1 style on Linux"
      )
      System.err.println("  json-file  one JSON object on a single line")
      sys.exit(ExitUsage)
    }

    val portName = args(0)
    val jsonPath = args(1)

    // Both steps can throw (missing file, port that won't open), so they run
    // inside a Try. Using closes the port whether the query succeeds or not.
    val result: Try[QueryResult] = for {
      json <- Try(Files.readString(Paths.get(jsonPath), StandardCharsets.UTF_8))
      reply <- Using(new SerialTransport(portName)) { transport =>
        new AcceleratorClient(transport, FpgaProfile.config).query(json.trim)
      }
    } yield reply

    val exitCode = result match {
      case Success(Kept(values)) =>
        for ((path, value) <- FpgaProfile.config.paths.zip(values)) {
          println(s"${path.mkString(".")} = ${show(value)}")
        }
        ExitKept
      case Success(Rejected) =>
        System.err.println("the record did not pass the filters")
        ExitRejected
      case Success(Timeout(received)) =>
        System.err.println(
          s"timed out waiting for the board (received so far: ${hex(received)})"
        )
        ExitError
      case Success(UnexpectedReply(received)) =>
        System.err.println(
          s"unexpected reply from the board: ${hex(received)}"
        )
        ExitError
      case Failure(error) =>
        System.err.println(s"error: $error")
        ExitError
    }

    sys.exit(exitCode)
  }

  /** Shows bytes as two-digit hex, like `01 05 2a`. */
  private def hex(bytes: Seq[Byte]): String =
    if (bytes.isEmpty) "(no bytes)"
    else bytes.map(b => f"${b & 0xff}%02x").mkString(" ")

  /** Shows one field the way it is printed to the user. */
  private def show(value: FieldValue): String = value match {
    case IntValue(number)  => number.toString
    case StringValue(text) => "\"" + text + "\""
    case Missing           => "(missing)"
    case Invalid           => "(invalid)"
    case TooLarge          => "(too large)"
  }
}
