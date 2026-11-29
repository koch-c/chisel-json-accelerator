/** Moves raw bytes to and from the board. This is the only part of the client
  * that knows a serial port exists.
  *
  * Keeping it this small means a test can swap in a fake implementation (see
  * FakeTransport in the tests) and the client can't tell the difference.
  */
trait Transport extends AutoCloseable {

  /** Sends all of `bytes`. */
  def write(bytes: Array[Byte]): Unit

  /** Waits at most `timeoutMillis` for data and returns whatever arrived, which
    * may be nothing (an empty array) if the time ran out.
    */
  def read(timeoutMillis: Int): Array[Byte]
}
