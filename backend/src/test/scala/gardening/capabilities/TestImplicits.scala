package gardening.capabilities

import org.slf4j.LoggerFactory
import java.util.UUID

trait TestImplicits:

  protected def buildUuid(index: Long): UUID = new UUID(0L, index)

  given log: Logger = new Logger:
    private val underlying           = LoggerFactory.getLogger("gardening-test")
    def info(message: String): Unit  = underlying.info(message)
    def error(message: String): Unit = underlying.error(message)
