package gardening.ports

import java.util.UUID

trait AttentionFeedMetricsApi:
  def touch(connection: UUID): Unit
  def remove(connection: UUID): Unit
