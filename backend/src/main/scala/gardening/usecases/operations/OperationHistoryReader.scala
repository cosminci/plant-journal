package gardening.usecases.operations

import gardening.domain.*
import gardening.domain.operations.*

import OperationHistoryReader.*

trait OperationHistoryReader:
  def list(plant: PlantId, window: OperationWindow): GetOperationsResult
  def dateRange(plant: PlantId): GetOperationDateRangeResult

object OperationHistoryReader:

  enum GetOperationsResult:
    case Read(page: OperationPage)
    case ReadFailed(reason: Throwable)

  enum GetOperationDateRangeResult:
    case Read(range: OperationDateRange)
    case PlantMissing
    case ReadFailed(reason: Throwable)
