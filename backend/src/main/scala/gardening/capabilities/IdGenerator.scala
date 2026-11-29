package gardening.capabilities

import java.util.UUID

trait IdGenerator:
  def nextId(): UUID
