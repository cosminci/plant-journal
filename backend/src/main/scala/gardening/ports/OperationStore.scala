package gardening.ports

import gardening.domain.*
import gardening.domain.operations.*

import OperationStore.GetOperationDateRangeResult
import OperationStore.GetOperationResult
import OperationStore.GetOperationsResult
import OperationStore.GetLatestRepotResult
import OperationStore.AddOperationResult
import OperationStore.RemoveOperationResult
import OperationStore.EditOperationResult

trait OperationStore:
  def getOperations(plant: PlantId, window: OperationWindow): GetOperationsResult
  def getOperationDateRange(plant: PlantId): GetOperationDateRangeResult
  def getLatestRepot(plant: PlantId): GetLatestRepotResult
  def getOperation(operation: OperationId): GetOperationResult
  def addOperation(operation: Operation, maybePlantSubstrate: Option[Substrate]): AddOperationResult
  def updateOperation(operation: OperationId, details: OperationDetails, maybePlantSubstrate: Option[Substrate]): EditOperationResult
  def removeOperation(operation: OperationId): RemoveOperationResult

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

  enum RemoveOperationResult:
    case Removed
    case OperationMissing
    case RemoveFailed(reason: Throwable)

  enum EditOperationResult:
    case Edited(operation: Operation)
    case OperationMissing
    case OperationTypeMismatch
    case InvalidReferences(reason: InvalidOperationReferences)
    case EditFailed(reason: Throwable)

  enum InvalidOperationReferences:
    case InvalidCareActions
    case UnknownPesticides(ids: Set[PesticideId])
    case UnknownSubstrateComponents(ids: Set[SubstrateComponentId])
