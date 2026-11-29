package gardening.capabilities

import org.slf4j.LoggerFactory
import java.util.UUID

trait TestImplicits:

  protected def buildUuid(index: Long): UUID = new UUID(0L, index)

  given log: Logger =
    val underlying = LoggerFactory.getLogger("gardening-test")
    Logger.make(underlying.info, underlying.error)
