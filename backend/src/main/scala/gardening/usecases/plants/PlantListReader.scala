package gardening.usecases.plants

import gardening.domain.plants.*
import io.github.iltotore.iron.*
import io.github.iltotore.iron.constraint.numeric.GreaterEqual

import PlantListReader.*

trait PlantListReader:
  def list(status: PlantStatus): ListPlantsResult
  def countArchived: CountArchivedPlantsResult

object PlantListReader:

  enum ListPlantsResult:
    case Listed(plants: Vector[Plant])
    case ReadFailed(reason: Throwable)

  enum CountArchivedPlantsResult:
    case Counted(count: Long :| GreaterEqual[0L])
    case ReadFailed(reason: Throwable)
