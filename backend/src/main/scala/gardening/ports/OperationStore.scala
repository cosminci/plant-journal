package gardening.ports

import OperationStore.{GetOperationDateRangeResult, GetOperationResult, GetOperationsResult, GetLatestRepotResult, AddOperationResult, OperationCompensationResult, EditOperationResult}
import gardening.domain.*
import gardening.domain.operations.*

import java.time.Instant

trait OperationStore:
  def getOperations(plant: PlantId, window: OperationWindow): GetOperationsResult
  def getOperationDateRange(plant: PlantId): GetOperationDateRangeResult
  def getLatestRepot(plant: PlantId): GetLatestRepotResult
  def getOperation(operation: OperationId): GetOperationResult
  def addOperation(operation: Operation): AddOperationResult
  def logRepot(id: OperationId, plant: PlantId, date: Instant, details: OperationDetails.Repot): AddOperationResult
  def updateOperation(operation: OperationId, details: OperationDetails): EditOperationResult
  def editRepot(operation: OperationId, details: OperationDetails.Repot): EditOperationResult
  def removeOperation(operation: OperationId): OperationCompensationResult

object OperationStore:

  enum GetOperationDateRangeResult:
    case Read(range: OperationDateRange)
    case PlantMissing
    case ReadFailed(reason: Throwable)

  enum GetOperationResult:
    case Read(operation: Operation)
    case RecordMissing
    case ReadFailed(reason: Throwable)

  enum GetOperationsResult:
    case Read(page: OperationPage)
    case ReadFailed(reason: Throwable)

  enum GetLatestRepotResult:
    case Found(operation: Operation)
    case NotRecorded
    case ReadFailed(reason: Throwable)

  enum AddOperationResult:
    case Logged(id: OperationId)
    case LoggingFailed(reason: Throwable)

  enum OperationCompensationResult:
    case Compensated
    case CompensationFailed(reason: Throwable)

  enum EditOperationResult:
    case Edited(operation: Operation)
    case OperationMissing
    case OperationTypeMismatch
    case InvalidReferences(reason: InvalidOperationReferences)
    case EditFailed(reason: Throwable)

  enum InvalidOperationReferences:
    case UnknownPesticides(ids: Set[PesticideId])
    case UnknownSubstrateComponents(ids: Set[SubstrateComponentId])
