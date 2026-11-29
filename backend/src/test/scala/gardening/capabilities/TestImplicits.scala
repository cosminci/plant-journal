package gardening.capabilities

import org.slf4j.LoggerFactory

trait TestImplicits:

  export gardening.TestIds.buildUuid

  given log: Logger =
    val underlying = LoggerFactory.getLogger("gardening-test")
    Logger.make(underlying.info, underlying.error)
