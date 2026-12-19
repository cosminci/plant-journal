package gardening.usecases

import cats.data.NonEmptyList
import gardening.domain.PlantId
import gardening.domain.plants.*

import DormancyStore.*

trait DormancyStore:
  def listPeriods(plant: PlantId): ListDormancyPeriodsResult
  def insertPeriod(plant: PlantId, period: DormancyPeriod): WriteDormancyResult
  def updatePeriods(plant: PlantId, periods: NonEmptyList[DormancyPeriod]): WriteDormancyResult

object DormancyStore:
  enum ListDormancyPeriodsResult:
    case Read(periods: Vector[DormancyPeriod])
    case ReadFailed(reason: Throwable)

  enum WriteDormancyResult:
    case Written
    case WriteFailed(reason: Throwable)
