package gardening.usecases.plants

import gardening.domain.*
import gardening.domain.plants.*

import PlantStore.*

trait PlantStore:
  def add(plant: Plant): AddPlantResult
  def read(plant: PlantId): ReadPlantResult
  def update(plant: Plant): UpdatePlantResult
  def archive(plant: PlantId): PlantStore.ArchivePlantResult

object PlantStore:

  enum ReadPlantResult:
    case Found(plant: Plant)
    case RecordMissing
    case ReadFailed(reason: Throwable)

  enum AddPlantResult:
    case Added
    case AddFailed(reason: Throwable)

  enum UpdatePlantResult:
    case Updated, PlantMissing, TransitionRejected
    case UpdateFailed(reason: Throwable)

  enum ArchivePlantResult:
    case Archived
    case PlantMissing, PlantArchived
    case ArchiveFailed(reason: Throwable)
