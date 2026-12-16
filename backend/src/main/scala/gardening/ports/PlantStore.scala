package gardening.ports

import gardening.domain.*
import gardening.domain.plants.*
import io.github.iltotore.iron.*
import io.github.iltotore.iron.constraint.numeric.GreaterEqual

import PlantStore.ReadPlantResult
import PlantStore.ListPlantsResult
import PlantStore.AddPlantResult
import PlantStore.CountArchivedPlantsResult
import PlantStore.UpdatePlantResult

trait PlantStore:
  def add(plant: Plant): AddPlantResult
  def list(status: PlantStatus): ListPlantsResult
  def countArchived: CountArchivedPlantsResult
  def read(plant: PlantId): ReadPlantResult
  def update(plant: Plant): UpdatePlantResult

object PlantStore:

  enum ReadPlantResult:
    case Found(plant: Plant)
    case RecordMissing
    case ReadFailed(reason: Throwable)

  enum ListPlantsResult:
    case Listed(plants: Vector[Plant])
    case ReadFailed(reason: Throwable)

  enum AddPlantResult:
    case Added
    case AddFailed(reason: Throwable)

  enum CountArchivedPlantsResult:
    case Counted(count: Long :| GreaterEqual[0L])
    case ReadFailed(reason: Throwable)

  enum UpdatePlantResult:
    case Updated, PlantMissing, TransitionRejected
    case UpdateFailed(reason: Throwable)
