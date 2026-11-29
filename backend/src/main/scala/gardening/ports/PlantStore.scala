package gardening.ports

import PlantStore.{GetPlantResult, GetPlantsResult, AddPlantResult, ArchivedCountResult, UpdatePlantResult}
import io.github.iltotore.iron.*
import io.github.iltotore.iron.constraint.numeric.GreaterEqual
import gardening.domain.*
import gardening.domain.plants.*

trait PlantStore:
  def addPlant(plant: Plant): AddPlantResult
  def getPlants(status: PlantStatus): GetPlantsResult
  def getArchivedCount: ArchivedCountResult
  def getPlant(plant: PlantId): GetPlantResult
  def updatePlant(plant: Plant): UpdatePlantResult

object PlantStore:

  enum GetPlantResult:
    case Read(plant: Plant)
    case RecordMissing
    case ReadFailed(reason: Throwable)

  enum GetPlantsResult:
    case Read(plants: Vector[Plant])
    case ReadFailed(reason: Throwable)

  enum AddPlantResult:
    case Added
    case AddFailed(reason: Throwable)

  sealed trait ArchivedCountResult

  object ArchivedCountResult:
    sealed abstract case class Counted(count: Long :| GreaterEqual[0L]) extends ArchivedCountResult

    object Counted:
      def apply(count: Long :| GreaterEqual[0L]): Counted = new Counted(count) {}
    final case class ReadFailed(reason: Throwable) extends ArchivedCountResult

  enum UpdatePlantResult:
    case Updated, PlantMissing, TransitionRejected
    case UpdateFailed(reason: Throwable)
