import scala.collection.mutable.ArrayBuffer

/** The public API: send a JSON document, get back a QueryResult.
  *
  * @param transport
  *   where the bytes go. A SerialTransport for the real board, or a fake one in
  *   tests.
  * @param timeoutMillis
  *   how long to wait for a full reply.
  * @param config
  *   The JsonPathConfig so the client matches the hardware.
  */
class AcceleratorClient(
    transport: Transport,
    config: JsonPathConfig,
    timeoutMillis: Int = 2000
) {

  /** Sends one document and waits for the board's reply. */
  def query(json: String): QueryResult = {
    transport.write(Protocol.encode(json))

    val deadline = System.nanoTime() + timeoutMillis * 1000000L
    val received = ArrayBuffer[Byte]()

    while (
      !Protocol.isComplete(received.toArray, config) &&
      System.nanoTime() < deadline
    ) {
      val remainingMillis = ((deadline - System.nanoTime()) / 1000000L).toInt
      received ++= transport.read(math.max(1, remainingMillis))
    }

    if (Protocol.isComplete(received.toArray, config))
      Protocol.decode(received.toArray, config)
    else Timeout(received.toSeq)
  }
}
