package gardening

import java.util.UUID

object TestIds:
  def buildUuid(index: Long): UUID = new UUID(0x4000L, Long.MinValue | index)
