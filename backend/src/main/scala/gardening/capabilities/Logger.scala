package gardening.capabilities

trait Logger:
  def info(message: String): Unit
  def error(message: String): Unit

  final def errorWithCause(operation: String, cause: Throwable): Unit =
    error(s"$operation failed: ${cause.getClass.getSimpleName}: ${cause.getMessage}")

object Logger:

  def make(writeInfo: String => Unit, writeError: String => Unit): Logger = LiveLogger(writeInfo, writeError)

  final private class LiveLogger(writeInfo: String => Unit, writeError: String => Unit) extends Logger:
    override def info(message: String): Unit  = writeInfo(message)
    override def error(message: String): Unit = writeError(message)
